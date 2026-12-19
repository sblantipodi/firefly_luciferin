/*
  ImageProcessor.java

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

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.WinDef;
import lombok.extern.slf4j.Slf4j;
import org.dpsoftware.FireflyLuciferin;
import org.dpsoftware.LEDCoordinate;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.NativeExecutor;
import org.dpsoftware.config.Configuration;
import org.dpsoftware.config.Constants;
import org.dpsoftware.config.Enums;
import org.dpsoftware.config.EnvConstants;
import org.dpsoftware.gui.GuiSingleton;
import org.dpsoftware.gui.LabelKey;
import org.dpsoftware.gui.elements.Satellite;
import org.dpsoftware.lut.CubeLutToneMap;
import org.dpsoftware.managers.NetworkManager;
import org.dpsoftware.managers.dto.HSLColor;
import org.dpsoftware.utilities.ColorUtilities;
import org.dpsoftware.utilities.CommonUtility;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.LinkedList;
import java.util.List;
import java.util.ListIterator;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Convert screen capture into a "readable signal" for LED strip
 * Screen capture can be done using CPU (you need a lot of threads to get a good framerate) or via
 * GPU Hardware Acceleration using Java Native Access API
 */
@Slf4j
public class ImageProcessor {

    private static final ColorEma colorSmoothing = new ColorEma();
    //Get JNA User32 Instace
    com.sun.jna.platform.win32.User32 user32;
    //Get desktop windows handler
    WinDef.HWND hwnd;
    private static Enums.AspectRatio pendingAspectRatio = null;
    private static int consecutiveDetections = 0;
    public static final AtomicLong currentGammaAtomic = new AtomicLong(
        Double.doubleToLongBits(MainSingleton.getInstance().config != null ? MainSingleton.getInstance().config.getGamma() : Double.parseDouble(Enums.Gamma.GAMMA_22.getGamma()))
    );
    private static final AtomicLong currentAvgBrightnessAtomic = new AtomicLong(
        Double.doubleToLongBits(0.0)
    );

    /**
     * Constructor
     */
    public ImageProcessor(boolean initLedMatrix) {
        // Only the WinAPI capture method uses the full-resolution GDI screenshot buffers.
        if (NativeExecutor.isWindows() && MainSingleton.getInstance().config != null
                && Configuration.CaptureMethod.WinAPI.name().equals(MainSingleton.getInstance().config.getCaptureMethod())) {
            user32 = com.sun.jna.platform.win32.User32.INSTANCE;
            hwnd = user32.GetDesktopWindow();
            GrabberSingleton.getInstance().customGDI32Util = new CustomGDI32Util(hwnd);
        }
        if (initLedMatrix) {
            GrabberSingleton.getInstance().ledMatrix = MainSingleton.getInstance().config.getLedMatrixInUse(MainSingleton.getInstance().config.getDefaultLedMatrix());
            if (MainSingleton.getInstance().isHeadlessMode() && MainSingleton.getInstance().config.getOsScaling() == 0) {
                GrabberSingleton.getInstance().rect = new Rectangle(new Dimension(1920, 1080));
            } else {
                GrabberSingleton.getInstance().rect = new Rectangle(new Dimension((MainSingleton.getInstance().config.getScreenResX() * 100) / MainSingleton.getInstance().config.getOsScaling(),
                        (MainSingleton.getInstance().config.getScreenResY() * 100) / MainSingleton.getInstance().config.getOsScaling()));
            }
        }
    }

    /**
     * Reset smoothing history when the LED matrix changes.
     */
    public static void resetPreviousColors() {
        colorSmoothing.reset();
    }

    /**
     * Captures a desktop frame and averages each LED zone, excluding the borders of visible test tiles.
     *
     * @param robot desktop capture source when using AWT and no image is supplied
     * @param image optional frame to process in place of a new desktop capture
     * @return corrected floating-point colors in LED matrix order
     */
    public static ColorFloat[] getColors(Robot robot, BufferedImage image) {
        // Choose between CPU and GPU acceleration
        if (image == null) {
            if (MainSingleton.getInstance().config.getCaptureMethod().equals(Configuration.CaptureMethod.WinAPI.name())) {
                GrabberSingleton.getInstance().screen = GrabberSingleton.getInstance().customGDI32Util.getScreenshot();
            } else {
                GrabberSingleton.getInstance().screen = robot.createScreenCapture(GrabberSingleton.getInstance().rect);
            }
            //ImageIO.write(bi, "png", new java.io.File("screenshot.png"));
        } else {
            GrabberSingleton.getInstance().screen = image;
        }
        // CHECK_ASPECT_RATIO is true 10 times per second, if true and black bars auto detection is on, auto detect black bars
        if (MainSingleton.getInstance().config.isAutoDetectBlackBars()) {
            if (GrabberSingleton.getInstance().CHECK_ASPECT_RATIO) {
                GrabberSingleton.getInstance().CHECK_ASPECT_RATIO = false;
                ImageProcessor.autodetectBlackBars(GrabberSingleton.getInstance().screen.getWidth(), GrabberSingleton.getInstance().screen.getHeight(), null);
                GrabberSingleton.getInstance().ledMatrix = MainSingleton.getInstance().config.getLedMatrixInUse(MainSingleton.getInstance().config.getDefaultLedMatrix());
            }
        }
        Configuration config = MainSingleton.getInstance().config;
        int osScaling = config.getOsScaling();
        BufferedImage screen = GrabberSingleton.getInstance().screen;
        TestImageSampling testImage = TestImageSampling.forFrame(config, screen.getWidth(), screen.getHeight());
        ColorFloat[] ledsFloat = new ColorFloat[GrabberSingleton.getInstance().ledMatrix.size()];
        // We need an ordered collection so no parallelStream here
        if (testImage == null) {
            GrabberSingleton.getInstance().ledMatrix.forEach((key, value) ->
                    ledsFloat[key - 1] = getAverageColor(value, osScaling));
        } else {
            GrabberSingleton.getInstance().ledMatrix.forEach((key, value) -> {
                Rectangle tile = testImage.interior(value);
                ledsFloat[key - 1] = averageRegion(screen, tile.x, tile.y, tile.width, tile.height, value.isActive());
            });
        }
        averageOnAllLeds(ledsFloat);
        return ledsFloat;
    }

    /**
     * Reverses the gamma correction applied by Firefly Luciferin on LED color values.
     * Before sending colors to the firmware, Firefly Luciferin applies a gamma correction curve to match the
     * non-linear response of physical LEDs. When displaying those same colors back on screen, we apply the
     * inverse gamma so the user perceives the original intent rather than the hardware-adjusted values.
     *
     * @param color the gamma-corrected LED color value to reverse
     * @return the color with inverse gamma applied, ready for accurate screen display
     */
    public static Color inverseGammaCorrection(Color color) {
        double invGamma = 1.0 / effectiveGamma(MainSingleton.getInstance().config);
        return new Color(
                clamp((int) (255.0 * Math.pow(color.getRed() / 255.0, invGamma))),
                clamp((int) (255.0 * Math.pow(color.getGreen() / 255.0, invGamma))),
                clamp((int) (255.0 * Math.pow(color.getBlue() / 255.0, invGamma)))
        );
    }

    /**
     * Float-based color correction pipeline that avoids intermediate quantization.
     * Computes the average from raw channel sums and applies HSL corrections, gamma, luminosity threshold,
     * and night light in floating point. The returned color is converted to 8-bit later in the capture pipeline.
     *
     * @param r          sum of red channel values
     * @param g          sum of green channel values
     * @param b          sum of blue channel values
     * @param pickNumber number of pixels summed
     * @param active     if LED is active (inactive LEDs are forced to black)
     * @return corrected color in floating point, ready for further float based processing
     */
    public static ColorFloat correctColors(int r, int g, int b, int pickNumber, boolean active) {
        CubeLutToneMap.ToneMapper mapper = CubeLutToneMap.snapshot();
        return correctColors(r, g, b, pickNumber, active, mapper, mapper.isAvailable() ? new float[3] : null);
    }

    /**
     * Capture-loop variant that keeps one LUT snapshot per frame and reuses a caller-owned RGB buffer.
     * The scratch array must have three elements when the LUT is enabled and must not be shared by
     * concurrent callers. Returned colors do not retain the scratch array.
     * Peak brightness is checked against the effective brightness when the frame is sent.
     */
    static ColorFloat correctColors(int r, int g, int b, int pickNumber, boolean active,
                                    CubeLutToneMap.ToneMapper mapper, float[] lutOutput) {
        // Preserve fractional LED averages; only preview pixels use the integer LUT path.
        float red = (float) r / pickNumber;
        float green = (float) g / pickNumber;
        float blue = (float) b / pickNumber;
        ColorFloat adjusted;
        if (mapper.isAvailable()) {
            mapper.lookup(red, green, blue, lutOutput);
            adjusted = new ColorFloat(lutOutput[0], lutOutput[1], lutOutput[2]);
        } else {
            adjusted = new ColorFloat(red, green, blue);
        }
        // Saturate colors and shift bits if needed, apply HSL correcction
        adjusted = manageColorsFloat(adjusted);
        // Apply gamma correction
        adjusted = gammaCorrection(adjusted);
        if (MainSingleton.getInstance().config.getLuminosityThreshold() != 0) {
            adjusted = adjustLuminosityThreshold(adjusted, MainSingleton.getInstance().config.getLuminosityThreshold() / 100.0f);
        }
        if (GrabberSingleton.getInstance().isNightLightAuto() || MainSingleton.getInstance().config.getNightLight().equals(Enums.NightLight.ENABLED.getBaseI18n())) {
            adjusted = switch (MainSingleton.getInstance().config.getNightLightLvl()) {
                case 10 -> removeBlueAndMakeItWarm(adjusted, 1.0f, 1.0f, 0.7f);
                case 9 -> removeBlueAndMakeItWarm(adjusted, 0.95f, 0.95f, 0.6f);
                case 8 -> removeBlueAndMakeItWarm(adjusted, 0.85f, 0.90f, 0.5f);
                case 7 -> removeBlueAndMakeItWarm(adjusted, 0.75f, 0.90f, 0.4f);
                case 6 -> removeBlueAndMakeItWarm(adjusted, 0.65f, 0.85f, 0.3f);
                case 5 -> removeBlueAndMakeItWarm(adjusted, 0.55f, 0.75f, 0.2f);
                case 4 -> removeBlueAndMakeItWarm(adjusted, 0.45f, 0.65f, 0.1f);
                case 3 -> removeBlueAndMakeItWarm(adjusted, 0.35f, 0.55f, 0.1f);
                case 2 -> removeBlueAndMakeItWarm(adjusted, 0.25f, 0.45f, 0.0f);
                case 1 -> removeBlueAndMakeItWarm(adjusted, 0.15f, 0.35f, 0.0f);
                default -> adjusted;
            };
        }
        if (!active) adjusted = ColorFloat.BLACK;
        return adjusted;
    }

    /**
     * Resolves the gamma used for capture, highlight correction, and calibration previews.
     *
     * @param config profile providing the gamma settings
     * @return the current adaptive exponent when enabled, or the configured fixed exponent
     */
    public static double effectiveGamma(Configuration config) {
        return config.isEnableAutomaticGamma() ? Double.longBitsToDouble(currentGammaAtomic.get()) : config.getGamma();
    }

    /**
     * Applies the current fixed or adaptive gamma to a captured color.
     *
     * @param color the color to adjust
     * @return the gamma corrected color
     */
    static ColorFloat gammaCorrection(ColorFloat color) {
        return gammaCorrection(color, effectiveGamma(MainSingleton.getInstance().config));
    }

    /**
     * Converts a screen sample to LED drive values with the specified gamma.
     *
     * @param color source RGB components on the 0 to 255 scale
     * @param gamma exponent used for all three channels
     * @return gamma-corrected RGB components clamped to the 0 to 255 scale
     */
    public static ColorFloat gammaCorrection(ColorFloat color, double gamma) {
        return new ColorFloat(
                (float) (255.0 * Math.pow(color.r() / 255.0, gamma)),
                (float) (255.0 * Math.pow(color.g() / 255.0, gamma)),
                (float) (255.0 * Math.pow(color.b() / 255.0, gamma))
        ).clamp();
    }

    /**
     * If the color is too dark, increase its brightness.
     * Uses RGB-to-HSB float conversion to avoid intermediate integer rounding.
     *
     * @param color         RGB color in floats [0..255]
     * @param minBrightness minimum brightness in [0..1]
     * @return adjusted color
     */
    static ColorFloat adjustLuminosityThreshold(ColorFloat color, float minBrightness) {
        float[] hsb = ColorUtilities.RGBtoHSBFloat(color.r(), color.g(), color.b());
        if (hsb[2] < minBrightness) {
            hsb[2] = minBrightness;
        }
        float[] rgb = ColorUtilities.HSBtoRGBFloat(hsb[0], hsb[1], hsb[2]);
        return new ColorFloat(rgb[0], rgb[1], rgb[2]);
    }

    /**
     * Float-based night light correction.
     *
     * @param color          RGB color in floats [0..255]
     * @param blueReduction  blue reduction factor [0..1]
     * @param redBoost       red boost amount [0..1]
     * @param greenReduction green reduction amount [0..1]
     * @return warmed color
     */
    static ColorFloat removeBlueAndMakeItWarm(ColorFloat color, float blueReduction, float redBoost, float greenReduction) {
        // Get normalized RGB components (0-1)
        double r = color.r() / 255.0;
        double g = color.g() / 255.0;
        double b = color.b() / 255.0;
        // Remove almost all blue
        b *= (1 - blueReduction);
        // If the color is bright, make it much warmer
        double brightness = (r + g + b) / 3.0; // Average RGB brightness
        if (brightness > 0.5) { // If the color is bright
            r = Math.min(1.0, r + redBoost); // Strong red boost
            g = Math.max(0.0, g - greenReduction); // Reduce green to prevent greenish tint
        }
        // Convert back to 0-255 values
        return new ColorFloat(
                (float) (r * 255),
                (float) (g * 255),
                (float) (b * 255)
        );
    }

    /**
     * Applies HSL corrections and interpolates neighboring sectors before wrapping the hue on the color wheel.
     *
     * @param color RGB color with floating-point components on the 0 to 255 scale
     * @return corrected RGB color without intermediate integer quantization
     */
    static ColorFloat manageColorsFloat(ColorFloat color) {
        float[] hsl = ColorUtilities.RGBtoHSLFloat(color.r(), color.g(), color.b());
        HSLColor hslColor = new HSLColor();
        hslColor.setHue(hsl[0]);
        hslColor.setSaturation(hsl[1]);
        hslColor.setLightness(hsl[2]);
        HSLColor hslCorrectedColor = new HSLColor();
        hslCorrectedColor.setHue(0.0F);
        hslCorrectedColor.setSaturation(null);
        hslCorrectedColor.setLightness(null);
        float hsvDegree = hslColor.getHue() * Constants.DEGREE_360;
        if (MainSingleton.getInstance().config.getHueMap().get(Enums.ColorEnum.MASTER).getSaturation() != 0.0F
                || MainSingleton.getInstance().config.getHueMap().get(Enums.ColorEnum.MASTER).getLightness() != 0.0F) {
            hslCorrectedColor.setSaturation((float) hslColor.getSaturation() + MainSingleton.getInstance().config.getHueMap().get(Enums.ColorEnum.MASTER).getSaturation());
            hslColor.setSaturation(hslCorrectedColor.getSaturation());
            hslCorrectedColor.setLightness((float) hslColor.getLightness() + MainSingleton.getInstance().config.getHueMap().get(Enums.ColorEnum.MASTER).getLightness());
            hslColor.setLightness(hslCorrectedColor.getLightness());
        }
        boolean greyDetected = (hslColor.getSaturation() <= Constants.GREY_TOLERANCE);
        if (greyDetected) {
            if (MainSingleton.getInstance().config.getHueMap().get(Enums.ColorEnum.GREY).getLightness() != 0.0F) {
                correctGreyColors(hslColor, hslCorrectedColor);
            }
        } else if (hsvDegree >= Enums.ColorEnum.RED.getMin() || hsvDegree <= Enums.ColorEnum.RED.getMax()) {
            correctColors(hslColor, hslCorrectedColor, hsvDegree, Enums.ColorEnum.RED);
        } else if (hsvDegree >= Enums.ColorEnum.YELLOW.getMin() && hsvDegree <= Enums.ColorEnum.YELLOW.getMax()) {
            correctColors(hslColor, hslCorrectedColor, hsvDegree, Enums.ColorEnum.YELLOW);
        } else if (hsvDegree >= Enums.ColorEnum.GREEN.getMin() && hsvDegree <= Enums.ColorEnum.GREEN.getMax()) {
            correctColors(hslColor, hslCorrectedColor, hsvDegree, Enums.ColorEnum.GREEN);
        } else if (hsvDegree >= Enums.ColorEnum.CYAN.getMin() && hsvDegree <= Enums.ColorEnum.CYAN.getMax()) {
            correctColors(hslColor, hslCorrectedColor, hsvDegree, Enums.ColorEnum.CYAN);
        } else if (hsvDegree >= Enums.ColorEnum.BLUE.getMin() && hsvDegree <= Enums.ColorEnum.BLUE.getMax()) {
            correctColors(hslColor, hslCorrectedColor, hsvDegree, Enums.ColorEnum.BLUE);
        } else if (hsvDegree >= Enums.ColorEnum.MAGENTA.getMin() && hsvDegree <= Enums.ColorEnum.MAGENTA.getMax()) {
            correctColors(hslColor, hslCorrectedColor, hsvDegree, Enums.ColorEnum.MAGENTA);
        } else {
            log.error("HSV color out of range, this may cause flickering.");
        }
        if (hslCorrectedColor.getSaturation() != null || hslCorrectedColor.getLightness() != null || hslCorrectedColor.getHue() != 0) {
            float[] result = ColorUtilities.HSLtoRGBFloat(
                    correctedHue(hslColor, hslCorrectedColor),
                    hslCorrectedColor.getSaturation() != null ? hslCorrectedColor.getSaturation() : hslColor.getSaturation(),
                    hslCorrectedColor.getLightness() != null ? hslCorrectedColor.getLightness() : hslColor.getLightness()
            );
            return new ColorFloat(result[0], result[1], result[2]);
        }
        return color;
    }

    /**
     * Dynamically calculates and updates the display gamma value based on the current HDR/SDR status.
     * ADAPTIVE_GAMMA_FLOOR:
     * Defines how low the gamma is allowed to drop in dark scenes.
     * It is expressed as a multiplier of the configured gamma.
     * A lower value increases brightness and visibility in very dark content,
     * while a higher value keeps the image closer to the original gamma curve.
     * ADAPTIVE_GAMMA_DARK_SCENE_THRESHOLD:
     * Brightness level below which the system applies the full adaptive gamma effect.
     * When the average scene brightness is under this threshold, gamma is clamped
     * to the minimum value (gamma floor), ensuring maximum enhancement in dark scenes.
     * ADAPTIVE_GAMMA_BRIGHT_SCENE_THRESHOLD:
     * Brightness level above which adaptive gamma is fully disabled.
     * When the scene is brighter than this threshold, gamma returns to the
     * configured value, preserving color accuracy in well‑lit content.
     * ADAPTIVE_GAMMA_DEAD_ZONE
     * convergence speed: 0=no update, 1=instant
     * ADAPTIVE_GAMMA_SMOOTHING_FACTOR
     * minimum gamma delta to trigger an update
     * The range between DARK_SCENE_THRESHOLD and BRIGHT_SCENE_THRESHOLD defines
     * the smooth transition zone where gamma gradually shifts from the minimum
     * adaptive value back to the normal configured gamma using a smoothstep curve.
     */
    public static void updateGamma() {
        String level = MainSingleton.getInstance().config.getGammaLevel();
        boolean hdr = MainSingleton.getInstance().isHdrActive();
        double floor = hdr ? Constants.ADAPTIVE_GAMMA_FLOOR_HDR : Constants.ADAPTIVE_GAMMA_FLOOR_SDR;
        double floorDifference = hdr ? Constants.ADAPTIVE_GAMMA_FLOOR_DIFFERENCE_HDR : Constants.ADAPTIVE_GAMMA_FLOOR_DIFFERENCE_SDR;
        if (Enums.GammaLevel.HIGH.getBaseI18n().equals(level))
            floor = floor + (floorDifference * 2);
        else if (Enums.GammaLevel.MEDIUM.getBaseI18n().equals(level))
            floor = floor + floorDifference;
        double darkThreshold = hdr ? Constants.ADAPTIVE_GAMMA_DARK_SCENE_THRESHOLD_HDR : Constants.ADAPTIVE_GAMMA_DARK_SCENE_THRESHOLD_SDR;
        double brightThreshold = hdr ? Constants.ADAPTIVE_GAMMA_BRIGHT_SCENE_THRESHOLD_HDR : Constants.ADAPTIVE_GAMMA_BRIGHT_SCENE_THRESHOLD_SDR;
        double configGamma = MainSingleton.getInstance().config.getGamma();
        double currentAvgBrightness = Double.longBitsToDouble(currentAvgBrightnessAtomic.get());
        double dynamicFloor = floor + (1.0 - floor) * Math.clamp(currentAvgBrightness / brightThreshold, 0.0, 1.0);
        double minGamma = configGamma * dynamicFloor;
        double adaptiveGamma = minGamma + (configGamma - minGamma) * currentAvgBrightness;
        double t = Math.clamp((currentAvgBrightness - darkThreshold) / (brightThreshold - darkThreshold), 0.0, 1.0);
        t = t * t * (3 - 2 * t);
        double targetGamma = adaptiveGamma + (configGamma - adaptiveGamma) * t;
        double currentGamma = Double.longBitsToDouble(currentGammaAtomic.get());
        double gamma = getGamma(targetGamma, currentGamma, configGamma);
        currentGammaAtomic.set(Double.doubleToLongBits(gamma));
    }

    /**
     * Calculates the gamma value based on the target gamma, current gamma, and config gamma,
     * applying adaptive smoothing if necessary and honoring certain configuration parameters.
     *
     * @param targetGamma  the desired target gamma value
     * @param currentGamma the current gamma value
     * @param configGamma  the configuration-defined gamma value
     * @return the calculated gamma value after applying adaptive smoothing and respecting configuration settings
     */
    private static double getGamma(double targetGamma, double currentGamma, double configGamma) {
        double gammaDelta = Math.abs(targetGamma - currentGamma);
        double gamma;
        if (!MainSingleton.getInstance().config.isEnableAutomaticGamma() || Math.abs(targetGamma - configGamma) < Constants.ADAPTIVE_GAMMA_DEAD_ZONE) {
            // Bright scene, target is effectively configGamma, snap directly to avoid asymptotic trap.
            gamma = configGamma;
        } else if (gammaDelta < Constants.ADAPTIVE_GAMMA_DEAD_ZONE) {
            gamma = currentGamma;
        } else {
            gamma = Constants.ADAPTIVE_GAMMA_SMOOTHING_FACTOR * targetGamma + (1.0 - Constants.ADAPTIVE_GAMMA_SMOOTHING_FACTOR) * currentGamma;
        }
        return gamma;
    }

    /**
     * Computes and updates the current average brightness across an array of LED colors.
     * Brightness for each color is determined by averaging its normalized red, green, and blue components.
     * The method then calculates the mean of these values to update the overall average brightness.
     * Used to calculate the dynamic gamma when HDR is ON.
     *
     * @param leds An array of Color objects representing the current state of each LED
     */
    static void updateAvgBrightness(ColorFloat[] leds) {
        double sum = 0;
        for (ColorFloat c : leds) {
            sum += (c.r() + c.g() + c.b()) / (255.0 * 3);
        }
        double newBrightness = sum / leds.length;
        currentAvgBrightnessAtomic.set(Double.doubleToLongBits(newBrightness));
    }

    /**
     * Get the average color from the screen buffer section as a ColorFloat,
     * preserving floating-point precision for downstream corrections.
     *
     * @param ledCoordinate led X,Y coordinates
     * @param osScaling     OS scaling percentage
     * @return the average color as ColorFloat
     */
    static ColorFloat getAverageColor(LEDCoordinate ledCoordinate, int osScaling) {
        return getAverageColor(ledCoordinate, osScaling, false);
    }

    /**
     * Averages the configured LED zone in a desktop frame or power-saving screenshot.
     *
     * @param ledCoordinate        led X,Y coordinates
     * @param osScaling            OS scaling percentage
     * @param getAverageScreenshot if the buffer comes from a screenshot, apply os scaling
     * @return the corrected average color, or black for an inactive LED
     */
    public static ColorFloat getAverageColor(LEDCoordinate ledCoordinate, int osScaling, boolean getAverageScreenshot) {
        int xCoordinate;
        int yCoordinate;
        if (getAverageScreenshot || MainSingleton.getInstance().config.getCaptureMethod().equals(Configuration.CaptureMethod.CPU.name())) {
            xCoordinate = ((ledCoordinate.getX() * 100) / osScaling);
            yCoordinate = ((ledCoordinate.getY() * 100) / osScaling);
        } else {
            xCoordinate = ledCoordinate.getX();
            yCoordinate = ledCoordinate.getY();
        }
        return averageRegion(GrabberSingleton.getInstance().screen, xCoordinate, yCoordinate,
                ledCoordinate.getWidth(), ledCoordinate.getHeight(), ledCoordinate.isActive());
    }

    /**
     * Averages a rectangle already expressed in captured pixels and applies the capture corrections.
     *
     * @param screen       captured desktop image
     * @param xCoordinate  first column to sample
     * @param yCoordinate  first row to sample
     * @param regionWidth  number of columns to sample
     * @param regionHeight number of rows to sample
     * @param active       whether the LED is enabled
     * @return the corrected average color, or black for an inactive LED
     */
    private static ColorFloat averageRegion(BufferedImage screen, int xCoordinate, int yCoordinate,
                                            int regionWidth, int regionHeight, boolean active) {
        int r = 0, g = 0, b = 0;
        int pickNumber = 0;
        int width = screen.getWidth() - 1;
        int height = screen.getHeight() - 1;
        for (int x = 0; x < regionWidth; x++) {
            for (int y = 0; y < regionHeight; y++) {
                int offsetX = (xCoordinate + x);
                int offsetY = (yCoordinate + y);
                int rgb = screen.getRGB(Math.min(offsetX, width), Math.min(offsetY, height));
                r += (rgb >> 16) & 0xFF;
                g += (rgb >> 8) & 0xFF;
                b += rgb & 0xFF;
                pickNumber++;
            }
        }
        return correctColors(r, g, b, pickNumber, active);
    }

    /**
     * Set the average color on all LEDs
     */
    static void averageOnAllLeds(ColorFloat[] leds) {
        ImageProcessor.updateAvgBrightness(leds);
        ImageProcessor.updateGamma();
        if (Enums.Algo.AVG_ALL_COLOR.getBaseI18n().equals(MainSingleton.getInstance().config.getAlgo())) {
            ColorFloat avgColor = ImageProcessor.getAverageForAllZones(leds);
            Arrays.fill(leds, avgColor);
        }
    }

    /**
     * Applies the configured color temperature to the captured LED colors in place.
     *
     * @param leds frame of floating-point RGB colors whose entries receive the temperature correction
     */
    public static void adjustStripWhiteBalance(ColorFloat[] leds) {
        int whiteTemperature = MainSingleton.getInstance().config.getWhiteTemperature();
        if (whiteTemperature != Constants.DEFAULT_WHITE_TEMP) {
            int tempOffset = whiteTemperatureOffset(whiteTemperature);
            for (int i = 0; i < leds.length; i++) {
                leds[i] = adjustWhiteBalance(leds[i], tempOffset);
            }
        }
    }

    /**
     * Applies the capture pipeline's color temperature to a calibration sample.
     *
     * @param color            sample RGB components on the 0 to 255 scale
     * @param whiteTemperature configured temperature in hundreds of kelvin, with 65 representing 6500 K
     * @return the sample at the neutral temperature or the temperature-adjusted color otherwise
     */
    public static ColorFloat applyWhiteTemperature(ColorFloat color, int whiteTemperature) {
        return whiteTemperature == Constants.DEFAULT_WHITE_TEMP
                ? color : adjustWhiteBalance(color, whiteTemperatureOffset(whiteTemperature));
    }

    /**
     * Converts a configured color temperature to the offset used by the capture pipeline.
     *
     * @param whiteTemperature configured temperature in hundreds of kelvin
     * @return signed correction offset, with positive values warming the color and negative values cooling it
     */
    private static int whiteTemperatureOffset(int whiteTemperature) {
        return (Constants.DEFAULT_WHITE_TEMP - whiteTemperature) * 20;
    }

    /**
     * Adjust white balance for a single color — float-based version.
     *
     * @param color       to adjust
     * @param temperature to adjust
     * @return adjusted color as ColorFloat
     */
    static ColorFloat adjustWhiteBalance(ColorFloat color, int temperature) {
        float factor = temperature / 100.0f;
        float r = color.r();
        float g = color.g();
        float b = color.b();
        // Get original luminance value
        float originalLuminance = (r * 0.299f + g * 0.587f + b * 0.114f) / 255.0f;
        if (temperature > 0) { // warmer
            r *= (float) (1.0 + factor * 0.2);
            g *= (float) (1.0 + factor * 0.03);
            b *= (float) (1.0 - factor * 0.1);
        } else { // colder
            r *= (float) (1.0 + factor * 0.1);
            g *= (float) (1.0 + factor * 0.03);
            b *= (float) (1.0 - factor * 0.2);
        }
        // Color normalization without loss of luminosity
        float newLuminance = (r * 0.299f + g * 0.587f + b * 0.114f) / 255.0f;
        float scale = originalLuminance / (newLuminance + 0.001f);
        r *= scale;
        g *= scale;
        b *= scale;
        return new ColorFloat(r, g, b).clamp();
    }

    /**
     * Auto detect black bars when screen grabbing, set Fullscreen, Letterbox or Pillarbox accordingly
     *
     * @param width     screen width with scale ratio
     * @param height    screen height with scale ratio
     * @param rgbBuffer full screen captured buffer
     */
    public static void autodetectBlackBars(int width, int height, IntBuffer rgbBuffer) {
        int intBufferSize = (width * height) - 1;
        int[][] blackPixelMatrix;
        blackPixelMatrix = calculateBlackPixels(Enums.AspectRatio.LETTERBOX, width, height, intBufferSize, rgbBuffer);
        boolean letterbox = hasBlackBars(blackPixelMatrix);
        blackPixelMatrix = calculateBlackPixels(Enums.AspectRatio.PILLARBOX, width, height, intBufferSize, rgbBuffer);
        boolean pillarbox = false;
        if (!letterbox) {
            pillarbox = hasBlackBars(blackPixelMatrix);
        }
        Enums.AspectRatio detected;
        if (letterbox) {
            detected = Enums.AspectRatio.LETTERBOX;
        } else if (pillarbox) {
            detected = Enums.AspectRatio.PILLARBOX;
        } else {
            detected = Enums.AspectRatio.FULLSCREEN;
        }
        // debounce logic
        if (detected == pendingAspectRatio) {
            consecutiveDetections++;
        } else {
            pendingAspectRatio = detected;
            consecutiveDetections = 1;
        }
        if (consecutiveDetections >= Constants.REQUIRED_CONFIRMATIONS) {
            applyAspectRatio(pendingAspectRatio);
            consecutiveDetections = 0;
        }
    }

    /**
     * Apply aspect ratio change after debounce
     *
     * @param aspectRatio aspect ratio to use
     */
    private static void applyAspectRatio(Enums.AspectRatio aspectRatio) {
        var testCanvas = GuiSingleton.getInstance().testCanvas;
        if (testCanvas != null && testCanvas.isCaptureWindowVisible()) {
            return;
        }
        if (MainSingleton.getInstance().config.getDefaultLedMatrix().equals(aspectRatio.getBaseI18n())) {
            return;
        }
        MainSingleton.getInstance().config.setDefaultLedMatrix(aspectRatio.getBaseI18n());
        GStreamerGrabber.ledMatrix = MainSingleton.getInstance().config.getLedMatrixInUse(aspectRatio.getBaseI18n());
        log.info("Switching to {} aspect ratio (confirmed).", aspectRatio.getBaseI18n());
        if (MainSingleton.getInstance().config.isMqttEnable()) {
            NetworkManager.publishToTopic(NetworkManager.getTopic(Constants.TOPIC_ASPECT_RATIO), aspectRatio.getBaseI18n());
        }
    }

    /**
     * Calculate black pixels and put it into an array, works for every supported aspect ratios
     *
     * @param aspectRatio   If not Letterbox is Pillarbox
     * @param width         screen width with scale ratio
     * @param height        screen height with scale ratio
     * @param intBufferSize buffer size
     * @param rgbBuffer     full screen captured buffer
     * @return black pixels array, 0 for light pixel, 1 for black pixel
     */
    static int[][] calculateBlackPixels(Enums.AspectRatio aspectRatio, int width, int height, int intBufferSize, IntBuffer rgbBuffer) {
        int[][] blackPixelMatrix = new int[3][Constants.NUMBER_OF_AREA_TO_CHECK];
        int offsetX;
        int offsetY;
        int chunkSize = (aspectRatio == Enums.AspectRatio.LETTERBOX ? width : height) / Constants.NUMBER_OF_AREA_TO_CHECK;
        int threeWayOffset;
        for (int i = 0; i < (Constants.NUMBER_OF_AREA_TO_CHECK * 3); i++) {
            int j;
            int columnRowIndex;
            if (i < Constants.NUMBER_OF_AREA_TO_CHECK) {
                threeWayOffset = calculateBorders(aspectRatio);
                columnRowIndex = i;
                j = 0;
            } else if (i < (Constants.NUMBER_OF_AREA_TO_CHECK * 2)) {
                threeWayOffset = (aspectRatio == Enums.AspectRatio.LETTERBOX ? height : width) / 2;
                columnRowIndex = i - Constants.NUMBER_OF_AREA_TO_CHECK;
                j = 1;
            } else {
                threeWayOffset = (aspectRatio == Enums.AspectRatio.LETTERBOX ? height : width) - calculateBorders(aspectRatio);
                columnRowIndex = i - (Constants.NUMBER_OF_AREA_TO_CHECK * 2);
                j = 2;
            }
            int chunkSizeOffset = (i > 0) ? chunkSize * columnRowIndex : chunkSize;
            // If not Letterbox is Pillarbox
            if (aspectRatio == Enums.AspectRatio.LETTERBOX) {
                offsetX = chunkSizeOffset;
                offsetY = threeWayOffset;
            } else {
                offsetX = threeWayOffset;
                offsetY = chunkSizeOffset;
            }
            int r, g, b;
            // DUPL
            if (rgbBuffer != null) {
                int widthPlusStride = getWidthPlusStride(width, height, rgbBuffer);
                int bufferOffset = (Math.min(offsetX, widthPlusStride))
                        + ((offsetY < height) ? (offsetY * widthPlusStride) : (height * widthPlusStride));
                int rgb = rgbBuffer.get(Math.min(intBufferSize, bufferOffset));
                r = rgb >> 16 & 0xFF;
                g = rgb >> 8 & 0xFF;
                b = rgb & 0xFF;
            } else { // Other methods
                int rgb = GrabberSingleton.getInstance().screen.getRGB(Math.min(offsetX, width), Math.min(offsetY, height));
                Color color = new Color(rgb);
                r = color.getRed();
                g = color.getGreen();
                b = color.getBlue();
            }
            if (r <= Constants.DEEP_BLACK_CHANNEL_TOLERANCE && g <= Constants.DEEP_BLACK_CHANNEL_TOLERANCE && b <= Constants.DEEP_BLACK_CHANNEL_TOLERANCE) {
                blackPixelMatrix[j][columnRowIndex] = 1;
            } else {
                blackPixelMatrix[j][columnRowIndex] = 0;
            }
        }
        return blackPixelMatrix;
    }

    /**
     * Check if black bars are detected based on black pixel matrix
     *
     * @param blackPixelMatrix contains black and non black pixels
     * @return boolean if black bars are present
     */
    static boolean hasBlackBars(int[][] blackPixelMatrix) {
        int topMatrix = Arrays.stream(blackPixelMatrix[0]).sum();
        int centerMatrix = Arrays.stream(blackPixelMatrix[1]).sum();
        int bottomMatrix = Arrays.stream(blackPixelMatrix[2]).sum();
        // Black borders must be almost (not necessarily fully) black: allow a few dirty areas to avoid false switches to fullscreen caused by noise inside the black bars
        int blackBorderMinimum = (Constants.NUMBER_OF_AREA_TO_CHECK * Constants.BLACK_BAR_MINIMUM_PCT) / 100;
        boolean topBlack = topMatrix >= blackBorderMinimum;
        boolean bottomBlack = bottomMatrix >= blackBorderMinimum;
        // Only report a detection if the center row is not fully black (a fully black screen is not letterbox/pillarbox).
        return topBlack && centerMatrix < Constants.NUMBER_OF_AREA_TO_CHECK && bottomBlack;
    }

    /**
     * Calculate borders for auto aspect ratio
     *
     * @param aspectRatio Letterbox or Pillarbox
     * @return borders
     */
    public static int calculateBorders(Enums.AspectRatio aspectRatio) {
        if (aspectRatio == Enums.AspectRatio.LETTERBOX) {
            return Math.max(0, (((MainSingleton.getInstance().config.getScreenResY() * Constants.AR_LETTERBOX_GAP) / Constants.REFERENCE_RESOLUTION_FOR_SCALING_Y) / MainSingleton.getInstance().config.getResamplingFactor()) - 5);
        } else {
            return Math.max(0, (((MainSingleton.getInstance().config.getScreenResY() * Constants.AR_PILLARBOX_GAP) / Constants.REFERENCE_RESOLUTION_FOR_SCALING_Y) / MainSingleton.getInstance().config.getResamplingFactor()) - 5);
        }
    }

    /**
     * Applies the current HSL correction to a preview color, including hue wrapping across red.
     *
     * @param color original RGB sample with components on the 0 to 255 scale
     * @return corrected RGB color with 8-bit components
     */
    @SuppressWarnings("all")
    public static Color manageColors(Color color) {
        float[] hsl = ColorUtilities.RGBtoHSL(color, null);
        // Current color without corrections
        HSLColor hslColor = new HSLColor();
        hslColor.setHue(hsl[0]);
        hslColor.setSaturation(hsl[1]);
        hslColor.setLightness(hsl[2]);
        // Current color with corrections
        HSLColor hslCorrectedColor = new HSLColor();
        hslCorrectedColor.setHue(0.0F);
        hslCorrectedColor.setSaturation(null);
        hslCorrectedColor.setLightness(null);
        float hsvDegree = hslColor.getHue() * Constants.DEGREE_360;
        // Master channel adds to all color channels
        if (MainSingleton.getInstance().config.getHueMap().get(Enums.ColorEnum.MASTER).getSaturation() != 0.0F
                || MainSingleton.getInstance().config.getHueMap().get(Enums.ColorEnum.MASTER).getLightness() != 0.0F) {
            hslCorrectedColor.setSaturation((float) hslColor.getSaturation() + MainSingleton.getInstance().config.getHueMap().get(Enums.ColorEnum.MASTER).getSaturation());
            hslColor.setSaturation(hslCorrectedColor.getSaturation());
            hslCorrectedColor.setLightness((float) hslColor.getLightness() + MainSingleton.getInstance().config.getHueMap().get(Enums.ColorEnum.MASTER).getLightness());
            hslColor.setLightness(hslCorrectedColor.getLightness());
        }
        // Colors channels
        boolean greyDetected = (hslColor.getSaturation() <= Constants.GREY_TOLERANCE);
        if (greyDetected) {
            if (MainSingleton.getInstance().config.getHueMap().get(Enums.ColorEnum.GREY).getLightness() != 0.0F) {
                correctGreyColors(hslColor, hslCorrectedColor);
            }
        } else if (hsvDegree >= Enums.ColorEnum.RED.getMin() || hsvDegree <= Enums.ColorEnum.RED.getMax() && !greyDetected) {
            correctColors(hslColor, hslCorrectedColor, hsvDegree, Enums.ColorEnum.RED);
        } else if (hsvDegree >= Enums.ColorEnum.YELLOW.getMin() && hsvDegree <= Enums.ColorEnum.YELLOW.getMax()) {
            correctColors(hslColor, hslCorrectedColor, hsvDegree, Enums.ColorEnum.YELLOW);
        } else if (hsvDegree >= Enums.ColorEnum.GREEN.getMin() && hsvDegree <= Enums.ColorEnum.GREEN.getMax()) {
            correctColors(hslColor, hslCorrectedColor, hsvDegree, Enums.ColorEnum.GREEN);
        } else if (hsvDegree >= Enums.ColorEnum.CYAN.getMin() && hsvDegree <= Enums.ColorEnum.CYAN.getMax()) {
            correctColors(hslColor, hslCorrectedColor, hsvDegree, Enums.ColorEnum.CYAN);
        } else if (hsvDegree >= Enums.ColorEnum.BLUE.getMin() && hsvDegree <= Enums.ColorEnum.BLUE.getMax()) {
            correctColors(hslColor, hslCorrectedColor, hsvDegree, Enums.ColorEnum.BLUE);
        } else if (hsvDegree >= Enums.ColorEnum.MAGENTA.getMin() && hsvDegree <= Enums.ColorEnum.MAGENTA.getMax()) {
            correctColors(hslColor, hslCorrectedColor, hsvDegree, Enums.ColorEnum.MAGENTA);
        } else {
            log.error("HSV color out of range, this may cause flickering.");
        }
        if (hslCorrectedColor.getSaturation() != null || hslCorrectedColor.getLightness() != null || hslCorrectedColor.getHue() != 0) {
            return ColorUtilities.HSLtoRGB(correctedHue(hslColor, hslCorrectedColor),
                    hslCorrectedColor.getSaturation() != null ? hslCorrectedColor.getSaturation() : hslColor.getSaturation(),
                    hslCorrectedColor.getLightness() != null ? hslCorrectedColor.getLightness() : hslColor.getLightness());
        }
        return color;
    }

    /**
     * Applies the hue shift and wraps across red in either direction.
     *
     * @param color      original HSL color with hue expressed as a fraction of a turn
     * @param correction HSL adjustment with the hue shift expressed as a fraction of a turn
     * @return shifted hue in the range [0, 1)
     */
    private static float correctedHue(HSLColor color, HSLColor correction) {
        float hue = color.getHue() + correction.getHue();
        return hue - (float) Math.floor(hue);
    }

    /**
     * Correct colors using the stored values
     *
     * @param hslColor          contains current HSL values without corrections
     * @param hslCorrectedColor contains current HSL values corrections
     * @param hsvDegree         current HSV value in degree 0-360°
     * @param currentColor      current color enum
     */
    private static void correctColors(HSLColor hslColor, HSLColor hslCorrectedColor, float hsvDegree, Enums.ColorEnum currentColor) {
        hslCorrectedColor.setHue(hslCorrectedColor.getHue() + (MainSingleton.getInstance().config.getHueMap().get(currentColor).getHue() / Constants.DEGREE_360));
        if (MainSingleton.getInstance().config.getHueMap().get(currentColor).getSaturation() != 0.0F || MainSingleton.getInstance().config.getHueMap().get(currentColor).getLightness() != 0.0F) {
            hslCorrectedColor.setSaturation((float) hslColor.getSaturation() + MainSingleton.getInstance().config.getHueMap().get(currentColor).getSaturation());
            hslCorrectedColor.setLightness((float) hslColor.getLightness() + MainSingleton.getInstance().config.getHueMap().get(currentColor).getLightness());
        }
        hslCorrectedColor.setHue(neighboringColors(hslCorrectedColor.getHue(), hsvDegree, hslCorrectedColor.getHue(), currentColor, Enums.HSL.H));
        hslCorrectedColor.setSaturation(neighboringColors(hslColor.getSaturation(), hsvDegree, hslCorrectedColor.getSaturation(), currentColor, Enums.HSL.S));
        hslCorrectedColor.setLightness(neighboringColors(hslColor.getLightness(), hsvDegree, hslCorrectedColor.getLightness(), currentColor, Enums.HSL.L));
    }

    /**
     * Correct grey colors using the stored values
     *
     * @param hslColor          contains current HSL values without corrections
     * @param hslCorrectedColor contains current HSL values corrections
     */
    private static void correctGreyColors(HSLColor hslColor, HSLColor hslCorrectedColor) {
        if (MainSingleton.getInstance().config.getHueMap().get(Enums.ColorEnum.GREY).getLightness() != 0.0F) {
            // Add lightness as percentage to the current ones
            hslCorrectedColor.setLightness(hslColor.getLightness() * (MainSingleton.getInstance().config.getHueMap().get(Enums.ColorEnum.GREY).getLightness() + 1.0F));
        }
    }

    /**
     * Affects values based on neighboring colors, red channel requires a different behaviour since
     * it's in between 330° and 30° in the HSL scale
     *
     * @param value        saturation or lightness
     * @param hsvDegree    current HSV value in degree 0-360°
     * @param valueToUse   updated value to use from previous computation
     * @param currentColor current color enum
     * @param hslToUse     use H, S or L
     * @return influenced value
     */
    @SuppressWarnings("all")
    private static Float neighboringColors(float value, float hsvDegree, Float valueToUse, Enums.ColorEnum currentColor, Enums.HSL hslToUse) {
        float nextColorSetting = 0, prevColorSetting = 0;
        switch (hslToUse) {
            case H -> {
                nextColorSetting = MainSingleton.getInstance().config.getHueMap().get(currentColor.next()).getHue() / Constants.DEGREE_360;
                prevColorSetting = MainSingleton.getInstance().config.getHueMap().get(currentColor.prev()).getHue() / Constants.DEGREE_360;
            }
            case S -> {
                nextColorSetting = MainSingleton.getInstance().config.getHueMap().get(currentColor.next()).getSaturation();
                prevColorSetting = MainSingleton.getInstance().config.getHueMap().get(currentColor.prev()).getSaturation();
            }
            case L -> {
                nextColorSetting = MainSingleton.getInstance().config.getHueMap().get(currentColor.next()).getLightness();
                prevColorSetting = MainSingleton.getInstance().config.getHueMap().get(currentColor.prev()).getLightness();
            }
        }
        // Next color
        float nextColorLimitHSL = currentColor.next().getMin();
        if ((hsvDegree >= nextColorLimitHSL - Constants.HSL_TOLERANCE) && (hsvDegree < Enums.ColorEnum.RED.getMin())) {
            float correctionUnit = nextColorSetting / Constants.HSL_TOLERANCE;
            float distance = nextColorLimitHSL - hsvDegree;
            if (valueToUse == null) valueToUse = value;
            valueToUse += correctionUnit * (Constants.HSL_TOLERANCE - distance);
        }
        // Previous color
        float prevColorLimitHSL = currentColor.prev().getMax();
        if ((hsvDegree <= prevColorLimitHSL + Constants.HSL_TOLERANCE) && (hsvDegree > Enums.ColorEnum.RED.getMax())) {
            float correctionUnit = prevColorSetting / Constants.HSL_TOLERANCE;
            if (hsvDegree == 0) hsvDegree = 360;
            float distance = hsvDegree - prevColorLimitHSL;
            if (valueToUse == null) valueToUse = value;
            valueToUse += correctionUnit * (Constants.HSL_TOLERANCE - distance);
        }
        return valueToUse;
    }

    /**
     * Maps a capture zone to a satellite segment without rounding the RGB channels.
     * Each output covers an equal span of the source. Fractional boundaries split
     * the contribution of a source LED between its neighbors. Missing zones stay black.
     *
     * @param source  colors in capture order
     * @param zone    stored name of the selected zone
     * @param target  satellite samples in logical order
     * @param offset  first destination index
     * @param count   number of destination LEDs in this segment
     * @param uniform whether the entire segment shares the zone average
     */
    public static void resampleZone(ColorFloat[] source, String zone, ColorFloat[] target, int offset, int count, boolean uniform) {
        if (count == 0) return;
        var range = LEDCoordinate.satelliteRange(zone, source.length);
        int first = range.start() - 1;
        int length = range.end() - first;
        if (first < 0 || length <= 0 || range.end() > source.length) {
            Arrays.fill(target, offset, offset + count, ColorFloat.BLACK);
            return;
        }
        if (!uniform && length == count) {
            System.arraycopy(source, first, target, offset, count);
            return;
        }
        // Integer boundaries avoid drift. One source LED spans 'bins' units,
        // and each output bin spans 'length' units, including the final bin.
        int bins = uniform ? 1 : count;
        for (int i = 0; i < bins; i++) {
            long start = (long) i * length;
            long end = start + length;
            double red = 0, green = 0, blue = 0;
            for (long position = start; position < end; ) {
                int index = (int) (position / bins);
                long next = Math.min(end, (long) (index + 1) * bins);
                double weight = next - position;
                ColorFloat color = source[first + index];
                red += color.r() * weight;
                green += color.g() * weight;
                blue += color.b() * weight;
                position = next;
            }
            target[offset + i] = new ColorFloat((float) (red / length), (float) (green / length), (float) (blue / length));
        }
        if (uniform) Arrays.fill(target, offset, offset + count, target[offset]);
    }

    /**
     * Add N colors for every Zone
     *
     * @param leds       array of colors to send
     * @param sat        satellite where to send colors
     * @param zoneDetail record with start end position
     * @return color array
     */
    public static java.util.List<Color> padColors(Color[] leds, Satellite sat, LEDCoordinate.getStartEndLeds zoneDetail) {
        int zoneStart = zoneDetail.start() - 1;
        int zoneNumLed = (zoneDetail.end() - zoneDetail.start()) + 1;
        int satNumLed = Integer.parseInt(sat.getLedNum());
        List<Color> clonedLeds;
        clonedLeds = new LinkedList<>();
        int multiplier = (int) Math.abs((double) satNumLed / zoneNumLed);
        for (int lIdx = 0; lIdx < zoneNumLed; lIdx++) {
            clonedLeds.add(leds[zoneStart + lIdx]);
            for (int j = 0; j < multiplier - 1; j++) {
                clonedLeds.add(leds[zoneStart + lIdx]);
            }
        }
        return addLeds(satNumLed, clonedLeds);
    }

    /**
     * Add colors on the head and the tail of the color list
     *
     * @param satNumLed  max number of LEDs on the satellite
     * @param clonedLeds array to use for the satellite
     * @return color array
     */
    private static List<Color> addLeds(int satNumLed, List<Color> clonedLeds) {
        int colorToAdd = satNumLed - clonedLeds.size();
        int colorAdded = 0;
        if (colorToAdd > 0) {
            int addEveryLed = Math.abs(clonedLeds.size() / colorToAdd);
            int addIdx = 0;
            ListIterator<Color> iterator = clonedLeds.listIterator();
            while (iterator.hasNext() && colorAdded < colorToAdd) {
                Color c = iterator.next();
                if (addIdx == addEveryLed) {
                    colorAdded++;
                    iterator.add(c);
                    addIdx = 0;
                }
                addIdx++;
            }
            for (int i = clonedLeds.size(); i < satNumLed; i++) {
                clonedLeds.add(clonedLeds.getLast());
            }
        }
        return clonedLeds;
    }

    /**
     * When a satellite has less LEDs than the number of captured zones, reduce colors on the array
     *
     * @param leds       array of colors to send
     * @param sat        satellite where to send colors
     * @param zoneDetail record with start end position
     * @return reduced array
     */
    public static java.util.List<Color> reduceColors(Color[] leds, Satellite sat, LEDCoordinate.getStartEndLeds zoneDetail) {
        int zoneStart = zoneDetail.start() - 1;
        int zoneNumLed = (zoneDetail.end() - zoneDetail.start()) + 1;
        int satNumLed = Integer.parseInt(sat.getLedNum());
        List<Color> clonedLeds;
        clonedLeds = new LinkedList<>();
        int divider = (int) Math.ceil((double) zoneNumLed / satNumLed);
        int r = 0, g = 0, b = 0;
        for (int i = 0; i < zoneNumLed; i++) {
            r += leds[zoneStart + i].getRed();
            g += leds[zoneStart + i].getGreen();
            b += leds[zoneStart + i].getBlue();
            if (i % divider == 0) {
                clonedLeds.add(new Color(r / divider, g / divider, b / divider));
                r = 0;
                g = 0;
                b = 0;
            }
        }
        return addLeds(satNumLed, clonedLeds);
    }

    /**
     * Returns an array of colors containing the average for all zones.
     *
     * @param leds      original array of colors
     * @param zoneStart captured zone, start
     * @param zoneEnd   captured zone, end
     * @return avg color from every capture zones
     */
    public static Color getAverageForAllZones(Color[] leds, int zoneStart, int zoneEnd) {
        int rAccumulator = 0;
        int gAccumulator = 0;
        int bAccumulator = 0;
        for (int i = zoneStart; i < zoneEnd; i++) {
            rAccumulator += leds[i].getRed();
            gAccumulator += leds[i].getGreen();
            bAccumulator += leds[i].getBlue();
        }
        int zoneNum = (zoneEnd - zoneStart) + 1;
        return new Color(rAccumulator / zoneNum,
                gAccumulator / zoneNum,
                bAccumulator / zoneNum);
    }

    /**
     * Compute the average color across all LED coordinates — float-based version.
     */
    static ColorFloat getAverageForAllZones(ColorFloat[] leds) {
        float rSum = 0, gSum = 0, bSum = 0;
        for (ColorFloat led : leds) {
            rSum += led.r();
            gSum += led.g();
            bSum += led.b();
        }
        return new ColorFloat(rSum / leds.length, gSum / leds.length, bSum / leds.length);
    }

    /**
     * The Exponential Moving Average (EMA) is a type of moving average that assigns more weight to recent data points,
     * making it more responsive to changes compared to the Simple Moving Average (SMA).
     * Unlike SMA, which gives equal weight to all past values, EMA prioritizes recent values,
     * making it more adaptive to rapid changes while still reducing noise.
     * Why Use EMA?
     * - Smoother Transitions
     * - Reduces flickering in color changes.
     * - Creates more natural-looking transitions.
     * - Faster Adaptation to Changes
     * - Avoids excessive lag while still filtering out sudden noise.
     * - Balances Stability and Real-Time Responsiveness
     * - Keeps the colors steady while allowing smooth adaptation to screen changes.
     * A low β (e.g., 0.2) → Smoother but slower response (better for cinematic effects).
     * A high β (e.g., 0.5 - 0.7) → Faster adaptation (better for gaming or fast motion).
     * The configured weight is applied unchanged on each update, so lower
     * update rates intentionally produce longer transitions.
     *
     * @param leds leds array that will be sent to the strip
     */
    public static void exponentialMovingAverage(ColorFloat[] leds) {
        var config = MainSingleton.getInstance().config;
        float alpha = config.getSmoothingType().equals(Enums.Smoothing.DISABLED.getBaseI18n())
                ? 0f : config.getEmaAlpha();
        colorSmoothing.apply(leds, alpha);
    }

    /**
     * Return the stride of the buffer
     * <p>
     * NOTE: this is unnecessary when using GSTREAMER_PIPELINE_WINDOWS_HARDWARE_HANDLE_SYSTEM_MEMORY and GSTREAMER_PIPELINE_DDUPL_SYSTEM_MEMORY
     * System memory pipeline needs d3d11download element that copies the buffer from video memory to system memory.
     * During this copy, d3d11download aligns the memory and the copied buffer contains zero strides.
     * We want to avoid this expensive copy to system memory, and we want to use the buffer direct from the video memory.
     * Video memory is not aligned, and we need to align it by calculating the correct stride.
     * To have a visual example of "non-aligned memory" you can run a resolution that doesn't need alignment and one that needs it
     * and enable the TRACE debug level.
     * Example: NVIDIA 3840x2160 does not need alignment, 3440x1440 needs alignment.
     * TRACE debug level captures a screenshot of the captured image; when using 3840x2160 resolution, the captured image is correct.
     * When using 3440x1440 resolution, the captured image is scrambled. Every pixel is shifted by 4 pixels.
     * This is the stride that we calculate here.
     *
     * @param width     captured image width (includes rescaling)
     * @param height    captured image height (includes rescaling)
     * @param rgbBuffer captured image IntBuffer
     * @return width that contains stride for some resolutions that needs it like: 3440x1440 on NVIDIA or 1920x1080 on AMD
     */
    public static int getWidthPlusStride(int width, int height, IntBuffer rgbBuffer) {
        int widthPlusStride = width;
        final int exectedCapacityWithoutStride = width * height;
        if ((rgbBuffer.capacity()) != exectedCapacityWithoutStride) {
            double capacity = rgbBuffer.capacity();
            double difference = capacity - exectedCapacityWithoutStride;
            double stride = difference / height;
            widthPlusStride = width + (int) Math.round(stride);
        }
        return widthPlusStride;
    }

    /**
     * Clamp colors to 0-255
     *
     * @param value color to clamp
     * @return clamped color
     */
    private static int clamp(float value) {
        return Math.clamp(Math.round(value), 0, 255);
    }

    /**
     * Load GStreamer libraries
     */
    public static void initGStreamerLibraryPaths() {
        String libPath = getInstallationPath() + Constants.GSTREAMER_PATH;
        if (NativeExecutor.isWindows()) {
            try {
                Kernel32 k32 = Kernel32.INSTANCE;
                String path = System.getenv(EnvConstants.PATH);
                if (path == null || path.trim().isEmpty()) {
                    k32.SetEnvironmentVariable(EnvConstants.PATH, libPath);
                } else {
                    k32.SetEnvironmentVariable(EnvConstants.PATH, libPath + File.pathSeparator + path);
                }
                return;
            } catch (Throwable e) {
                log.error(CommonUtility.getWord(LabelKey.CANT_FIND_GSTREAMER));
            }
        } else if (NativeExecutor.isMac()) {
            String gstPath = System.getProperty(Constants.JNA_GSTREAMER_PATH, Constants.JNA_LIB_PATH_FOLDER);
            if (!gstPath.isEmpty()) {
                String jnaPath = System.getProperty(Constants.JNA_LIB_PATH, "").trim();
                if (jnaPath.isEmpty()) {
                    System.setProperty(Constants.JNA_LIB_PATH, gstPath);
                } else {
                    System.setProperty(Constants.JNA_LIB_PATH, jnaPath + File.pathSeparator + gstPath);
                }
            }
        } else if (NativeExecutor.isLinux() && MainSingleton.getInstance().config != null) {
            Configuration config = MainSingleton.getInstance().config;
            String method = config.getCaptureMethod();
            if (config.isAutomaticCapturePending() || Configuration.CaptureMethod.AUTO.name().equals(method)
                    || Configuration.CaptureMethod.isNvidia(method)) {
                LinuxCudaRuntime.configure();
            }
            if (config.isAutomaticCapturePending()
                    || Configuration.CaptureMethod.PIPEWIREXDG_OPENGL.name().equals(config.getCaptureMethod())
                    || Configuration.CaptureMethod.USB_VIDEO_OPENGL.name().equals(config.getCaptureMethod())) {
                boolean headless = MainSingleton.getInstance().isHeadlessMode();
                boolean wayland = NativeExecutor.isWayland();
                String window = headless ? Constants.SURFACELESS : (wayland ? Constants.WAYLAND : Constants.X11);
                String platform = headless || wayland ? Constants.EGL : Constants.GLX;
                try {
                    // Set these before GStreamer creates its first GL context; preserve user overrides.
                    if (LinuxLibC.INSTANCE.setenv(EnvConstants.GST_GL_WINDOW, window, 0) != 0
                            || LinuxLibC.INSTANCE.setenv(EnvConstants.GST_GL_PLATFORM, platform, 0) != 0) {
                        log.warn("Could not set GStreamer GL environment variables");
                    }
                } catch (LinkageError | RuntimeException e) {
                    log.warn("Could not set GStreamer GL environment variables: {}", e.getMessage());
                }
            }
        }
        String jnaPath = System.getProperty(Constants.JNA_LIB_PATH, "").trim();
        if (jnaPath.isEmpty()) {
            System.setProperty(Constants.JNA_LIB_PATH, libPath);
        } else {
            System.setProperty(Constants.JNA_LIB_PATH, jnaPath + File.pathSeparator + libPath);
        }
    }

    interface LinuxLibC extends Library {
        LinuxLibC INSTANCE = Native.load("c", LinuxLibC.class);
        int setenv(String name, String value, int overwrite);
    }

    /**
     * Unlock black bars algorithm every 100 milliseconds
     */
    public void calculateBorders() {
        ScheduledExecutorService scheduledExecutorService = Executors.newScheduledThreadPool(1);
        Runnable framerateTask = () -> GrabberSingleton.getInstance().CHECK_ASPECT_RATIO = true;
        scheduledExecutorService.scheduleAtFixedRate(framerateTask, 1, 250, TimeUnit.MILLISECONDS);
    }

    /**
     * Get the path where the users installed the software
     *
     * @return String path
     */
    public static String getInstallationPath() {
        String installationPath = FireflyLuciferin.class.getProtectionDomain().getCodeSource().getLocation().toString();
        try {
            installationPath = installationPath.substring(6, installationPath.lastIndexOf(Constants.FAT_JAR_NAME)) + Constants.CLASSES;
        } catch (StringIndexOutOfBoundsException e) {
            installationPath = installationPath.substring(6, installationPath.lastIndexOf(Constants.TARGET))
                    + Constants.MAIN_RES;
        }
        log.info(Constants.GSTREAMER_PATH_IN_USE + "{}", installationPath.replace("%20", " "));
        return installationPath.replace("%20", " ");
    }

}
