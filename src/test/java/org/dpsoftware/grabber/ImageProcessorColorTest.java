/*
  ImageProcessorColorTest.java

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

  You should have received a copy of the GNU Lesser General Public License
  along with this program.  If not, see <https://www.gnu.org/licenses/>.
*/
package org.dpsoftware.grabber;

import org.dpsoftware.LEDCoordinate;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.config.Configuration;
import org.dpsoftware.config.Constants;
import org.dpsoftware.config.WhiteBalance;
import org.dpsoftware.gui.GuiSingleton;
import org.dpsoftware.gui.TestCanvas;
import org.dpsoftware.gui.controllers.ColorCorrectionDialogController;
import org.dpsoftware.gui.controllers.options.ColorCorrectionOptions;
import org.dpsoftware.gui.tc.RleVisualMapHandler;
import org.dpsoftware.lut.CubeLutToneMap;
import org.dpsoftware.utilities.ColorUtilities;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.LinkedHashMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for the pure-math color correction methods in {@link ImageProcessor}.
 * Uses MockedStatic to intercept MainSingleton.getInstance() without modifying production code.
 */
class ImageProcessorColorTest {

    private MainSingleton mockedInstance;
    private MockedStatic<MainSingleton> mockedMainSingleton;

    @BeforeEach
    void setUp() {
        mockedInstance = new MainSingleton();
        mockedInstance.config = new Configuration();
        // Default gamma 2.2
        mockedInstance.config.setGamma(2.2);
        mockedInstance.config.setEnableAutomaticGamma(false);
        mockedInstance.config.setLuminosityThreshold(0);
        mockedInstance.config.setNightLight(Constants.DISABLED);
        mockedInstance.config.setBrightnessLimiter(1.0f);
        mockedInstance.config.setSmoothingType(Constants.DISABLED);
        mockedMainSingleton = Mockito.mockStatic(MainSingleton.class);
        mockedMainSingleton.when(MainSingleton::getInstance).thenReturn(mockedInstance);
    }

    @AfterEach
    void tearDown() {
        mockedMainSingleton.close();
    }

    /**
     * Checks the same desktop pixels before, during and after calibration, including the cached
     * canvas, live preview and RLE overlay. Only the visible test tiles exclude the black gap.
     */
    @Test
    void testTileBordersAreExcludedOnlyWhileThePatternIsVisible() {
        Configuration config = mockedInstance.config;
        config.setCaptureMethod(Configuration.CaptureMethod.CPU.name());
        config.setScreenResX(1920);
        config.setScreenResY(1080);
        config.setOsScaling(100);
        config.setAutoDetectBlackBars(false);
        config.setHueMap(ColorCorrectionDialogController.initHSLMap());
        var screen = new BufferedImage(1920, 1080, BufferedImage.TYPE_INT_RGB);
        var graphics = screen.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.fillRect(13, 23, 77, 57);
        graphics.dispose();
        var tile = new LEDCoordinate(10, 20, 80, 60, false, "Top");
        var canvas = new TestCanvas();
        var overlay = new RleVisualMapHandler(canvas);
        canvas.setRleVisualMapHandler(overlay);
        var gui = new GuiSingleton();
        var grabber = new GrabberSingleton();
        grabber.ledMatrix = new LinkedHashMap<>();
        grabber.ledMatrix.put(1, tile);
        try (var guiMock = Mockito.mockStatic(GuiSingleton.class);
             var grabberMock = Mockito.mockStatic(GrabberSingleton.class)) {
            guiMock.when(GuiSingleton::getInstance).thenReturn(gui);
            grabberMock.when(GrabberSingleton::getInstance).thenReturn(grabber);
            int whiteSum = 77 * 57 * 255;
            ColorFloat fullZone = ImageProcessor.correctColors(whiteSum, whiteSum, whiteSum, 80 * 60, true);
            assertEquals(fullZone, ImageProcessor.getColors(null, screen)[0]);
            gui.testCanvas = canvas;
            assertEquals(fullZone, ImageProcessor.getColors(null, screen)[0]);
            canvas.setCaptureWindowVisible(true);
            Color white = ImageProcessor.getColors(null, screen)[0].toColor();
            assertEquals(Color.WHITE, white);
            for (boolean highlights : new boolean[]{false, true}) {
                assertEquals(new Color(255, 255, 230), new WhiteBalance(100, 100, 90, highlights).apply(white, 2.2));
            }
            gui.setShowLiveCapture(true);
            assertEquals(fullZone, ImageProcessor.getColors(null, screen)[0]);
            gui.setShowLiveCapture(false);
            overlay.setRleOverlayOnlyMode(true);
            assertEquals(fullZone, ImageProcessor.getColors(null, screen)[0]);
            overlay.setRleOverlayOnlyMode(false);
            canvas.setCaptureWindowVisible(false);
            assertEquals(fullZone, ImageProcessor.getColors(null, screen)[0]);
        }
    }

    /**
     * Checks the 4K desktop at 125 percent scaling with a quarter-resolution GStreamer frame.
     * The same scratch rectangle serves every LED and is only needed for a visible pattern.
     */
    @Test
    void testTileSamplingMapsCanvasPixelsToTheResampledFrame() {
        Configuration config = mockedInstance.config;
        config.setCaptureMethod(Configuration.CaptureMethod.DDUPL_DX12.name());
        config.setScreenResX(3840);
        config.setScreenResY(2160);
        config.setOsScaling(125);
        GuiSingleton gui = new GuiSingleton();
        gui.testCanvas = new TestCanvas();
        gui.testCanvas.setCaptureWindowVisible(true);
        try (var guiMock = Mockito.mockStatic(GuiSingleton.class)) {
            guiMock.when(GuiSingleton::getInstance).thenReturn(gui);
            var tile = new LEDCoordinate(2208, 1988, 96, 172, false, "Bottom right");
            var sampling = TestImageSampling.forFrame(config, 960, 540);
            Rectangle bounds = sampling.interior(tile);
            assertEquals(new Rectangle(555, 500, 19, 38), bounds);
            var small = new LEDCoordinate(3828, 2148, 12, 12, false, "Bottom right");
            assertSame(bounds, sampling.interior(small));
            assertEquals(new Rectangle(959, 539, 1, 1), bounds);
            gui.testCanvas.setCaptureWindowVisible(false);
            assertNull(TestImageSampling.forFrame(config, 960, 540));
            gui.testCanvas.setCaptureWindowVisible(true);
            config.setCaptureMethod(Configuration.CaptureMethod.WIN_USB_VIDEO.name());
            assertNull(TestImageSampling.forFrame(config, 960, 540));
        }
    }

    @Test
    void reusableLutBufferPreservesFractionalLedColorsAndPreviousResults() {
        String previousLut = mockedInstance.config.getCubeLut();
        boolean previousNightLight = GrabberSingleton.getInstance().isNightLightAuto();
        mockedInstance.config.setHueMap(ColorCorrectionDialogController.initHSLMap());
        GrabberSingleton.getInstance().setNightLightAuto(false);
        try {
            for (String lut : new String[]{Constants.DISABLED, "HDR to SDR standard.cube", "HDR to SDR high precision.cube"}) {
                mockedInstance.config.setCubeLut(lut);
                CubeLutToneMap.refresh();
                var mapper = CubeLutToneMap.snapshot();
                float[] scratch = new float[3];
                java.util.Random random = new java.util.Random(73);
                ColorFloat first = null;
                ColorFloat expectedFirst = null;
                for (int sample = 0; sample < 500; sample++) {
                    int count = 1 + random.nextInt(500);
                    int r = random.nextInt(255 * count + 1);
                    int g = random.nextInt(255 * count + 1);
                    int b = random.nextInt(255 * count + 1);
                    // Original pipeline: floating-point averages, LUT, HSL, then gamma.
                    float[] mapped = CubeLutToneMap.lookup((float) r / count, (float) g / count, (float) b / count);
                    ColorFloat expected = ImageProcessor.gammaCorrection(ImageProcessor.manageColorsFloat(
                            new ColorFloat(mapped[0], mapped[1], mapped[2])));
                    ColorFloat actual = ImageProcessor.correctColors(r, g, b, count, true, mapper, scratch);
                    assertEquals(expected, actual, lut);
                    assertEquals(expected, ImageProcessor.correctColors(r, g, b, count, true), lut);
                    assertEquals(ColorFloat.BLACK, ImageProcessor.correctColors(r, g, b, count, false, mapper, scratch));
                    if (sample == 0) {
                        first = actual;
                        expectedFirst = expected;
                    }
                }
                assertEquals(expectedFirst, first, "Reusing scratch must not mutate a previously returned color");
                if (!mapper.isAvailable()) {
                    assertEquals(ImageProcessor.correctColors(1, 2, 3, 7, true),
                            ImageProcessor.correctColors(1, 2, 3, 7, true, mapper, null));
                }
            }
        } finally {
            mockedInstance.config.setCubeLut(previousLut);
            CubeLutToneMap.refresh();
            GrabberSingleton.getInstance().setNightLightAuto(previousNightLight);
        }
    }

    @Test
    void frameLutSnapshotSurvivesSettingsChange() {
        String previousLut = mockedInstance.config.getCubeLut();
        mockedInstance.config.setHueMap(ColorCorrectionDialogController.initHSLMap());
        try {
            mockedInstance.config.setCubeLut("HDR to SDR standard.cube");
            CubeLutToneMap.refresh();
            var frameMapper = CubeLutToneMap.snapshot();
            float[] scratch = new float[3];
            ColorFloat expected = ImageProcessor.correctColors(1001, 1502, 2003, 11, true, frameMapper, scratch);
            mockedInstance.config.setCubeLut(Constants.DISABLED);
            CubeLutToneMap.refresh();
            assertEquals(expected, ImageProcessor.correctColors(1001, 1502, 2003, 11, true, frameMapper, scratch));
        } finally {
            mockedInstance.config.setCubeLut(previousLut);
            CubeLutToneMap.refresh();
        }
    }

    // --- removeBlueAndMakeItWarm ---

    @Test
    void removeBlueAndMakeItWarm_reducesBlueChannel() {
        ColorFloat input = new ColorFloat(200f, 180f, 160f);
        ColorFloat result = ImageProcessor.removeBlueAndMakeItWarm(input, 0.5f, 0.0f, 0.0f);

        assertTrue(result.b() < input.b(), "Blue should be reduced");
    }

    @Test
    void removeBlueAndMakeItWarm_fullBlueReductionZerosBlue() {
        ColorFloat input = new ColorFloat(128f, 128f, 128f);
        ColorFloat result = ImageProcessor.removeBlueAndMakeItWarm(input, 1.0f, 0.0f, 0.0f);

        assertEquals(0.0f, result.b(), 0.5f, "Blue should be zeroed with full reduction");
    }

    @Test
    void removeBlueAndMakeItWarm_brightColorBoostsRed() {
        // Bright color (avg > 0.5 normalized) → red boosted
        ColorFloat input = new ColorFloat(200f, 200f, 200f);
        ColorFloat result = ImageProcessor.removeBlueAndMakeItWarm(input, 0.5f, 0.2f, 0.1f);

        assertTrue(result.r() >= input.r(), "Red should be boosted for bright colors");
    }

    @Test
    void removeBlueAndMakeItWarm_darkColorDoesNotBoostRed() {
        // Dark color (avg <= 0.5 normalized) → no red boost
        ColorFloat input = new ColorFloat(80f, 80f, 80f);
        ColorFloat result = ImageProcessor.removeBlueAndMakeItWarm(input, 0.3f, 0.2f, 0.1f);

        assertEquals(input.r(), result.r(), 1.0f, "Red should not change for dark colors");
    }

    @Test
    void removeBlueAndMakeItWarm_resultInRange() {
        ColorFloat input = new ColorFloat(255f, 255f, 255f);
        ColorFloat result = ImageProcessor.removeBlueAndMakeItWarm(input, 0.8f, 0.5f, 0.4f);

        assertTrue(result.r() >= 0 && result.r() <= 256, "R should be in range");
        assertTrue(result.g() >= 0 && result.g() <= 256, "G should be in range");
        assertTrue(result.b() >= 0 && result.b() <= 256, "B should be in range");
    }

    // --- adjustLuminosityThreshold ---

    @Test
    void adjustLuminosityThreshold_blackFollowsConfiguredPercent() {
        for (int percent = 0; percent <= 50; percent++) {
            ColorFloat result = ImageProcessor.adjustLuminosityThreshold(ColorFloat.BLACK, percent / 100.0f);
            float expected = 255f * percent / 100f;

            assertEquals(expected, result.r(), 0.0001f, "Red at " + percent + "%");
            assertEquals(expected, result.g(), 0.0001f, "Green at " + percent + "%");
            assertEquals(expected, result.b(), 0.0001f, "Blue at " + percent + "%");
        }
    }

    @Test
    void adjustLuminosityThreshold_darkColorBrightnessIncreased() {
        // Very dark input, threshold 0.5 → brightness forced to 0.5
        ColorFloat input = new ColorFloat(10f, 10f, 10f);
        ColorFloat result = ImageProcessor.adjustLuminosityThreshold(input, 0.5f);

        assertEquals(new ColorFloat(127.5f, 127.5f, 127.5f), result);
    }

    @Test
    void adjustLuminosityThreshold_resultInRange() {
        ColorFloat input = new ColorFloat(50f, 60f, 70f);
        ColorFloat result = ImageProcessor.adjustLuminosityThreshold(input, 0.8f);

        assertTrue(result.r() >= 0 && result.r() <= 256, "R in range");
        assertTrue(result.g() >= 0 && result.g() <= 256, "G in range");
        assertTrue(result.b() >= 0 && result.b() <= 256, "B in range");
    }

    @Test
    void adjustLuminosityThreshold_zeroThresholdNoSignificantChange() {
        // Non-gray color with zero threshold — HSB round-trip should be close
        ColorFloat input = new ColorFloat(100f, 150f, 200f);
        ColorFloat result = ImageProcessor.adjustLuminosityThreshold(input, 0.0f);

        // Allow some tolerance for floating-point HSB round-trip
        assertEquals(input.r(), result.r(), 5.0f);
        assertEquals(input.g(), result.g(), 5.0f);
        assertEquals(input.b(), result.b(), 5.0f);
    }

    /**
     * Checks that toggling highlight-only correction preserves the 50 percent gray sample at neutral gains.
     *
     * @param automatic     whether to use the adaptive gamma of 1.8 instead of the fixed gamma of 2.2
     * @param expectedWhite expected white LED value after gamma correction
     */
    @ParameterizedTest
    @CsvSource({"false,56", "true,74"})
    void neutralWhiteBalanceKeepsMidGrayPreviewStable(boolean automatic, int expectedWhite) {
        mockedInstance.config.setBrightness(255);
        mockedInstance.config.setColorMode(2);
        mockedInstance.config.setEnableAutomaticGamma(automatic);
        Color sample = ColorCorrectionOptions.sliderSampleColor(ColorCorrectionOptions.SAMPLE_GRAY_START + 50, 1.0F);
        long previous = ImageProcessor.currentGammaAtomic.getAndSet(Double.doubleToLongBits(1.8));
        try {
            for (boolean highlightsOnly : new boolean[]{false, true}) {
                mockedInstance.config.setWhiteBalance(new WhiteBalance(100, 100, 100, highlightsOnly));
                var preview = ColorUtilities.calculateRgbMode(sample.getRed(), sample.getGreen(), sample.getBlue());
                assertArrayEquals(new int[]{0, 0, 0, expectedWhite},
                        new int[]{preview.getRed(), preview.getGreen(), preview.getBlue(), preview.getWhite()});
            }
        } finally {
            ImageProcessor.currentGammaAtomic.set(previous);
        }
    }

    /**
     * Checks that both white-balance modes use the same gamma before applying their respective gains.
     */
    @Test
    void whiteBalancePreviewAppliesGammaBeforeGlobalAndHighlightCorrection() {
        mockedInstance.config.setBrightness(255);
        mockedInstance.config.setColorMode(2);
        mockedInstance.config.setWhiteBalance(new WhiteBalance(100, 92, 100));
        var global = ColorUtilities.calculateRgbMode(230, 230, 230);
        assertArrayEquals(new int[]{16, 0, 16, 187},
                new int[]{global.getRed(), global.getGreen(), global.getBlue(), global.getWhite()});

        mockedInstance.config.setWhiteBalance(new WhiteBalance(100, 92, 100, true));
        var threshold = ColorUtilities.calculateRgbMode(204, 204, 204);
        assertEquals(156, threshold.getWhite());
        var highlights = ColorUtilities.calculateRgbMode(230, 230, 230);
        assertArrayEquals(new int[]{10, 0, 10, 193},
                new int[]{highlights.getRed(), highlights.getGreen(), highlights.getBlue(), highlights.getWhite()});
    }

    /**
     * Checks that an adaptive gamma change affects both the preview sample and the highlight threshold.
     */
    @Test
    void highlightPreviewUsesTheCurrentAdaptiveGamma() {
        mockedInstance.config.setBrightness(255);
        mockedInstance.config.setEnableAutomaticGamma(true);
        mockedInstance.config.setWhiteBalance(new WhiteBalance(100, 92, 100, true));
        long previous = ImageProcessor.currentGammaAtomic.getAndSet(Double.doubleToLongBits(1.8));
        try {
            assertEquals(171, ColorUtilities.calculateRgbMode(204, 204, 204).getGreen());
            assertEquals(202, ColorUtilities.calculateRgbMode(230, 230, 230).getGreen());
        } finally {
            ImageProcessor.currentGammaAtomic.set(previous);
        }
    }

    /**
     * Checks that the preview scales RGB before computing the white channel for each firmware color mode.
     *
     * @param mode  firmware color mode code
     * @param red   expected red output at full brightness
     * @param green expected green output at full brightness
     * @param blue  expected blue output at full brightness
     * @param white expected white output at full brightness
     */
    @ParameterizedTest
    @CsvSource({"1,255,235,255,0", "2,20,0,20,235", "3,255,235,255,235", "4,255,235,255,0", "5,255,235,255,0"})
    void whiteBalancePreviewUsesCorrectedRgbBeforeExtractingWhite(int mode, int red, int green, int blue, int white) {
        mockedInstance.config.setBrightness(255);
        mockedInstance.config.setColorMode(mode);
        mockedInstance.config.setWhiteBalance(new WhiteBalance(100, 92, 100));

        var result = ColorUtilities.calculateRgbMode(255, 255, 255);

        assertArrayEquals(new int[]{red, green, blue, white},
                new int[]{result.getRed(), result.getGreen(), result.getBlue(), result.getWhite()});
    }

    @Test
    void adjustWhiteBalance_warmerTemperatureIncreasesRed() {
        ColorFloat input = new ColorFloat(128f, 128f, 128f);
        ColorFloat result = ImageProcessor.adjustWhiteBalance(input, 50); // positive = warmer

        assertTrue(result.r() >= input.r(), "Warmer should increase or maintain red");
    }

    @Test
    void adjustWhiteBalance_colderTemperatureDecreasesRed() {
        ColorFloat input = new ColorFloat(128f, 128f, 128f);
        ColorFloat result = ImageProcessor.adjustWhiteBalance(input, -30); // negative = colder

        assertTrue(result.r() <= input.r(), "Colder should decrease or maintain red");
    }

    @Test
    void adjustWhiteBalance_preservesLuminance() {
        ColorFloat input = new ColorFloat(200f, 150f, 100f);
        float originalLuminance = (input.r() * 0.299f + input.g() * 0.587f + input.b() * 0.114f) / 255.0f;

        ColorFloat result = ImageProcessor.adjustWhiteBalance(input, 40);
        float newLuminance = (result.r() * 0.299f + result.g() * 0.587f + result.b() * 0.114f) / 255.0f;

        assertEquals(originalLuminance, newLuminance, 0.05f, "Luminance should be approximately preserved");
    }

    @Test
    void adjustWhiteBalance_resultClamped() {
        ColorFloat input = new ColorFloat(255f, 255f, 255f);
        ColorFloat result = ImageProcessor.adjustWhiteBalance(input, 1000); // extreme value

        assertTrue(result.r() >= 0 && result.r() <= 255, "R clamped");
        assertTrue(result.g() >= 0 && result.g() <= 255, "G clamped");
        assertTrue(result.b() >= 0 && result.b() <= 255, "B clamped");
    }

    // --- getAverageForAllZones (Color[] version) ---
    // The formula is: sum(leds[zoneStart] .. leds[zoneEnd-1]) / ((zoneEnd - zoneStart) + 1)

    @Test
    void getAverageForAllZones_uniformColors() {
        Color[] leds = new Color[5];
        for (int i = 0; i < leds.length; i++) {
            leds[i] = new Color(100, 150, 200);
        }

        // zoneStart=0, zoneEnd=4 → sum indices 0..3 (4 colors), divide by 5
        Color avg = ImageProcessor.getAverageForAllZones(leds, 0, 4);

        // (100*4)/5 = 80, (150*4)/5 = 120, (200*4)/5 = 160
        assertEquals(80, avg.getRed());
        assertEquals(120, avg.getGreen());
        assertEquals(160, avg.getBlue());
    }

    @Test
    void getAverageForAllZones_singleElement() {
        Color[] leds = {new Color(255, 128, 64), new Color(0, 0, 0)};

        // zoneStart=0, zoneEnd=1 → sum index 0 only, divide by (1-0)+1 = 2
        Color avg = ImageProcessor.getAverageForAllZones(leds, 0, 1);

        assertEquals(127, avg.getRed());   // 255/2
        assertEquals(64, avg.getGreen());  // 128/2
        assertEquals(32, avg.getBlue());   // 64/2
    }

    @Test
    void getAverageForAllZones_twoElements() {
        Color[] leds = {
                new Color(200, 100, 50),
                new Color(100, 200, 150)
        };

        // zoneStart=0, zoneEnd=1 → sum index 0 only, divide by (1-0)+1 = 2
        Color avg = ImageProcessor.getAverageForAllZones(leds, 0, 1);

        assertEquals(100, avg.getRed());   // 200/2
        assertEquals(50, avg.getGreen());  // 100/2
        assertEquals(25, avg.getBlue());   // 50/2
    }

    // --- getAverageForAllZones (ColorFloat[] version) ---

    @Test
    void getAverageForAllZones_floatVersion() {
        ColorFloat[] leds = {
                new ColorFloat(100f, 150f, 200f),
                new ColorFloat(200f, 100f, 50f)
        };

        ColorFloat avg = ImageProcessor.getAverageForAllZones(leds);

        assertEquals(150f, avg.r(), 1.0f);
        assertEquals(125f, avg.g(), 1.0f);
        assertEquals(125f, avg.b(), 1.0f);
    }

    /**
     * Checks every cached offset against the original golden-ratio rounding sequence,
     * including fractional channels close to black and the upper channel limit.
     */
    @Test
    void cachedOffsetsPreserveTheOriginalDitheringSequence() {
        ColorFloat color = new ColorFloat(0.57705307f, 0.30644357f, 254.12559f);
        for (int i = 0; i < 65535; i++) {
            float offset = (float) ((i + 1) * 0.618033988749895 % 1.0) - 0.5f;
            Color expected = new ColorFloat(color.r() + offset, color.g() + offset, color.b() + offset).toColor();
            assertEquals(expected, color.toDitheredColor(i));
        }
    }

    /**
     * Checks neutral output, repeated rounding, black and white endpoints, and the
     * average light level of dark gray across a hundred physical LEDs.
     */
    @Test
    void ditheringKeepsGrayNeutralAndStableAcrossFrames() {
        ColorFloat gray = new ColorFloat(0.43f, 0.43f, 0.43f);
        ColorFloat white = new ColorFloat(255, 255, 255);
        int total = 0;
        for (int i = 0; i < 100; i++) {
            assertEquals(Color.BLACK, ColorFloat.BLACK.toDitheredColor(i));
            assertEquals(Color.WHITE, white.toDitheredColor(i));
            Color actual = gray.toDitheredColor(i);
            assertEquals(actual.getRed(), actual.getGreen());
            assertEquals(actual.getGreen(), actual.getBlue());
            assertEquals(actual, gray.toDitheredColor(i));
            total += actual.getRed();
        }
        assertEquals(0.43, total / 100.0, 0.01);
    }

    // --- gammaCorrection ---

    @Test
    void gammaCorrection_identityWhenGammaIs1() {
        mockedInstance.config.setGamma(1.0);
        ColorFloat input = new ColorFloat(128f, 100f, 200f);
        ColorFloat result = ImageProcessor.gammaCorrection(input);

        assertEquals(input.r(), result.r(), 2.0f);
        assertEquals(input.g(), result.g(), 2.0f);
        assertEquals(input.b(), result.b(), 2.0f);
    }

    @Test
    void gammaCorrection_highGammaDarkensColor() {
        mockedInstance.config.setGamma(3.0);
        ColorFloat input = new ColorFloat(200f, 200f, 200f);
        ColorFloat result = ImageProcessor.gammaCorrection(input);

        assertTrue(result.r() < input.r(), "Higher gamma should darken");
    }

    @Test
    void gammaCorrection_lowGammaLightensColor() {
        mockedInstance.config.setGamma(0.5);
        ColorFloat input = new ColorFloat(100f, 100f, 100f);
        ColorFloat result = ImageProcessor.gammaCorrection(input);

        assertTrue(result.r() > input.r(), "Lower gamma should lighten");
    }

    @Test
    void gammaCorrection_blackRemainsBlack() {
        mockedInstance.config.setGamma(2.2);
        ColorFloat input = ColorFloat.BLACK;
        ColorFloat result = ImageProcessor.gammaCorrection(input);

        assertEquals(0f, result.r(), 0.5f);
        assertEquals(0f, result.g(), 0.5f);
        assertEquals(0f, result.b(), 0.5f);
    }

    @Test
    void gammaCorrection_whiteRemainsWhite() {
        mockedInstance.config.setGamma(2.2);
        ColorFloat input = new ColorFloat(255f, 255f, 255f);
        ColorFloat result = ImageProcessor.gammaCorrection(input);

        assertEquals(255f, result.r(), 1.0f);
        assertEquals(255f, result.g(), 1.0f);
        assertEquals(255f, result.b(), 1.0f);
    }

    // --- updateAvgBrightness ---

    @Test
    void updateAvgBrightness_allWhite() {
        ColorFloat[] leds = {
                new ColorFloat(255f, 255f, 255f),
                new ColorFloat(255f, 255f, 255f)
        };
        ImageProcessor.updateAvgBrightness(leds);
        // No exception thrown
    }

    @Test
    void updateAvgBrightness_allBlack() {
        ColorFloat[] leds = {ColorFloat.BLACK};
        ImageProcessor.updateAvgBrightness(leds);
        // No exception thrown
    }
}
