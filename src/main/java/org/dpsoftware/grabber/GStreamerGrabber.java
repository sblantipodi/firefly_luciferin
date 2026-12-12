/*
  GStreamerGrabber.java

  Firefly Luciferin, very fast Java Screen Capture software designed
  for Glow Worm Luciferin firmware.

  Copyright © 2020 - 2026  Davide Perini  (https://github.com/sblantipodi)

  This program is free software: you can redistribute it and/or modify
  it under the terms of the GNU General Public License as published by
  the Free Software Foundation, either version 3 of the License, or
  (at your option) any later version.

  This program is distributed in the hope that it will be useful,
  but WITHOUT ANY WARRANTY; without even the implied warranty of
  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
  GNU General Public License for more details.

  You should have received a copy of the GNU General Public License
  along with this program.  If not, see <https://www.gnu.org/licenses/>.
*/
package org.dpsoftware.grabber;

import jdk.incubator.vector.IntVector;
import jdk.incubator.vector.VectorMask;
import jdk.incubator.vector.VectorOperators;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.dpsoftware.LEDCoordinate;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.audio.AudioSingleton;
import org.dpsoftware.config.*;
import org.dpsoftware.gui.GuiSingleton;
import org.dpsoftware.lut.CubeLutToneMap;
import org.dpsoftware.managers.PipelineManager;
import org.freedesktop.gstreamer.*;
import org.freedesktop.gstreamer.elements.AppSink;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.LinkedHashMap;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;


/**
 * This class needs GStreamer: open source multimedia framework
 * This class uses Windows Desktop Duplication API
 */
@Slf4j
public class GStreamerGrabber {

    public static LinkedHashMap<Integer, LEDCoordinate> ledMatrix;
    @Getter(lombok.AccessLevel.PACKAGE)
    private final String captureProfile;
    @Getter(lombok.AccessLevel.PACKAGE)
    private final String captureMethod;
    private final Lock bufferLock = new ReentrantLock();
    public AppSink videosink;
    public volatile ByteBuffer lastRgbBuffer;
    @Getter
    private volatile boolean frameReceived;
    // Optional WebRTC streamer that consumes the captured frame when a live preview session is active.
    public static volatile WebRtcStreamer webRtcStreamer;
    private final int[] reusableRgbTotals = new int[4];
    // Used only while bufferLock is held, just like reusableRgbTotals.
    private final float[] reusableLutOutput = new float[3];
    private final FrameGenerator frameGenerator;
    private long lastCaptureTime = 0;
    //Frozen snapshot of the last captured frame
    @Getter
    private volatile ByteBuffer lastRgbBufferSnapshot;
    // Set by the live-preview HTTP handler when the optional WebRTC/NICE plugins are absent.
    public static volatile boolean imageLivePreviewFallback;

    /**
     * Creates a new instance of GstVideoComponent
     */
    public GStreamerGrabber() {
        this(new AppSink("GstVideoComponent"));
    }

    /**
     * Creates a new instance of GstVideoComponent
     *
     * @param appsink the GStreamer AppSink element used to receive captured frames
     */
    public GStreamerGrabber(AppSink appsink) {
        MainSingleton main = MainSingleton.getInstance();
        captureProfile = main.profileArg;
        captureMethod = main.getConfig().getCaptureMethod();
        this.videosink = appsink;
        ledMatrix = main.getConfig().getLedMatrixInUse(main.getConfig().getDefaultLedMatrix());
        frameGenerator = new FrameGenerator(ledMatrix.size(), leds -> {
            if (canOutputCapturedColors()
                    && !main.getConfig().getSmoothingType().equals(Enums.Smoothing.DISABLED.getBaseI18n())
                    && main.getConfig().getFrameInsertionTarget() > 0) {
                PipelineManager.offerToTheQueue(leds);
            }
        });
        videosink.set(Constants.EMIT_SIGNALS, true);
        // TODO verify regression
        // Deliver USB frames immediately instead of waiting for their presentation time.
        videosink.set("sync", false);
        AppSinkListener listener = new AppSinkListener();
        videosink.connect(listener);
        configureCaptureCaps();
    }

    /**
     * Apply the configured capture size, pixel format and frame rate to the video sink.
     * Call before playback, both when creating the sink and when reusing it after a restart.
     */
    void configureCaptureCaps() {
        MainSingleton main = MainSingleton.getInstance();
        String gstreamerPipeline;
        if (main.getConfig().getCaptureMethod().equals(Configuration.CaptureMethod.DDUPL_DX11.name())
                || main.getConfig().getCaptureMethod().equals(Configuration.CaptureMethod.DDUPL_DX12.name())
                || main.getConfig().getCaptureMethod().equals(Configuration.CaptureMethod.WIN_USB_VIDEO.name())) {
            // Scale image inside the GPU by RESAMPLING_FACTOR
            String gstPipelineStr;
            if (main.getConfig().getCaptureMethod().equals(Configuration.CaptureMethod.DDUPL_DX11.name())) {
                gstPipelineStr = PipelineManager.getCap(Constants.GSTREAMER_PIPELINE_DDUPL_DX11);
            } else if (main.getConfig().getCaptureMethod().equals(Configuration.CaptureMethod.DDUPL_DX12.name())) {
                gstPipelineStr = PipelineManager.getCap(Constants.GSTREAMER_PIPELINE_DDUPL_DX12);
            } else {
                gstPipelineStr = PipelineManager.getCap(Constants.GSTREAMER_PIPELINE_WINDOWS_ETX_SRC);
            }
            gstreamerPipeline = setScaling(gstPipelineStr, main);
        } else {
            if (main.getConfig().getCaptureMethod().equals(Configuration.CaptureMethod.PIPEWIREXDG_NVIDIA.name())) {
                gstreamerPipeline = PipelineManager.getCap(Constants.GSTREAMER_PIPELINE_CUDA);
            } else if (main.getConfig().getCaptureMethod().equals(Configuration.CaptureMethod.PIPEWIREXDG_AMD_HIP.name())) {
                gstreamerPipeline = PipelineManager.getCap(Constants.GSTREAMER_PIPELINE_AMD_HIP);
            } else if (main.getConfig().getCaptureMethod().equals(Configuration.CaptureMethod.PIPEWIREXDG_AMD_INTEL.name())) {
                gstreamerPipeline = PipelineManager.getCap(Constants.GSTREAMER_PIPELINE_AMD_INTEL);
            } else if (main.getConfig().getCaptureMethod().equals(Configuration.CaptureMethod.PIPEWIREXDG_OPENGL.name())) {
                gstreamerPipeline = PipelineManager.getCap(Constants.GSTREAMER_PIPELINE_OPENGL);
            } else if (main.getConfig().getCaptureMethod().equals(Configuration.CaptureMethod.USB_VIDEO.name())) {
                gstreamerPipeline = PipelineManager.getCap(Constants.GSTREAMER_PIPELINE_ETX_SRC);
            } else if (main.getConfig().getCaptureMethod().equals(Configuration.CaptureMethod.USB_VIDEO_OPENGL.name())) {
                return;
            } else if (main.getConfig().getCaptureMethod().equals(Configuration.CaptureMethod.USB_VIDEO_NVIDIA.name())) {
                gstreamerPipeline = PipelineManager.getCap(Constants.GSTREAMER_PIPELINE_ETX_SRC_CUDA);
            } else if (main.getConfig().getCaptureMethod().equals(Configuration.CaptureMethod.USB_VIDEO_AMD_HIP.name())) {
                gstreamerPipeline = PipelineManager.getCap(Constants.GSTREAMER_PIPELINE_ETX_SRC_AMD_HIP);
            } else if (main.getConfig().getCaptureMethod().equals(Configuration.CaptureMethod.USB_VIDEO_AMD_INTEL.name())) {
                gstreamerPipeline = PipelineManager.getCap(Constants.GSTREAMER_PIPELINE_ETX_SRC_AMD_INTEL);
            } else {
                gstreamerPipeline = PipelineManager.getCap(Constants.GSTREAMER_PIPELINE);
            }
            gstreamerPipeline = setScaling(gstreamerPipeline, main);
        }
        gstreamerPipeline = setFramerate(gstreamerPipeline);
        StringBuilder caps = new StringBuilder(gstreamerPipeline);
        // JNA creates ByteBuffer using native byte order, set masks according to that.
        if (!(main.getConfig().getCaptureMethod().equals(Configuration.CaptureMethod.DDUPL_DX11.name()))) {
            boolean isAmdIntel = main.getConfig().getCaptureMethod().equals(Configuration.CaptureMethod.PIPEWIREXDG_AMD_INTEL.name());
            if (ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN) {
                caps.append(PipelineManager.getBo(isAmdIntel ? Constants.BYTE_ORDER_BGRA : Constants.BYTE_ORDER_BGR));
            } else {
                caps.append(PipelineManager.getBo(isAmdIntel ? Constants.BYTE_ORDER_ARGB : Constants.BYTE_ORDER_RGB));
            }
        }
        log.debug("Caps: {}", caps);
        try (Caps captureCaps = new Caps(caps.toString())) {
            videosink.setCaps(captureCaps);
        }
    }

    /**
     * Replaces placeholders for internal scaling values in a GStreamer pipeline string
     * based on the screen resolution and resampling factors from the provided configuration.
     *
     * @param gstPipelineStr the original GStreamer pipeline string containing placeholders
     * @param main           the MainSingleton instance providing configuration and scaling values
     * @return the modified GStreamer pipeline string with scaling values substituted
     */
    public static String setScaling(String gstPipelineStr, MainSingleton main) {
        String gstreamerPipeline;
        gstreamerPipeline = gstPipelineStr
                .replace(Constants.INTERNAL_SCALING_X, String.valueOf(main.getConfig().getScreenResX() / main.getConfig().getResamplingFactor()))
                .replace(Constants.INTERNAL_SCALING_Y, String.valueOf(main.getConfig().getScreenResY() / main.getConfig().getResamplingFactor()));
        return gstreamerPipeline;
    }

    /**
     * Set framerate on the GStreamer pipeling
     *
     * @param gstreamerPipeline pipeline in use
     * @return pipeline str
     */
    private String setFramerate(String gstreamerPipeline) {
        gstreamerPipeline += Constants.FRAMERATE_PLACEHOLDER.replaceAll(Constants.FPS_PLACEHOLDER, String.valueOf(getTargetFramerate()));
        return gstreamerPipeline;
    }

    /**
     * Implement framerate logic
     * @return target framerate for GStreamer
     */
    public static int getTargetFramerate() {
        MainSingleton main = MainSingleton.getInstance();
        String targetFramerate;
        if (!Enums.Framerate.UNLOCKED.equals(LocalizedEnum.fromBaseStr(Enums.Framerate.class, main.getConfig().getDesiredFramerate()))) {
            Enums.Framerate framerateToSave = LocalizedEnum.fromStr(Enums.Framerate.class, main.getConfig().getDesiredFramerate());
            targetFramerate = framerateToSave != null ? framerateToSave.getBaseI18n() : main.getConfig().getDesiredFramerate();
        } else {
            targetFramerate = Constants.FRAMERATE_CAP;
        }
        if (!main.getConfig().getSmoothingType().equals(Enums.Smoothing.DISABLED.getBaseI18n()) && main.getConfig().getFrameInsertionTarget() > 0) {
            int target = main.getConfig().getFrameInsertionTarget();
            if (main.getConfig().getSmoothingTargetFramerate() == Enums.SmoothingTarget.TARGET_120_FPS.getSmoothingTargetValue()) {
                target *= 2;
            } else if (main.getConfig().getSmoothingTargetFramerate() == Enums.SmoothingTarget.TARGET_30_FPS.getSmoothingTargetValue()) {
                target /= 2;
            }
            targetFramerate = String.valueOf(target);
        }
        return Integer.parseInt(targetFramerate);
    }

    /**
     * Check whether captured colors may be sent given shutdown and audio effect state.
     *
     * @return true when capture output is allowed, including music brightness mode
     */
    private static boolean canOutputCapturedColors() {
        MainSingleton main = MainSingleton.getInstance();
        return !main.exitTriggered && (!AudioSingleton.getInstance().RUNNING_AUDIO
                || Enums.Effect.MUSIC_MODE_BRIGHT.equals(LocalizedEnum.fromBaseStr(Enums.Effect.class, main.getConfig().getEffect())));
    }

    /**
     * Stop the interpolation worker and discard pending colors before switching
     * output mode or releasing the capture pipeline.
     */
    public void stopFrameGeneration() {
        frameGenerator.stop();
    }

    /**
     * Resolves the output frame rate used for device pacing. An active smoothing
     * target takes precedence. Otherwise, an unlocked capture rate uses Firefly's
     * application-wide frame rate cap.
     *
     * @return target frames per second for Glow Worm
     */
    public static long getTargetFramerateForDevice() {
        MainSingleton main = MainSingleton.getInstance();
        int targetFramerate;
        if (!main.getConfig().getSmoothingType().equals(Enums.Smoothing.DISABLED.getBaseI18n()) && main.getConfig().getSmoothingTargetFramerate() > 0) {
            targetFramerate = main.getConfig().getSmoothingTargetFramerate();
        } else {
            String desired = main.getConfig().getDesiredFramerate();
            targetFramerate = Integer.parseInt(Enums.Framerate.UNLOCKED.getBaseI18n().equals(desired)
                    ? Constants.FRAMERATE_CAP : desired);
        }
        return targetFramerate;
    }

    /**
     * Return videosink element
     *
     * @return videosink
     */
    public Element getElement() {
        return videosink;
    }

    /**
     * Write intBuffer (image) to file
     *
     * @param width     captured image width (includes rescaling)
     * @param height    captured image height (includes rescaling)
     * @param rgbBuffer rgb int buffer
     */
    private void intBufferRgbToImage(int width, int height, ByteBuffer rgbBuffer) {
        long now = System.currentTimeMillis();
        if (now - lastCaptureTime >= 500) {
            lastCaptureTime = now;
            int widthPlusStride = ImageProcessor.getWidthPlusStride(width, height, rgbBuffer.asIntBuffer());
            int bytesPerRow = widthPlusStride * 4;
            int stridePixels = widthPlusStride - width;
            BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            int[] rgbArray = new int[width * height];
            rgbBuffer.order(java.nio.ByteOrder.nativeOrder());
            int bufferLimit = rgbBuffer.limit();
            int pixelIndex = 0;
            CubeLutToneMap.ToneMapper mapper = CubeLutToneMap.snapshot();
            float[] mappedColor = new float[3];
            for (int y = 0; y < height; y++) {
                int rowStart = Math.min(y * bytesPerRow, bufferLimit - width * 4);
                for (int x = 0; x < width; x++) {
                    int offset = rowStart + x * 4;
                    int b = rgbBuffer.get(offset) & 0xFF;
                    int g = rgbBuffer.get(offset + 1) & 0xFF;
                    int r = rgbBuffer.get(offset + 2) & 0xFF;
                    // HDR to SDR tone mapping via 3D LUT
                    mapper.lookup(r, g, b, mappedColor);
                    rgbArray[pixelIndex++] = (0xFF << 24) | (Math.round(mappedColor[0]) << 16)
                            | (Math.round(mappedColor[1]) << 8) | Math.round(mappedColor[2]);
                }
                // skip padding bytes (stride)
                rgbBuffer.position(Math.min(rowStart + width * 4 + stridePixels * 4, bufferLimit));
            }
            img.setRGB(0, 0, width, height, rgbArray, 0, width);
            try {
                ImageIO.write(img, Constants.GSTREAMER_SCREENSHOT_EXTENSION,
                        new File(InstanceConfigurer.getConfigPath() + File.separator + Constants.GSTREAMER_SCREENSHOT));
            } catch (IOException e) {
                log.error(e.getMessage());
            }
        }
    }

    /**
     * Listener callback triggered every captured frame
     */
    private class AppSinkListener implements AppSink.NEW_SAMPLE {

        /**
         * Dispatches SIMD processing for a single LED zone, handling both the benchmark timing path
         * and the post benchmark selected strategy path.
         *
         * @param isBenchmarkingActive whether the SIMD strategy benchmark is currently running
         * @param height               the height of the captured image
         * @param widthPlusStride      the effective width of the image, including padding (stride)
         * @param memorySegment        the memory segment containing the image data
         * @param species              the vector species defining the type and size of SIMD vectors
         * @param vectorLength         the length of the SIMD vector
         * @param xCoordinate          the x-coordinate of the top-left corner of the region
         * @param yCoordinate          the y-coordinate of the top-left corner of the region
         * @param pixelInUseX          the number of pixels along the x-axis to process
         * @param pixelInUseY          the number of pixels along the y-axis to process
         * @param rgbTotals            reusable array to store the result: [0]=red sum, [1]=green sum, [2]=blue sum, [3]=pixel count
         * @param byteOrder            cached byte order to use for vector loads
         */
        private static void dispatchSimdStrategy(boolean isBenchmarkingActive, int height, int widthPlusStride,
                                                 MemorySegment memorySegment, jdk.incubator.vector.VectorSpecies<Integer> species,
                                                 int vectorLength, int xCoordinate, int yCoordinate,
                                                 int pixelInUseX, int pixelInUseY, int[] rgbTotals, ByteOrder byteOrder) {
            if (isBenchmarkingActive) {
                long currentMillis = System.currentTimeMillis();
                if (currentMillis >= SimdBenchmark.simdBenchStartTimeDv && currentMillis < SimdBenchmark.simdBenchStartTimeFv) {
                    long start = System.nanoTime();
                    processLedWithDoubleVectorSimd(height, widthPlusStride, memorySegment, species,
                            xCoordinate, yCoordinate, pixelInUseX, pixelInUseY, rgbTotals, byteOrder);
                    SimdBenchmark.simdStrategyDoubleVectorBenchNanos += (System.nanoTime() - start);
                    SimdBenchmark.totalBenchmarkedFramesDoubleVector++;
                } else if (currentMillis >= SimdBenchmark.simdBenchStartTimeFv) {
                    long start = System.nanoTime();
                    processLedWithFullVectorSimd(height, widthPlusStride, memorySegment, species, vectorLength,
                            xCoordinate, yCoordinate, pixelInUseX, pixelInUseY, rgbTotals, byteOrder);
                    SimdBenchmark.simdStrategyFullVectorBenchNanos += (System.nanoTime() - start);
                    SimdBenchmark.totalBenchmarkedFramesFullVector++;
                } else {
                    processLedWithSelectedSimdStrategy(height, widthPlusStride, memorySegment, species, vectorLength,
                            xCoordinate, yCoordinate, pixelInUseX, pixelInUseY, rgbTotals, byteOrder);
                }
            } else {
                processLedWithSelectedSimdStrategy(height, widthPlusStride, memorySegment, species, vectorLength,
                        xCoordinate, yCoordinate, pixelInUseX, pixelInUseY, rgbTotals, byteOrder);
            }
        }

        /**
         * Processes a specified section of an image using the selected SIMD (Single Instruction, Multiple Data) strategy
         * (either fast SIMD or doubleVector SIMD) to calculate aggregated RGB values and pixel count for the region. The strategy to be used is determined at runtime.
         *
         * @param height          The height of the image being processed.
         * @param widthPlusStride The effective width of the image, including padding (stride).
         * @param memorySegment   The memory segment containing the image data to be processed.
         * @param species         The vector species defining the type and size of SIMD vectors used
         *                        during processing.
         * @param vectorLength    The length of the SIMD vector to be used during operations.
         * @param xCoordinate     The x-coordinate of the top-left corner of the region to process.
         * @param yCoordinate     The y-coordinate of the top-left corner of the region to process.
         * @param pixelInUseX     The number of pixels along the x-axis to process in the specified region.
         * @param pixelInUseY     The number of pixels along the y-axis to process in the specified region.
         * @param rgbTotals       Reusable array to store the result: [0]=red sum, [1]=green sum, [2]=blue sum, [3]=pixel count.
         * @param byteOrder       Cached byte order to use for vector loads.
         */
        private static void processLedWithSelectedSimdStrategy(int height, int widthPlusStride, MemorySegment memorySegment,
                                                               jdk.incubator.vector.VectorSpecies<Integer> species, int vectorLength,
                                                               int xCoordinate, int yCoordinate, int pixelInUseX, int pixelInUseY,
                                                               int[] rgbTotals, ByteOrder byteOrder) {
            if (SimdBenchmark.selectedSimdStrategy == SimdBenchmark.SimdProcessingStrategy.FULL_VECTOR) {
                processLedWithFullVectorSimd(height, widthPlusStride, memorySegment, species, vectorLength,
                        xCoordinate, yCoordinate, pixelInUseX, pixelInUseY, rgbTotals, byteOrder);
            } else {
                processLedWithDoubleVectorSimd(height, widthPlusStride, memorySegment, species,
                        xCoordinate, yCoordinate, pixelInUseX, pixelInUseY, rgbTotals, byteOrder);
            }
        }

        /**
         * Processes a specific region of an image using fast SIMD (Single Instruction, Multiple Data) techniques to
         * compute the aggregated RGB values and the total pixel count for the defined area. This method
         * leverages vectorized operations for optimized performance on the CPU.
         *
         * @param height          The height of the image to be processed.
         * @param widthPlusStride The effective width of the image, including any additional padding (stride).
         * @param memorySegment   The memory segment containing image data to be processed.
         * @param species         The vector species defining the type and size of SIMD vectors used during processing.
         * @param vectorLength    The length of the SIMD vector to be used during operations.
         * @param xCoordinate     The x-coordinate of the top-left corner of the region to be processed.
         * @param yCoordinate     The y-coordinate of the top-left corner of the region to be processed.
         * @param pixelInUseX     The number of pixels along the x-axis to process in the specified region.
         * @param pixelInUseY     The number of pixels along the y-axis to process in the specified region.
         * @param rgbTotals       Reusable array to store the result: [0]=red sum, [1]=green sum, [2]=blue sum, [3]=pixel count.
         * @param byteOrder       Cached byte order to use for vector loads.
         */
        private static void processLedWithFullVectorSimd(int height, int widthPlusStride, MemorySegment memorySegment,
                                                          jdk.incubator.vector.VectorSpecies<Integer> species, int vectorLength,
                                                         int xCoordinate, int yCoordinate, int pixelInUseX, int pixelInUseY,
                                                         int[] rgbTotals, ByteOrder byteOrder) {
            int r = 0, g = 0, b = 0, pickNumber = 0;
            int maxValidX = Math.min(pixelInUseX, widthPlusStride - xCoordinate);
            for (int y = 0; y < pixelInUseY; y++) {
                int offsetY = yCoordinate + y;
                if (offsetY >= height) continue;
                int baseBufferOffset = offsetY * widthPlusStride;
                int x = 0;
                for (; x + vectorLength <= maxValidX; x += vectorLength) {
                    int offsetX = xCoordinate + x;
                    IntVector rgbVector = IntVector.fromMemorySegment(
                            species, memorySegment,
                            (long) (offsetX + baseBufferOffset) * Integer.BYTES,
                            byteOrder);
                    r += rgbVector.and(0xFF0000).lanewise(VectorOperators.LSHR, 16).reduceLanes(VectorOperators.ADD);
                    g += rgbVector.and(0x00FF00).lanewise(VectorOperators.LSHR, 8).reduceLanes(VectorOperators.ADD);
                    b += rgbVector.and(0x0000FF).reduceLanes(VectorOperators.ADD);
                    pickNumber += vectorLength;
                }
                if (x < maxValidX) {
                    VectorMask<Integer> mask = species.indexInRange(x, maxValidX);
                    IntVector rgbVector = IntVector.fromMemorySegment(
                            species, memorySegment,
                            (long) (xCoordinate + x + baseBufferOffset) * Integer.BYTES,
                            byteOrder, mask);
                    r += rgbVector.and(0xFF0000).lanewise(VectorOperators.LSHR, 16).reduceLanes(VectorOperators.ADD, mask);
                    g += rgbVector.and(0x00FF00).lanewise(VectorOperators.LSHR, 8).reduceLanes(VectorOperators.ADD, mask);
                    b += rgbVector.and(0x0000FF).reduceLanes(VectorOperators.ADD, mask);
                    pickNumber += mask.trueCount();
                }
            }
            rgbTotals[0] = r;
            rgbTotals[1] = g;
            rgbTotals[2] = b;
            rgbTotals[3] = pickNumber;
        }

        /**
         * Processes a specified section of an image using doubleVector SIMD (Single Instruction, Multiple Data) techniques
         * to calculate the aggregated RGB values and pixel count for the targeted area.
         * This method is designed for performance optimization on the CPU using vectorized operations.
         *
         * @param height          The height of the image being processed.
         * @param widthPlusStride The effective width of the image, including padding (stride).
         * @param memorySegment   The memory segment containing the image data to be processed.
         * @param species         The vector species defining the type and size of SIMD vectors used for processing.
         * @param xCoordinate     The x-coordinate of the top-left corner of the area to be processed.
         * @param yCoordinate     The y-coordinate of the top-left corner of the area to be processed.
         * @param pixelInUseX     The number of pixels in the x direction to process within the specified area.
         * @param pixelInUseY     The number of pixels in the y direction to process within the specified area.
         * @param rgbTotals       Reusable array to store the result: [0]=red sum, [1]=green sum, [2]=blue sum, [3]=pixel count.
         * @param byteOrder       Cached byte order to use for vector loads.
         */
        private static void processLedWithDoubleVectorSimd(int height, int widthPlusStride, MemorySegment memorySegment,
                                                           jdk.incubator.vector.VectorSpecies<Integer> species,
                                                           int xCoordinate, int yCoordinate, int pixelInUseX, int pixelInUseY,
                                                           int[] rgbTotals, ByteOrder byteOrder) {
            int r = 0, g = 0, b = 0, pickNumber = 0;
            int specLen = species.length();
            for (int y = 0; y < pixelInUseY; y++) {
                int offsetY = yCoordinate + y;
                if (offsetY >= height) continue;
                int baseBufferOffset = offsetY * widthPlusStride;
                for (int x = 0; x < pixelInUseX; x += specLen * 2) {
                    int offsetX = xCoordinate + x;
                    if (offsetX >= widthPlusStride) continue;
                    VectorMask<Integer> mask1 = species.indexInRange(x, pixelInUseX);
                    VectorMask<Integer> mask2 = species.indexInRange(x + specLen, pixelInUseX);
                    IntVector rgbVector1 = IntVector.fromMemorySegment(species, memorySegment,
                            (long) (offsetX + baseBufferOffset) * Integer.BYTES, byteOrder, mask1);
                    IntVector rgbVector2 = IntVector.fromMemorySegment(species, memorySegment,
                            (long) (Math.min(offsetX + specLen, widthPlusStride) + baseBufferOffset) * Integer.BYTES,
                            byteOrder, mask2);
                    r += rgbVector1.and(0xFF0000).lanewise(VectorOperators.LSHR, 16)
                            .add(rgbVector2.and(0xFF0000).lanewise(VectorOperators.LSHR, 16))
                            .reduceLanes(VectorOperators.ADD);
                    g += rgbVector1.and(0x00FF00).lanewise(VectorOperators.LSHR, 8)
                            .add(rgbVector2.and(0x00FF00).lanewise(VectorOperators.LSHR, 8))
                            .reduceLanes(VectorOperators.ADD);
                    b += rgbVector1.and(0x0000FF)
                            .add(rgbVector2.and(0x0000FF))
                            .reduceLanes(VectorOperators.ADD);
                    pickNumber += mask1.trueCount() + mask2.trueCount();
                }
            }
            rgbTotals[0] = r;
            rgbTotals[1] = g;
            rgbTotals[2] = b;
            rgbTotals[3] = pickNumber;
        }

        /**
         * GPU has captured the screen and now we have an IntBuffer that contains the captured image.
         * This method process that buffer to calculate average colors on the configured zones.
         * This computation is done on the CPU side.
         * The buffer used in this method is not backed by an accessible array, so you can't call asArray() on it,
         * this kind of copy requires a lot of CPU/Memory time but it is required to use the SIMD AVX CPU instructions.
         * The use of AVX512 / AVX256 guarantees a huge increase in performance on very large zones.
         * <p>
         * NOTE: Don't split this method, this code must run inside one method for maximum performance.
         *
         * @param width     captured image width
         * @param height    captured image height
         * @param rgbBuffer the buffer that bake the captured screen image
         * @return an array that contains the average color for each zones as ColorFloat (full precision 32 bit)
         */
        private ColorFloat[] processBufferUsingCpu(int width, int height, IntBuffer rgbBuffer) {
            ColorFloat[] leds = new ColorFloat[ledMatrix.size()];
            int[] rgbTotals = reusableRgbTotals;
            CubeLutToneMap.ToneMapper mapper = CubeLutToneMap.snapshot();
            float[] lutOutput = reusableLutOutput;
            MainSingleton main = MainSingleton.getInstance();
            if (log.isDebugEnabled() || main.isCpuLatencyBenchRunning()) {
                SimdBenchmark.startSimdTime = System.nanoTime();
            }
            int widthPlusStride = ImageProcessor.getWidthPlusStride(width, height, rgbBuffer);

            jdk.incubator.vector.VectorSpecies<Integer> SPECIES = main.SPECIES;
            MemorySegment memorySegment = (SPECIES != null) ? MemorySegment.ofBuffer(rgbBuffer) : null;
            int vectorLength = (SPECIES != null) ? SPECIES.length() : 0;
            ByteOrder byteOrder = ByteOrder.nativeOrder();

            boolean isBenchmarkingActive = (SPECIES != null && vectorLength > 0 && SimdBenchmark.selectedSimdStrategy == null);
            if (isBenchmarkingActive) {
                synchronized (SimdBenchmark.SIMD_STRATEGY_BENCH_LOCK) {
                    if (SimdBenchmark.simdBenchEndTime == -1) {
                        SimdBenchmark.simdBenchEndTime = System.currentTimeMillis() + (Constants.SIMD_BENCHMARK_DURATION_MS * 2);
                        SimdBenchmark.simdBenchStartTimeDv = System.currentTimeMillis() + Constants.SIMD_BENCHMARK_DURATION_MS;
                        SimdBenchmark.simdBenchStartTimeFv = System.currentTimeMillis() + Constants.SIMD_BENCHMARK_DURATION_MS + (Constants.SIMD_BENCHMARK_DURATION_MS / 2);
                        log.debug("SIMD processing strategy: ({})", SimdBenchmark.describeSimdStrategySelection());
                    }
                }
            }

            ledMatrix.forEach((key, value) -> {
                int r = 0, g = 0, b = 0;
                int pickNumber = 0;
                int xCoordinate = (value.getX() / main.getConfig().getResamplingFactor());
                int yCoordinate = (value.getY() / main.getConfig().getResamplingFactor());
                int pixelInUseX = value.getWidth() / main.getConfig().getResamplingFactor();
                int pixelInUseY = value.getHeight() / main.getConfig().getResamplingFactor();

                if (SPECIES != null && vectorLength > 0) {
                    if (log.isDebugEnabled() || main.isCpuLatencyBenchRunning()) {
                        SimdBenchmark.usingSimd = true;
                    }
                    if (!value.isGroupedLed()) {
                        dispatchSimdStrategy(isBenchmarkingActive, height, widthPlusStride, memorySegment,
                                SPECIES, vectorLength, xCoordinate, yCoordinate, pixelInUseX, pixelInUseY,
                                rgbTotals, byteOrder);
                        r = rgbTotals[0];
                        g = rgbTotals[1];
                        b = rgbTotals[2];
                        pickNumber = rgbTotals[3];
                        leds[key - 1] = ImageProcessor.correctColors(r, g, b, pickNumber, value.isActive(), mapper, lutOutput);
                    } else {
                        leds[key - 1] = leds[key - 2];
                    }
                } else {
                    // Fallback NO SIMD
                    if (log.isDebugEnabled() || main.isCpuLatencyBenchRunning()) {
                        SimdBenchmark.usingSimd = false;
                    }
                    if (!value.isGroupedLed()) {
                        for (int y = 0; y < pixelInUseY; y++) {
                            for (int x = 0; x < pixelInUseX; x++) {
                                int offsetX = (xCoordinate + x);
                                int offsetY = (yCoordinate + y);
                                int bufferOffset = (Math.min(offsetX, widthPlusStride)) + ((offsetY < height) ? (offsetY * widthPlusStride) : (height * widthPlusStride));
                                int rgb = rgbBuffer.get(Math.min(rgbBuffer.capacity() - 1, bufferOffset));
                                r += rgb >> 16 & 0xFF;
                                g += rgb >> 8 & 0xFF;
                                b += rgb & 0xFF;
                                pickNumber++;
                            }
                        }
                        leds[key - 1] = ImageProcessor.correctColors(r, g, b, pickNumber, value.isActive(), mapper, lutOutput);
                    } else {
                        leds[key - 1] = leds[key - 2];
                    }
                }
                if (log.isTraceEnabled() || main.isCpuLatencyBenchRunning()) {
                    if (key == 1) SimdBenchmark.benchSimd(pickNumber);
                }
            });
            SimdBenchmark.evaluateSimdPerformance(isBenchmarkingActive);
            return leds;
        }

        /**
         * Processes an RGB frame captured from the screen and calculates the average colors
         * for configured zones using the CPU. Also manages frame generation, smoothing,
         * and queueing the processed data for further use.
         *
         * @param width     The width of the captured image.
         * @param height    The height of the captured image.
         * @param rawBuffer The buffer containing the captured RGB frame.
         */
        public void rgbFrame(int width, int height, ByteBuffer rawBuffer) {
            IntBuffer rgbBuffer = rawBuffer.asIntBuffer();
            MainSingleton main = MainSingleton.getInstance();
            if (!bufferLock.tryLock()) {
                return;
            }
            try {
                GuiSingleton gui = GuiSingleton.getInstance();
                var previewCanvas = gui.testCanvas;
                if (gui.isShowLiveCapture() && previewCanvas != null && previewCanvas.isCaptureWindowVisible()) {
                    copyRealtimeBufferForLivePreview(rawBuffer);
                }
                // Forward the raw frame to the WebRTC streamer only when a live preview session is active.
                WebRtcStreamer streamer = webRtcStreamer;
                if (streamer != null) {
                    streamer.pushFrame(rawBuffer, width, height);
                }
                if (main.getConfig().isAutoDetectBlackBars()) {
                    if (GrabberSingleton.getInstance().CHECK_ASPECT_RATIO) {
                        GrabberSingleton.getInstance().CHECK_ASPECT_RATIO = false;
                        ImageProcessor.autodetectBlackBars(width, height, rgbBuffer);
                    }
                }
                if (log.isTraceEnabled() || (GuiSingleton.getInstance().isShowLiveCapture() && imageLivePreviewFallback)) {
                    intBufferRgbToImage(width, height, rawBuffer);
                }
                // Process zones and calculate avg colors
                ColorFloat[] leds = processBufferUsingCpu(width, height, rgbBuffer);
                ImageProcessor.averageOnAllLeds(leds);
                // Put the image in the queue or send it via socket to the main instance server
                if (canOutputCapturedColors()) {
                    if (!main.getConfig().getSmoothingType().equals(Enums.Smoothing.DISABLED.getBaseI18n()) && main.getConfig().getFrameInsertionTarget() > 0) {
                        frameGenerator.frameGeneration(leds);
                    } else {
                        frameGenerator.stop();
                        PipelineManager.offerToTheQueue(leds);
                    }
                    // Increase the FPS counter
                    main.FPS_PRODUCER_COUNTER++;
                } else {
                    frameGenerator.stop();
                }
            } finally {
                bufferLock.unlock();
            }
        }

        /**
         * Copies the given raw video frame buffer and prepares a stable snapshot for use in rendering or testing.
         * This method creates an immutable copy of the RGB frame buffer, ensuring that it can be safely shared
         * across threads without encountering partial updates or inconsistencies.
         *
         * @param rawBuffer The raw {@code ByteBuffer} containing the current RGB video frame data, which is copied
         *                  to create a stable snapshot. The {@code rawBuffer} is expected to be in a rewindable state.
         */
        private void copyRealtimeBufferForLivePreview(ByteBuffer rawBuffer) {
            // The RGB snapshot is only consumed by the TestCanvas background when showCapturedImage is true
            rawBuffer.rewind();
            ByteBuffer bufferCopy = rawBuffer.slice();
            bufferCopy.rewind();
            int remaining = bufferCopy.remaining();
            byte[] frameBytes = new byte[remaining];
            bufferCopy.get(frameBytes);
            bufferCopy.rewind();
            // Publish the new frame and a frozen snapshot atomically.
            ByteBuffer snapshot = ByteBuffer.wrap(frameBytes);
            lastRgbBuffer = snapshot;
            lastRgbBufferSnapshot = snapshot;
            // This removes the "two grabbers" race after pipeline restarts.
            GrabberSingleton.getInstance().latestRgbBuffer = snapshot;
            GrabberSingleton.getInstance().latestRgbBufferSnapshot = snapshot;
            GrabberSingleton.getInstance().lastPublisherHash = System.identityHashCode(this);
        }

        /**
         * New sample triggered every frame
         *
         * @param elem appvideosink
         * @return flow
         */
        @Override
        public FlowReturn newSample(AppSink elem) {
            try {
                return handleNewSample(elem);
            } catch (Exception e) {
                // A single exception here (bad buffer mapping, caps parsing, ...) must not stop the whole pipeline
                return FlowReturn.OK;
            }
        }

        /**
         * Body of #newSample(AppSink) isolated so the outer wrapper can swallow exceptions and keep the pipeline alive.
         */
        private FlowReturn handleNewSample(AppSink elem) {
            Sample sample = elem.pullSample();
            Structure capsStruct = sample.getCaps().getStructure(0);
            int w = capsStruct.getInteger(Constants.WIDTH);
            int h = capsStruct.getInteger(Constants.HEIGHT);
            Buffer buffer = sample.getBuffer();
            ByteBuffer bb = buffer.map(false);
            if (bb != null) {
                if (w > 0 && h > 0 && bb.hasRemaining()) {
                    frameReceived = true;
                }
                try {
                    rgbFrame(w, h, bb);
                } catch (ArrayIndexOutOfBoundsException ignored) {
                    // ignoring the out of bound when changing LED num on the fly
                } finally {
                    buffer.unmap();
                }
            } else {
                log.warn("GStreamer sample buffer.map() returned null; pipeline may be broken");
            }
            sample.dispose();
            return FlowReturn.OK;
        }
    }

}
