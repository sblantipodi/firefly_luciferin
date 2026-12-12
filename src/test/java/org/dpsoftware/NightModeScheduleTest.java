/*
  NightModeScheduleTest.java

  Firefly Luciferin, very fast Java Screen Capture software designed
  for Glow Worm Luciferin firmware, the combination of this
  software gives you the perfect Bias Lighting and Ambient Light system for PC.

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
package org.dpsoftware;

import org.dpsoftware.config.Configuration;
import org.dpsoftware.utilities.CommonUtility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.awt.*;
import java.time.LocalTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mockStatic;

class NightModeScheduleTest {

    /**
     * Verifies the schedule boundaries for same-day, overnight, and all-day cases.
     *
     * @param from     configured start time
     * @param to       configured end time
     * @param now      local time to check
     * @param expected whether night mode should be active at that time
     */
    @ParameterizedTest
    @CsvSource({
            "11:00, 16:00, 10:49:51.524, false",
            "11:00, 16:00, 11:00, true",
            "11:00, 16:00, 15:59:59, true",
            "11:00, 16:00, 16:00, false",
            "11:00, 16:00, 17:00, false",
            "22:00, 08:00, 21:59:59, false",
            "22:00, 08:00, 22:00, true",
            "22:00, 08:00, 00:00, true",
            "22:00, 08:00, 07:59:59, true",
            "22:00, 08:00, 08:00, false",
            "11:00, 11:00, 10:00, true",
            "11:00, 11:00, 11:00, true",
            "11:00, 11:00, 12:00, true"
    })
    void checksNightModeSchedule(LocalTime from, LocalTime to, LocalTime now, boolean expected) {
        assertEquals(expected, FireflyLuciferin.isWithinNightModeSchedule(now, from, to));
    }

    /**
     * Verifies that 20% night reduction already meets an 80% peak limit and a 70% limit clips only peaks.
     */
    @Test
    void peakLimitAppliesToBrightnessAfterNightReduction() {
        MainSingleton main = new MainSingleton();
        main.config = new Configuration();
        main.config.setBrightness(255);
        main.config.setNightModeBrightness("20%");
        main.nightMode = true;
        Color[] frame = {Color.WHITE, new Color(255, 128, 64), new Color(180, 90, 45)};
        try (var singleton = mockStatic(MainSingleton.class)) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            int brightness = CommonUtility.getNightBrightness();
            assertEquals(204, brightness);
            assertSame(frame, FireflyLuciferin.capFrameBrightness(frame, brightness, 0.8f));

            Color[] capped = FireflyLuciferin.capFrameBrightness(frame, brightness, 0.7f);
            assertEquals(new Color(223, 223, 223), capped[0]);
            assertEquals(178, capped[0].getRed() * brightness / 255);
            assertEquals(new Color(223, 111, 55), capped[1]);
            assertSame(frame[2], capped[2]);
            assertEquals(Color.WHITE, frame[0]);
        }
    }
}
