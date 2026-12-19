/*
  WhiteBalance.java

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

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.awt.*;

/**
 * White-balance gains and the intensity range they apply to, stored together for each profile.
 *
 * @param red            percentage of red to retain at full intensity
 * @param green          percentage of green to retain at full intensity
 * @param blue           percentage of blue to retain at full intensity
 * @param highlightsOnly whether to apply the gains gradually above 80 percent input intensity per channel
 */
public record WhiteBalance(int red, int green, int blue, boolean highlightsOnly) {

    private static final double HIGHLIGHT_START = 0.8;

    /**
     * Gains that retain the full value of each RGB component.
     */
    public static final WhiteBalance NEUTRAL = new WhiteBalance(100, 100, 100);

    /**
     * Creates a white balance with each requested gain clamped to the range 0 to 100.
     *
     * @param red            requested red-channel gain in percent
     * @param green          requested green-channel gain in percent
     * @param blue           requested blue-channel gain in percent
     * @param highlightsOnly whether to limit the correction to highlights
     */
    public WhiteBalance {
        red = Math.clamp(red, 0, 100);
        green = Math.clamp(green, 0, 100);
        blue = Math.clamp(blue, 0, 100);
    }

    /**
     * Creates a white balance that scales the entire intensity range.
     *
     * @param red   requested red-channel gain in percent
     * @param green requested green-channel gain in percent
     * @param blue  requested blue-channel gain in percent
     */
    public WhiteBalance(int red, int green, int blue) {
        this(red, green, blue, false);
    }

    /**
     * Loads a profile, retaining global correction for profiles that omit the highlight option.
     *
     * @param red            saved red-channel gain in percent, or {@code null} to use 100
     * @param green          saved green-channel gain in percent, or {@code null} to use 100
     * @param blue           saved blue-channel gain in percent, or {@code null} to use 100
     * @param highlightsOnly saved highlight option, defaulting to false
     */
    @JsonCreator
    public WhiteBalance(@JsonProperty("red") Integer red, @JsonProperty("green") Integer green,
                        @JsonProperty("blue") Integer blue, @JsonProperty("highlightsOnly") boolean highlightsOnly) {
        this(red == null ? 100 : red, green == null ? 100 : green, blue == null ? 100 : blue, highlightsOnly);
    }

    /**
     * Interpolates from the unmodified threshold to the configured endpoint at full intensity.
     *
     * @param value     post-gamma channel value on the 0 to 255 scale
     * @param gain      percent to retain at full intensity
     * @param threshold post-gamma value of the 80 percent reference
     * @return the original channel through the rounded reference or its interpolated value above it
     */
    private static int highlight(int value, int gain, double threshold) {
        if (gain == 100 || value <= Math.round(threshold)) {
            return value;
        }
        if (value == 255) {
            return Math.round(value * gain / 100f);
        }
        double slope = (255.0 * gain / 100.0 - threshold) / (255.0 - threshold);
        return (int) Math.round(threshold + (value - threshold) * slope);
    }

    /**
     * Applies white balance to a sample in screen intensity units.
     *
     * @param color source color to correct
     * @return color with the corrected RGB components and the source alpha value
     */
    public Color apply(Color color) {
        return apply(color, 1.0);
    }

    /**
     * Applies white balance to a frame in screen intensity units.
     *
     * @param frame source LED colors in their current frame order
     * @return the input frame at neutral gains or a corrected copy otherwise
     */
    public Color[] apply(Color[] frame) {
        return apply(frame, 1.0);
    }

    /**
     * Applies the same white-balance curve as the LED output to a preview sample.
     *
     * @param color source color after gamma correction
     * @param gamma exponent used to correct the source color
     * @return the corrected RGB color with the original alpha
     */
    public Color apply(Color color, double gamma) {
        return correct(color, threshold(gamma));
    }

    /**
     * Converts the highlight threshold once per frame and applies the configured gains to each LED.
     *
     * @param frame source LED colors after gamma correction
     * @param gamma exponent used for the source frame
     * @return the original frame at neutral gains or a corrected copy otherwise
     */
    public Color[] apply(Color[] frame, double gamma) {
        if (red == 100 && green == 100 && blue == 100) {
            return frame;
        }
        double threshold = threshold(gamma);
        // Wayland can re-send the same frame, so keep its original colors available.
        Color[] corrected = new Color[frame.length];
        for (int i = 0; i < frame.length; i++) {
            corrected[i] = correct(frame[i], threshold);
        }
        return corrected;
    }

    /**
     * Maps the 80 percent screen reference to the same output scale as the LED colors.
     *
     * @param gamma effective gamma exponent
     * @return the post-gamma highlight threshold, or zero for global correction
     */
    private double threshold(double gamma) {
        return highlightsOnly ? 255.0 * Math.pow(HIGHLIGHT_START, gamma) : 0.0;
    }

    /**
     * Applies the selected white-balance mode independently to the three color channels.
     *
     * @param color     source LED color
     * @param threshold post-gamma value where correction starts
     * @return the corrected color with its original alpha
     */
    private Color correct(Color color, double threshold) {
        if (!highlightsOnly) {
            return new Color(Math.round(color.getRed() * red / 100f),
                    Math.round(color.getGreen() * green / 100f),
                    Math.round(color.getBlue() * blue / 100f), color.getAlpha());
        }
        return new Color(highlight(color.getRed(), red, threshold), highlight(color.getGreen(), green, threshold),
                highlight(color.getBlue(), blue, threshold), color.getAlpha());
    }
}
