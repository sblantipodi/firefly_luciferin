/*
  ColorFloat.java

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

import java.awt.*;

/**
 * High-precision floating point RGB color representation [0.0f .. 255.0f].
 * Prevents intermediate quantization errors and loss of decimal precision during color transformations.
 */
public record ColorFloat(float r, float g, float b) {

    public static final ColorFloat BLACK = new ColorFloat(0.0f, 0.0f, 0.0f);

    /**
     * Converts floating-point RGB to the nearest 8-bit color.
     *
     * @return the rounded channels clamped to [0, 255]
     */
    public Color toColor() {
        return toColor(0f);
    }

    /**
     * Convert to 8-bit with a fixed rounding offset per LED, so that neighboring LEDs average to the original color.
     * All channels share the offset, otherwise dark grays would light up single channels.
     *
     * @param led zero-based LED index on the destination strip
     * @return the clamped 8-bit RGB color for this position
     */
    public Color toDitheredColor(int led) {
        return toColor(led >= 0 && led < Dithering.OFFSETS.length ? Dithering.OFFSETS[led] : Dithering.roundingOffset(led));
    }

    /**
     * Rounds all channels with a shared threshold, keeping neutral grays neutral.
     *
     * @param offset adjustment applied before rounding
     * @return the clamped 8-bit RGB color
     */
    private Color toColor(float offset) {
        return new Color(
                Math.clamp(Math.round(r + offset), 0, 255),
                Math.clamp(Math.round(g + offset), 0, 255),
                Math.clamp(Math.round(b + offset), 0, 255)
        );
    }

    /**
     * Initialized on first use and shared by every strip, regardless of its length.
     */
    private static final class Dithering {
        private static final float[] OFFSETS = new float[1 << 16];

        static {
            // Both streaming protocols encode the LED count in 16 bits.
            for (int i = 0; i < OFFSETS.length; i++) {
                OFFSETS[i] = roundingOffset(i);
            }
        }

        /**
         * Distributes rounding thresholds along the strip using the golden ratio.
         *
         * @param led zero-based position in the sequence
         * @return the common offset for all three channels
         */
        private static float roundingOffset(int led) {
            return (float) ((led + 1) * 0.618033988749895 % 1.0) - 0.5f;
        }
    }

    /**
     * Clamp all three channels to [0, 255].
     */
    public ColorFloat clamp() {
        return new ColorFloat(
                Math.clamp(this.r, 0f, 255f),
                Math.clamp(this.g, 0f, 255f),
                Math.clamp(this.b, 0f, 255f)
        );
    }
}
