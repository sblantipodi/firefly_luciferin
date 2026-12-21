package org.dpsoftware.gui.controllers.options;

import org.dpsoftware.config.Configuration;
import org.dpsoftware.config.Constants;
import org.dpsoftware.config.Enums;
import org.dpsoftware.config.WhiteBalance;
import org.dpsoftware.managers.dto.HSLColor;
import org.dpsoftware.utilities.ColorUtilities;

import java.awt.*;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Slider values and test colors shared by the desktop and web calibration controls.
 */
public final class ColorCorrectionOptions {

    public static final List<Enums.ColorEnum> HUES = List.of(Enums.ColorEnum.RED, Enums.ColorEnum.YELLOW,
            Enums.ColorEnum.GREEN, Enums.ColorEnum.CYAN, Enums.ColorEnum.BLUE, Enums.ColorEnum.MAGENTA);
    public static final Range SAMPLE_HUE = new Range(0, Constants.DEGREE_360, 1, 0);
    // The desktop slider keeps both red endpoints and appends 0–100% lightness above 360°.
    public static final int SAMPLE_GRAY_START = (int) SAMPLE_HUE.max() + 1;
    public static final Range SAMPLE_SLIDER = new Range(SAMPLE_HUE.min(), SAMPLE_GRAY_START + 100,
            SAMPLE_HUE.step(), SAMPLE_HUE.neutral());
    public static final Range HUE = new Range(-30, 30, 2, 0);
    public static final Range SATURATION = new Range(-1, 1, 0.1, 0);
    public static final Range LIGHTNESS = new Range(-2, 2, 0.2, 0);
    public static final Range GAIN = new Range(0, 100, 1, 100);
    public static final Range TEMPERATURE = new Range(2000, 11000, 50, Constants.DEFAULT_WHITE_TEMP * 100);
    public static final List<String> SAMPLE_SATURATIONS = List.of("100%", "75%", "50%", "25%", "5%", Constants.RGB);

    /**
     * Keeps the shared calibration helpers static.
     */
    private ColorCorrectionOptions() {
    }

    /**
     * Initializes the HSL correction for a new or reset profile.
     *
     * @return mutable map containing zero adjustments for every channel
     */
    public static Map<Enums.ColorEnum, HSLColor> neutralHueMap() {
        Map<Enums.ColorEnum, HSLColor> result = new EnumMap<>(Enums.ColorEnum.class);
        for (Enums.ColorEnum channel : Enums.ColorEnum.values()) {
            result.put(channel, storedHsl(0, 0, 0));
        }
        return result;
    }

    /**
     * Converts slider values into the profile's HSL units.
     *
     * @param hue        hue shift in degrees
     * @param saturation saturation offset as a fraction
     * @param lightness  lightness in slider units
     * @return correction in the units used by the color pipeline
     */
    public static HSLColor storedHsl(double hue, double saturation, double lightness) {
        return new HSLColor((float) hue, (float) saturation, (float) lightness / Constants.LIGHTNESS_PRECISION);
    }

    /**
     * Converts a stored lightness adjustment for display by a slider.
     *
     * @param channel stored HSL correction whose lightness is converted
     * @return lightness in slider units
     */
    public static float sliderLightness(HSLColor channel) {
        return channel.getLightness() * Constants.LIGHTNESS_PRECISION;
    }

    /**
     * Replaces the selected HSL channels while keeping the other channel settings.
     *
     * @param config   profile or running configuration to update
     * @param channels replacement values in profile units
     */
    public static void applyHsl(Configuration config, Map<Enums.ColorEnum, HSLColor> channels) {
        synchronized (config) {
            Map<Enums.ColorEnum, HSLColor> next = neutralHueMap();
            if (config.getHueMap() != null) {
                next.putAll(config.getHueMap());
            }
            next.putAll(channels);
            config.setHueMap(next);
        }
    }

    /**
     * Applies the white-balance gains and mode together for the next LED frame.
     *
     * @param config         profile or running configuration to update
     * @param red            percent of red to retain at full intensity
     * @param green          percent of green to retain at full intensity
     * @param blue           percent of blue to retain at full intensity
     * @param highlightsOnly whether to limit the correction to highlights
     */
    public static void applyWhiteBalance(Configuration config, double red, double green, double blue, boolean highlightsOnly) {
        config.setWhiteBalance(new WhiteBalance((int) Math.round(red), (int) Math.round(green), (int) Math.round(blue), highlightsOnly));
    }

    /**
     * Resolves the selected JavaFX test-image preset.
     *
     * @param index zero-based index of the selected test saturation preset
     * @return saturation fraction used by the test image
     */
    public static float sampleSaturation(int index) {
        return switch (index) {
            case 1 -> 0.75F;
            case 2 -> 0.50F;
            case 3 -> 0.25F;
            case 4 -> 0.15F;
            case 5 -> 0.99F;
            default -> 1.0F;
        };
    }

    /**
     * Formats a desktop sample as a hue angle or a grayscale lightness percentage.
     *
     * @param position integer position on the test slider
     * @return value with its degree or percent suffix
     */
    public static String sampleLabel(int position) {
        return position < SAMPLE_GRAY_START ? position + "°" : (position - SAMPLE_GRAY_START) + "%";
    }

    /**
     * Identifies the calibration row for a desktop sample. Black belongs to the gray row,
     * since the black channel marker is reserved for the LED layout.
     *
     * @param position integer position on the test slider
     * @return reference color of the selected calibration row
     */
    public static Color sampleChannel(int position) {
        if (position >= SAMPLE_GRAY_START) {
            return position == SAMPLE_SLIDER.max() ? Color.WHITE : Color.GRAY;
        }
        Enums.ColorEnum channel = HUES.stream()
                .filter(color -> position >= color.getMin() && position < color.getMax())
                .findFirst().orElse(Enums.ColorEnum.RED);
        return sampleColor(false, false, channel.getVal(), 1.0F);
    }

    /**
     * Converts the slider position to the RGB sample displayed before calibration.
     *
     * @param position   integer position on the test slider
     * @param saturation saturation preset applied only to chromatic samples
     * @return reference color for the test tiles and RGB readouts
     */
    public static Color sliderSampleColor(int position, float saturation) {
        if (position >= SAMPLE_GRAY_START) {
            return sampleColor(false, true, 0, (position - SAMPLE_GRAY_START) / 100.0F);
        }
        return sampleColor(false, false, position, saturation);
    }

    /**
     * Creates the reference color before applying the output calibration.
     *
     * @param white      whether to use the white reference
     * @param gray       whether to use the gray reference
     * @param hue        absolute hue angle in degrees for the chromatic sample
     * @param saturation selected saturation fraction, also used as lightness for the gray sample
     * @return RGB reference color
     */
    public static Color sampleColor(boolean white, boolean gray, float hue, float saturation) {
        if (white) {
            return Color.WHITE;
        }
        if (gray) {
            return ColorUtilities.HSLtoRGB(0, 0, saturation);
        }
        return ColorUtilities.HSLtoRGB(hue / Constants.DEGREE_360, saturation, 0.5F);
    }

    /**
     * Numeric bounds of a calibration slider.
     *
     * @param min     minimum value
     * @param max     maximum value
     * @param step    slider tick increment
     * @param neutral value that leaves the corresponding adjustment neutral
     */
    public record Range(double min, double max, double step, double neutral) {
        /**
         * Checks the inclusive slider bounds.
         *
         * @param value value in slider units
         * @return whether the value is finite and inside the slider bounds
         */
        public boolean contains(double value) {
            return value >= min && value <= max;
        }
    }
}
