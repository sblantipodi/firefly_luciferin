/*
  TestImageSampling.java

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

import org.dpsoftware.LEDCoordinate;
import org.dpsoftware.config.Configuration;
import org.dpsoftware.gui.GuiSingleton;

import java.awt.*;

import static org.dpsoftware.utilities.CommonUtility.scaleDownResolution;

/**
 * Maps JavaFX test tiles to captured pixels. Each frame owns its scratch rectangle
 * so concurrent desktop captures can iterate over their zones independently.
 */
final class TestImageSampling {

    private final Rectangle tile = new Rectangle();
    private final int osScaling;
    private final int border;
    private final int width;
    private final int height;
    private final double scaleX;
    private final double scaleY;

    /**
     * Converts canvas units to pixels using the dimensions of the current frame.
     *
     * @param config monitor resolution and desktop scaling used to draw the test pattern
     * @param width  visible frame width, excluding stride padding
     * @param height visible frame height
     */
    private TestImageSampling(Configuration config, int width, int height) {
        this.width = width;
        this.height = height;
        osScaling = config.getOsScaling();
        border = LEDCoordinate.calculateTaleBorder(config.getScreenResX());
        scaleX = (double) width / scaleDownResolution(config.getScreenResX(), osScaling);
        scaleY = (double) height / scaleDownResolution(config.getScreenResY(), osScaling);
    }

    /**
     * Snapshots the test image geometry only while the desktop shows the tile pattern.
     *
     * @param config capture settings for this monitor
     * @param width  captured frame width in pixels
     * @param height captured frame height in pixels
     * @return the tile mapping, or null to sample the original LED zones
     */
    static TestImageSampling forFrame(Configuration config, int width, int height) {
        GuiSingleton gui = GuiSingleton.getInstance();
        var canvas = gui.testCanvas;
        if (canvas == null || !canvas.isCaptureWindowVisible() || gui.isShowLiveCapture()
                || canvas.isRleOverlayOnlyMode() || Configuration.CaptureMethod.valueOf(config.getCaptureMethod()).isUsb()) {
            return null;
        }
        return new TestImageSampling(config, width, height);
    }

    /**
     * Reproduces the canvas rounding of each origin and size before excluding the black gap.
     * Leaves one frame pixel clear of filtered edges, falling back to the center for tiny tiles.
     *
     * @param led original LED zone in physical screen pixels
     * @return the frame's reusable, nonempty rectangle, valid until the next call on this instance
     */
    Rectangle interior(LEDCoordinate led) {
        int x = scaleDownResolution(led.getX(), osScaling);
        int y = scaleDownResolution(led.getY(), osScaling);
        int w = scaleDownResolution(led.getWidth(), osScaling);
        int h = scaleDownResolution(led.getHeight(), osScaling);
        double left = (x + Math.min(border, w - 1)) * scaleX;
        double top = (y + Math.min(border, h - 1)) * scaleY;
        double right = (x + w) * scaleX;
        double bottom = (y + h) * scaleY;
        int centerX = Math.clamp((int) ((left + right) / 2), 0, width - 1);
        int centerY = Math.clamp((int) ((top + bottom) / 2), 0, height - 1);
        int startX = Math.min(centerX, Math.max(0, (int) Math.ceil(left) + 1));
        int startY = Math.min(centerY, Math.max(0, (int) Math.ceil(top) + 1));
        int endX = Math.max(centerX + 1, Math.min(width, (int) Math.floor(right) - 1));
        int endY = Math.max(centerY + 1, Math.min(height, (int) Math.floor(bottom) - 1));
        tile.setBounds(startX, startY, endX - startX, endY - startY);
        return tile;
    }
}
