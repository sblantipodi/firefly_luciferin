/*
  ColorCorrectionOptionsTest.java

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
package org.dpsoftware.gui.controllers.options;

import org.junit.jupiter.api.Test;

import java.awt.*;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class ColorCorrectionOptionsTest {

    @Test
    void keepsTheFullHueWheelAndItsSaturationPresets() {
        assertEquals(0, ColorCorrectionOptions.SAMPLE_SLIDER.min());
        assertEquals(360, ColorCorrectionOptions.SAMPLE_HUE.max());
        assertFalse(ColorCorrectionOptions.SAMPLE_HUE.contains(361));
        for (int angle : new int[]{0, 360}) {
            assertEquals(angle + "°", ColorCorrectionOptions.sampleLabel(angle));
            assertEquals(Color.RED, ColorCorrectionOptions.sampleChannel(angle));
            assertEquals(Color.RED, ColorCorrectionOptions.sliderSampleColor(angle, 1));
        }
        assertEquals(Color.BLUE, ColorCorrectionOptions.sampleChannel(240));
        assertEquals(new Color(64, 64, 191), ColorCorrectionOptions.sliderSampleColor(240, 0.5F));
    }

    /**
     * Checks every grayscale label and RGB value, including the white channel at 100%.
     */
    @Test
    void mapsEveryGrayLevelToAnUnsaturatedSampleAndSelectsWhiteAt100Percent() {
        assertEquals(361, ColorCorrectionOptions.SAMPLE_GRAY_START);
        assertEquals(461, ColorCorrectionOptions.SAMPLE_SLIDER.max());
        for (int percent = 0; percent <= 100; percent++) {
            int position = ColorCorrectionOptions.SAMPLE_GRAY_START + percent;
            int level = Math.round(percent * 255 / 100.0F);
            Color expected = new Color(level, level, level);
            assertEquals(percent + "%", ColorCorrectionOptions.sampleLabel(position));
            assertEquals(percent == 100 ? Color.WHITE : Color.GRAY, ColorCorrectionOptions.sampleChannel(position));
            assertEquals(expected, ColorCorrectionOptions.sliderSampleColor(position, 1));
            assertEquals(expected, ColorCorrectionOptions.sliderSampleColor(position, 0.25F));
        }
    }
}
