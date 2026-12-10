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
 * Global white-balance gains for the outgoing LED colors.
 *
 * @param red   percentage of the red component to retain, from 0 to 100
 * @param green percentage of the green component to retain, from 0 to 100
 * @param blue  percentage of the blue component to retain, from 0 to 100
 */
public record WhiteBalance(int red, int green, int blue) {

    /**
     * Gains that retain the full value of each RGB component.
     */
    public static final WhiteBalance NEUTRAL = new WhiteBalance(100, 100, 100);

    /**
     * Creates a white balance with each requested gain clamped to the range 0 to 100.
     *
     * @param red   requested red-channel gain in percent
     * @param green requested green-channel gain in percent
     * @param blue  requested blue-channel gain in percent
     */
    public WhiteBalance {
        red = Math.clamp(red, 0, 100);
        green = Math.clamp(green, 0, 100);
        blue = Math.clamp(blue, 0, 100);
    }

    /**
     * Creates white-balance gains from a saved profile, defaulting omitted channels to 100 percent.
     *
     * @param red   saved red-channel gain in percent, or {@code null} to use 100
     * @param green saved green-channel gain in percent, or {@code null} to use 100
     * @param blue  saved blue-channel gain in percent, or {@code null} to use 100
     */
    @JsonCreator
    public WhiteBalance(@JsonProperty("red") Integer red, @JsonProperty("green") Integer green,
                        @JsonProperty("blue") Integer blue) {
        this(red == null ? 100 : red, green == null ? 100 : green, blue == null ? 100 : blue);
    }

    /**
     * Scales the RGB components of a single color.
     *
     * @param color source color to correct
     * @return color with the corrected RGB components and the source alpha value
     */
    public Color apply(Color color) {
        return new Color(Math.round(color.getRed() * red / 100f),
                Math.round(color.getGreen() * green / 100f),
                Math.round(color.getBlue() * blue / 100f), color.getAlpha());
    }

    /**
     * Applies the same RGB gains to each LED color in a frame.
     *
     * @param frame source LED colors in their current frame order
     * @return the input frame at neutral gains or a corrected copy otherwise
     */
    public Color[] apply(Color[] frame) {
        if (equals(NEUTRAL)) {
            return frame;
        }
        // Wayland can re-send the same frame, so keep its original colors available.
        Color[] corrected = new Color[frame.length];
        for (int i = 0; i < frame.length; i++) {
            corrected[i] = apply(frame[i]);
        }
        return corrected;
    }
}
