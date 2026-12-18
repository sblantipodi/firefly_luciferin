/*
  Configuration.java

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
package org.dpsoftware.config;

import ch.qos.logback.classic.Level;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.dpsoftware.LEDCoordinate;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.NativeExecutor;
import org.dpsoftware.gui.GuiSingleton;
import org.dpsoftware.gui.controllers.options.ColorCorrectionOptions;
import org.dpsoftware.gui.controllers.options.SatellitesOptions;
import org.dpsoftware.gui.elements.Satellite;
import org.dpsoftware.managers.DisplayManager;
import org.dpsoftware.managers.ManagerSingleton;
import org.dpsoftware.managers.dto.HSLColor;
import org.dpsoftware.managers.dto.LedMatrixInfo;
import org.dpsoftware.utilities.CaptureDeviceUtilities;

import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;


/**
 * Configuration used in the FireflyLuciferin.yaml file, supports deep copy
 * All defaults can be manually overridden in the yaml file
 */
@NoArgsConstructor
@Getter
@Setter
@JsonPropertyOrder({"wirelessStream", "fullFirmware", "mqttEnable", "outputDevice", "staticGlowWormIp", "baudRate", "runtimeLogLevel"})
public class Configuration implements Cloneable {

    private String audioChannels = Enums.AudioChannels.AUDIO_CHANNEL_2.getBaseI18n();
    private String audioDevice = NativeExecutor.isWindows() ? Enums.Audio.DEFAULT_AUDIO_OUTPUT_WASAPI.getBaseI18n()
            : Enums.Audio.DEFAULT_AUDIO_OUTPUT_NATIVE.getBaseI18n();
    private float audioLoopbackGain = 0.0f;
    private boolean autoDetectBlackBars = true;
    // Arduino/Microcontroller config
    private volatile String baudRate = Constants.DEFAULT_BAUD_RATE;
    private int bottomLeftLed;
    private int bottomRightLed;
    private int bottomRowLed;
    private int brightness;
    // Brightness limiter
    private Float brightnessLimiter = Enums.BrightnessLimiter.BRIGHTNESS_LIMIT_DISABLED.getBrightnessLimitFloat();
    private volatile String captureMethod = CaptureMethod.AUTO.name();
    @JsonIgnore
    private transient volatile boolean automaticCapturePending;
    private boolean checkForUpdates = true;
    private boolean webMcpServerEnabled = true;
    private String colorChooser = Constants.DEFAULT_COLOR_CHOOSER;
    // Used for RGB, RGBW strips (accurate, brighter)
    private int colorMode = 1;
    private String configVersion = "";
    // Default led matrix to use
    private String defaultLedMatrix;
    private String desiredFramerate = Constants.DEFAULT_FRAMERATE;
    private String effect = Enums.Effect.BIAS_LIGHT.getBaseI18n();
    // LDR
    private boolean enableLDR;
    // Misc Tab
    private int luminosityThreshold = 0;
    private int nightLightLvl = 1;
    private String nightLight = Enums.NightLight.DISABLED.getBaseI18n();
    private String smoothingType = Constants.DEFAULT_SMOOTHING;
    private int frameInsertionTarget = Constants.DEFAULT_FRAMGEN;
    private int smoothingTargetFramerate = Constants.DEFAULT_SMOOTHING_TARGET;
    private float emaAlpha = Constants.DEFAULT_EMA;
    // MQTT WiFi Config params
    private boolean fullFirmware = false;
    // Gamma correction of 2.2 is recommended for LEDs like WS2812B or similar
    private double gamma = Double.parseDouble(Enums.Gamma.GAMMA_22.getGamma());
    private String gammaLevel = Enums.GammaLevel.LOW.getBaseI18n();
    private boolean enableAutomaticGamma = true;
    // Spatial dithering, preserves the hue of very dark colors
    private volatile boolean dithering = false;
    private String gapTypeSide = Constants.GAP_TYPE_DEFAULT_SIDE;
    private String gapTypeTopBottom = Constants.GAP_TYPE_DEFAULT_TOP_BOTTOM;
    private String grabberAreaTopBottom = Constants.GRABBER_AREA_TOP_BOTTOM_DEFAULT;
    private String grabberSide = Constants.GRABBER_AREA_SIDE_DEFAULT;
    private int groupBy = Constants.GROUP_BY_LEDS;
    private String language;
    private int ldrInterval;
    private int ldrMin;
    private boolean ldrTurnOff;
    private int ledStartOffset = 0;
    private int leftLed;
    private int monitorNumber = 1;
    private String mqttDiscoveryTopic = "homeassistant";
    private boolean mqttEnable = false;
    private String mqttPwd = "";
    private String mqttServer = "";
    private String mqttTopic = "";
    private String mqttUsername = "";
    private int multiMonitor = 1;
    private boolean multiScreenSingleDevice = false;
    private String nightModeBrightness = "0%";
    private String nightModeFrom = LocalTime.now().withHour(22).withMinute(0).truncatedTo(ChronoUnit.MINUTES).toString();
    private String nightModeTo = LocalTime.now().withHour(8).withMinute(0).truncatedTo(ChronoUnit.MINUTES).toString();
    // Number of CPU Threads to use, this app is heavy multithreaded,
    // high cpu cores equals to higher framerate but big CPU usage
    // 4 Threads are enough for 24FPS on an Intel i7 5930K@4.2GHz
    // 3 thread is enough for 30FPS with GPU Hardware Acceleration and uses nearly no CPU
    private int numberOfCPUThreads;
    // LED strip orientation
    private String orientation;
    // OS Scaling factor example: 150%
    private int osScaling;
    // Serial port to use, use AUTO for automatic port search
    // NOTE: for full firmware this contains the deviceName of the MQTT device where to stream
    private String outputDevice;
    private String staticGlowWormIp;
    private String powerSaving = "";
    private int rightLed;
    private String runtimeLogLevel = Level.INFO.levelStr;
    private int sampleRate = 0;
    // Screen resolution
    private int screenResX;
    private int screenResY;
    private String splitBottomMargin = Constants.SPLIT_BOTTOM_MARGIN_DEFAULT;
    // Deprecated values
    private boolean splitBottomRow = true;
    private boolean startWithSystem = true;
    private String streamType = Enums.StreamType.UDP.getStreamType();
    private boolean syncCheck = true;
    private String theme;
    private String threadPriority = Enums.ThreadPriority.HIGH.name();
    // used for Serial connection timeout
    private int timeout = 5;
    private boolean toggleLed = true;
    // Numbers of LEDs
    private int topLed;
    // White temperature for color correction (Kelvin)
    private int whiteTemperature = Constants.DEFAULT_WHITE_TEMP;
    // Gets/sets the global RGB white-balance gains applied to outgoing LED frames.
    @JsonSetter(nulls = Nulls.SKIP)
    private volatile WhiteBalance whiteBalance = WhiteBalance.NEUTRAL;
    private Map<String, Satellite> satellites = new LinkedHashMap<>();
    private boolean wirelessStream = false;
    private String algo = Enums.Algo.AVG_COLOR.getBaseI18n();
    // Color correction, Hue-Saturation (using HSV 360° wheel)
    @JsonSetter(nulls = Nulls.SKIP)
    private volatile Map<Enums.ColorEnum, HSLColor> hueMap = ColorCorrectionOptions.neutralHueMap();
    // DBUS ScreenCast Restore Token (XDG Portal)
    private String screenCastRestoreToken;
    // SIMD AVX Instructions
    private int simdAvx = Enums.SimdAvxOption.AUTO.getSimdOptionNumeric();
    private Enums.TRAY_PREFERENCE trayPreference = Enums.TRAY_PREFERENCE.AUTO;
    private int udpTrafficClass = Constants.DEFAULT_UDP_TRAFFIC_CLASS;
    private int gpuThreshold;
    private int cpuThreshold;
    private List<String> profileProcesses = new ArrayList<>();
    boolean checkFullScreen = false;
    int resamplingFactor = Constants.RESAMPLING_FACTOR;
    boolean useLosslessCompression = Constants.USE_LOSSLESS_COMPRESSION;
    private String cubeLut = Constants.DISABLED;
    private CaptureDeviceUtilities.BestCaptureFormat captureDevice;

    // LED Matrix Map
    private Map<String, LinkedHashMap<Integer, LEDCoordinate>> ledMatrix;

    /**
     * Constructor
     *
     * @param fullScreenLedMatrix config matrix for LED strip
     * @param letterboxLedMatrix  letterbox config matrix for LED strip
     * @param fitScreenLedMatrix  pillarbox config matrix for LED strip
     * @param hueMap              used for color correction
     */
    public Configuration(LinkedHashMap<Integer, LEDCoordinate> fullScreenLedMatrix, LinkedHashMap<Integer, LEDCoordinate> letterboxLedMatrix,
                         LinkedHashMap<Integer, LEDCoordinate> fitScreenLedMatrix, Map<Enums.ColorEnum, HSLColor> hueMap) {
        this.ledMatrix = new LinkedHashMap<>();
        ledMatrix.put(Enums.AspectRatio.FULLSCREEN.getBaseI18n(), fullScreenLedMatrix);
        ledMatrix.put(Enums.AspectRatio.LETTERBOX.getBaseI18n(), letterboxLedMatrix);
        ledMatrix.put(Enums.AspectRatio.PILLARBOX.getBaseI18n(), fitScreenLedMatrix);
        this.hueMap = hueMap;
    }

    /**
     * Get the friendlyName of the capture device in use, never null
     */
    @JsonIgnore
    public String getCaptureDeviceFriendlyName() {
        return captureDevice == null || captureDevice.getFriendlyName() == null ? "" : captureDevice.getFriendlyName();
    }

    /**
     * Check if a capture device is in use (external source mode)
     */
    @JsonIgnore
    public boolean hasCaptureDevice() {
        return captureDevice != null;
    }

    /**
     * Use USB for an external source, or as the headless fallback when the selected display is unavailable.
     */
    @JsonIgnore
    public boolean isUsbCaptureSource() {
        return hasCaptureDevice() || (MainSingleton.getInstance().isHeadlessMode()
                && new DisplayManager().getDisplayInfo(monitorNumber) == null);
    }

    public Object clone() throws CloneNotSupportedException {
        return super.clone();
    }

    /**
     * Regenerate the LED matrix from the current LED parameters, replacing any existing matrix.
     */
    public void regenerateLedMatrix() {
        LedMatrixInfo info = new LedMatrixInfo(screenResX, screenResY, bottomRightLed, rightLed,
                topLed, leftLed, bottomLeftLed, bottomRowLed, splitBottomMargin, grabberAreaTopBottom,
                grabberSide, gapTypeTopBottom, gapTypeSide, groupBy);
        Map<Enums.AspectRatio, LinkedHashMap<Integer, LEDCoordinate>> matrices = LEDCoordinate.initializeAllMatrices(info);
        this.ledMatrix = new LinkedHashMap<>();
        matrices.forEach((ratio, matrix) -> this.ledMatrix.put(ratio.getBaseI18n(), matrix));
        SatellitesOptions.updateSplitZones(this);
    }

    /**
     * Check if any LED matrix parameter changed between the saved config and the new one.
     *
     * @param other the configuration to compare against (usually the previously saved one)
     * @return true if any parameter used to build the LED matrix differs
     */
    public boolean ledMatrixParamsChanged(Configuration other) {
        return other.getTopLed() != topLed
                || other.getLeftLed() != leftLed
                || other.getBottomLeftLed() != bottomLeftLed
                || other.getBottomRightLed() != bottomRightLed
                || other.getRightLed() != rightLed
                || other.getBottomRowLed() != bottomRowLed
                || !other.getGrabberSide().equals(grabberSide)
                || !other.getGrabberAreaTopBottom().equals(grabberAreaTopBottom)
                || !other.getGapTypeSide().equals(gapTypeSide)
                || !other.getGapTypeTopBottom().equals(gapTypeTopBottom)
                || !other.getSplitBottomMargin().equals(splitBottomMargin)
                || other.getGroupBy() != groupBy
                || other.getScreenResX() != screenResX
                || other.getScreenResY() != screenResY
                || other.getOsScaling() != osScaling;
    }

    /**
     * Get the LED Matrix in use from the available list
     *
     * @param ledMatrixInUse config matrix for LED strip
     * @return return led matrix in use
     */
    public LinkedHashMap<Integer, LEDCoordinate> getLedMatrixInUse(String ledMatrixInUse) {
        return ledMatrix.get(ledMatrixInUse);
    }

    /**
     * Determines whether the output needs full precision samples for satellite resampling.
     *
     * @return true for a dithered UDP capture with at least one satellite
     */
    public boolean needsSatelliteSamples() {
        return dithering && hasUdpSatellites();
    }

    /**
     * Checks the destination independently of the live dithering setting.
     *
     * @return true when UDP streaming includes at least one satellite
     */
    public boolean hasUdpSatellites() {
        return fullFirmware && wirelessStream && Enums.StreamType.UDP.getStreamType().equals(streamType)
                && satellites != null && !satellites.isEmpty();
    }

    /**
     * Set the LED state and update the tray icon for the active configuration.
     *
     * @param toggleLed LED switch
     */
    public void setToggleLed(boolean toggleLed) {
        MainSingleton main = MainSingleton.getInstance();
        if (main != null && main.config == this && main.guiManager != null && main.guiManager.trayIconManager != null) {
            if (!ManagerSingleton.getInstance().pipelineStarting) {
                if (toggleLed) {
                    main.guiManager.trayIconManager.setTrayIconImage(Enums.PlayerStatus.STOP);
                } else if (!GuiSingleton.getInstance().oldFirmwareDevice) {
                    main.guiManager.trayIconManager.setTrayIconImage(Enums.PlayerStatus.OFF);
                }
            }
        }
        this.toggleLed = toggleLed;
    }

    /**
     * WinAPI and DDUPL enables GPU Hardware Acceleration on Windows, CPU uses CPU brute force only.
     * DDUPL (Desktop Duplication API) is recommended in Win8/Win10/Win11 and it uses DX11
     * CUDA is used in Linux only, it needs additional libs and it works on Nvidia GPUs only.
     */
    @Getter
    public enum CaptureMethod {
        AUTO("Auto"),
        CPU("CPU"),
        WinAPI("WinAPI"),
        DDUPL_DX11("DX11 GPU"),
        DDUPL_DX12("DX12 GPU"),
        WIN_USB_VIDEO("USB VIDEO"),
        XIMAGESRC("CPU only"),
        XIMAGESRC_NVIDIA("NVIDIA GPU"),
        PIPEWIREXDG("CPU only"),
        PIPEWIREXDG_OPENGL("OpenGL GPU"),
        PIPEWIREXDG_NVIDIA("NVIDIA GPU"),
        PIPEWIREXDG_AMD_HIP("AMD/NVIDIA HIP GPU"),
        PIPEWIREXDG_AMD_INTEL("AMD/INTEL GPU"),
        USB_VIDEO("CPU only"),
        USB_VIDEO_OPENGL("OpenGL GPU"),
        USB_VIDEO_NVIDIA("NVIDIA GPU"),
        USB_VIDEO_AMD_HIP("AMD/NVIDIA HIP GPU"),
        USB_VIDEO_AMD_INTEL("AMD/INTEL GPU"),
        AVFVIDEOSRC("AVFVIDEOSRC");
        private final String captureMethod;

        CaptureMethod(String captureMethod) {
            this.captureMethod = captureMethod;
        }

        public boolean isUsb() {
            return this == WIN_USB_VIDEO || name().startsWith("USB_VIDEO");
        }

        /**
         * Checks whether a persisted capture method uses the Linux NVIDIA CUDA pipeline.
         *
         * @param method capture method name, which may be null or unknown
         * @return true for NVIDIA capture on Wayland, X11, or a USB video device
         */
        public static boolean isNvidia(String method) {
            return PIPEWIREXDG_NVIDIA.name().equals(method) || XIMAGESRC_NVIDIA.name().equals(method)
                    || USB_VIDEO_NVIDIA.name().equals(method);
        }

        public boolean isPipewire() {
            return name().startsWith("PIPEWIREXDG");
        }

        /**
         * Returns the CPU capture method for the same source, or the current method
         * when the platform offers only one backend for that source.
         *
         * @param awtHeadless whether AWT cannot create a desktop capture Robot
         * @return capture method to persist after repeated pipeline failures
         */
        public CaptureMethod compatibilityFallback(boolean awtHeadless) {
            if (isPipewire()) return PIPEWIREXDG;
            if (isUsb() && this != WIN_USB_VIDEO) return USB_VIDEO;
            return switch (this) {
                case DDUPL_DX11, DDUPL_DX12 -> awtHeadless ? WinAPI : CPU;
                case XIMAGESRC_NVIDIA -> XIMAGESRC;
                default -> this;
            };
        }

        public boolean isGStreamer() {
            return this != CPU && this != WinAPI;
        }

        public static CaptureMethod defaultForSource(boolean usb) {
            if (!usb) {
                return defaultForOs();
            }
            return NativeExecutor.isWindows() ? WIN_USB_VIDEO
                    : NativeExecutor.isMac() ? AVFVIDEOSRC : USB_VIDEO;
        }

        public static CaptureMethod defaultForOs() {
            if (NativeExecutor.isWindows()) {
                return DDUPL_DX12;
            } else if (NativeExecutor.isMac()) {
                return AVFVIDEOSRC;
            } else if (NativeExecutor.isWayland()) {
                return PIPEWIREXDG;
            } else {
                return XIMAGESRC;
            }
        }
    }

}
