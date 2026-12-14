package org.dpsoftware.network.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.dpsoftware.config.Configuration;
import org.dpsoftware.config.Enums;
import org.dpsoftware.gui.LabelKey;
import org.dpsoftware.gui.controllers.options.ColorCorrectionOptions;
import org.dpsoftware.gui.controllers.options.ColorCorrectionOptions.Range;
import org.dpsoftware.managers.dto.HSLColor;
import org.dpsoftware.utilities.CommonUtility;

import java.awt.*;
import java.util.*;
import java.util.List;

/**
 * Bridges the web form's slider units and the shared profile settings.
 */
final class ColorCorrectionPayload {

    private static final List<String> GAINS = List.of("red", "green", "blue");
    private static final String HIGHLIGHTS_ONLY = "highlightsOnly";
    private static final List<Axis> AXES = List.of(Axis.values());
    private static final Map<String, Range> RANGES = sliderRanges();

    /**
     * Keeps the web calibration payload helpers static.
     */
    private ColorCorrectionPayload() {
    }

    /**
     * Collects the supported HSL and white-balance sliders for request validation.
     *
     * @return slider ids and bounds accepted by both persistence and live preview
     */
    private static Map<String, Range> sliderRanges() {
        Map<String, Range> ranges = new LinkedHashMap<>();
        for (Enums.ColorEnum channel : ColorCorrectionOptions.HUES) {
            for (Axis axis : AXES) {
                ranges.put(axis.field(channel), axis.range);
            }
        }
        GAINS.forEach(gain -> ranges.put(gain, ColorCorrectionOptions.GAIN));
        return Map.copyOf(ranges);
    }

    /**
     * Builds the metadata used to render the web color correction panel.
     *
     * @return slider bounds, localized control labels and help, and color preview settings
     */
    static ObjectNode controls() {
        ObjectNode result = CommonUtility.JSON_MAPPER.createObjectNode();
        var rows = result.putArray("rows");
        for (Enums.ColorEnum channel : ColorCorrectionOptions.HUES) {
            var row = rows.addObject();
            row.put("label", CommonUtility.getWord("fxml.colorcorrection." + channel.name().toLowerCase(Locale.ROOT)))
                    .put("hue", channel.getVal());
            var sliders = row.putArray("sliders");
            for (Axis axis : AXES) {
                sliders.addObject().put("id", axis.field(channel)).put("label", axis.label())
                        .put("axis", axis.name()).put("suffix", axis.suffix)
                        .set("range", CommonUtility.JSON_MAPPER.valueToTree(axis.range));
            }
        }
        var gains = result.putArray("gains");
        for (String gain : GAINS) {
            var channel = Enums.ColorEnum.valueOf(gain.toUpperCase(Locale.ROOT));
            gains.addObject().put("id", gain).put("label", CommonUtility.getWord("fxml.colorcorrection." + gain))
                    .put("hue", channel.getVal())
                    .set("range", CommonUtility.JSON_MAPPER.valueToTree(ColorCorrectionOptions.GAIN));
        }
        result.put("whiteBalanceEditable", !CommonUtility.isSingleDeviceOtherInstance());
        result.set("temperatureRange", CommonUtility.JSON_MAPPER.valueToTree(ColorCorrectionOptions.TEMPERATURE));
        result.set("sampleHueRange", CommonUtility.JSON_MAPPER.valueToTree(ColorCorrectionOptions.SAMPLE_HUE));
        ObjectNode axes = result.putObject("axes");
        for (Axis axis : AXES) {
            axes.put(axis.name(), axis.label());
        }
        result.put("whiteBalanceLabel", CommonUtility.getWord("fxml.colorcorrection.white.balance"));
        result.put("highlightsOnlyLabel", CommonUtility.getWord("fxml.colorcorrection.white.balance.highlights"));
        result.put("highlightsOnlyHelp", CommonUtility.getWord(LabelKey.TOOLTIP_WHITE_BALANCE_HIGHLIGHTS));
        result.put("sampleLabel", CommonUtility.getWord("web.colorCorrection.preview"));
        result.put("resetLabel", CommonUtility.getWord("fxml.colorcorrection.reset"));
        result.put("beforeLabel", CommonUtility.getWord(LabelKey.TC_BEFORE_TEXT));
        result.put("afterLabel", CommonUtility.getWord(LabelKey.TC_AFTER_TEXT));
        result.put("afterRgbwLabel", CommonUtility.getWord(LabelKey.TC_AFTER_TEXT_RGBW));
        return result;
    }

    /**
     * Reads the calibration stored in the profile for pre-filling the web controls.
     *
     * @param config profile supplying the stored calibration
     * @return calibration parameters in the displayed slider units and the highlight checkbox state
     */
    static ObjectNode values(Configuration config) {
        ObjectNode result = CommonUtility.JSON_MAPPER.createObjectNode();
        Map<Enums.ColorEnum, HSLColor> channels = config.getHueMap();
        for (Enums.ColorEnum color : ColorCorrectionOptions.HUES) {
            HSLColor value = channels == null ? null : channels.get(color);
            for (Axis axis : AXES) {
                float sliderValue = value == null ? 0 : switch (axis) {
                    case HUE -> value.getHue();
                    case SATURATION -> value.getSaturation();
                    case LIGHTNESS -> ColorCorrectionOptions.sliderLightness(value);
                };
                result.put(axis.field(color), sliderValue);
            }
        }
        var gains = config.getWhiteBalance();
        return result.put("red", gains.red()).put("green", gains.green()).put("blue", gains.blue())
                .put(HIGHLIGHTS_ONLY, gains.highlightsOnly());
    }

    /**
     * Applies a validated partial calibration edit to a profile or the running configuration.
     *
     * @param config settings to edit
     * @param edits  slider values in display units and an optional boolean highlight setting, or {@code null} for no edits
     * @throws IllegalArgumentException for unsupported controls, invalid values, or white-balance edits owned by another instance
     */
    static void apply(Configuration config, JsonNode edits) {
        if (edits == null) {
            return;
        }
        if (!edits.isObject()) {
            throw new IllegalArgumentException("colorCorrection must be an object");
        }
        boolean editWhiteBalance = edits.has(HIGHLIGHTS_ONLY) || GAINS.stream().anyMatch(edits::has);
        if (editWhiteBalance && CommonUtility.isSingleDeviceOtherInstance()) {
            throw new IllegalArgumentException("White balance is controlled by the instance sending LED frames");
        }
        for (var entry : edits.properties()) {
            String id = entry.getKey();
            JsonNode value = entry.getValue();
            if (HIGHLIGHTS_ONLY.equals(id) && value.isBoolean()) {
                continue;
            }
            Range range = RANGES.get(id);
            if (range == null || !value.isNumber() || !range.contains(value.asDouble())
                    || (GAINS.contains(id) && !value.isIntegralNumber())) {
                throw new IllegalArgumentException("Invalid color correction value for " + id);
            }
        }
        synchronized (config) {
            ObjectNode merged = values(config).setAll((ObjectNode) edits);
            Map<Enums.ColorEnum, HSLColor> updated = new EnumMap<>(Enums.ColorEnum.class);
            for (Enums.ColorEnum channel : ColorCorrectionOptions.HUES) {
                if (AXES.stream().anyMatch(axis -> edits.has(axis.field(channel)))) {
                    updated.put(channel, ColorCorrectionOptions.storedHsl(merged.path(Axis.HUE.field(channel)).asDouble(),
                            merged.path(Axis.SATURATION.field(channel)).asDouble(),
                            merged.path(Axis.LIGHTNESS.field(channel)).asDouble()));
                }
            }
            if (!updated.isEmpty()) {
                ColorCorrectionOptions.applyHsl(config, updated);
            }
            if (editWhiteBalance) {
                ColorCorrectionOptions.applyWhiteBalance(config, merged.path("red").asInt(),
                        merged.path("green").asInt(), merged.path("blue").asInt(), merged.path(HIGHLIGHTS_ONLY).asBoolean());
            }
        }
    }

    /**
     * Converts the web preview's hue angle into the RGB sample before calibration.
     *
     * @param hue absolute hue angle in degrees sent by the browser
     * @return fully saturated reference RGB sample used by the calibration preview
     * @throws IllegalArgumentException if the hue is missing, non-numeric, or outside 0 to 360 degrees
     */
    static Color referenceColor(JsonNode hue) {
        if (hue == null || !hue.isNumber() || !ColorCorrectionOptions.SAMPLE_HUE.contains(hue.asDouble())) {
            throw new IllegalArgumentException("Calibration sample hue must be between 0 and 360 degrees");
        }
        return ColorCorrectionOptions.sampleColor(false, false, hue.floatValue(), 1.0F);
    }

    private enum Axis {
        HUE(ColorCorrectionOptions.HUE, "°"),
        SATURATION(ColorCorrectionOptions.SATURATION, ""),
        LIGHTNESS(ColorCorrectionOptions.LIGHTNESS, "");

        final Range range;
        final String suffix;

        /**
         * Defines how an HSL slider is configured and displayed in the web form.
         *
         * @param range  accepted slider range
         * @param suffix display unit appended to the slider readout
         */
        Axis(Range range, String suffix) {
            this.range = range;
            this.suffix = suffix;
        }

        /**
         * Identifies a correction field by its color and axis.
         *
         * @param channel HSL row that owns the slider
         * @return the slider identifier used by the web payload
         */
        String field(Enums.ColorEnum channel) {
            return channel.name() + "." + name().toLowerCase(Locale.ROOT);
        }

        /**
         * Looks up the heading used for this HSL axis in the active locale.
         *
         * @return localized title for this axis
         */
        String label() {
            return CommonUtility.getWord("fxml.colorcorrection." + name().toLowerCase(Locale.ROOT) + ".label");
        }
    }
}
