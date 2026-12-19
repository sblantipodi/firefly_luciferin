/*
  GlowStreamOverlayTest.java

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
package org.dpsoftware.gui;

import javafx.application.Platform;
import javafx.scene.Group;
import javafx.scene.Scene;
import javafx.scene.SnapshotParameters;
import javafx.scene.canvas.Canvas;
import javafx.scene.image.WritableImage;
import javafx.scene.input.InputEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.paint.Color;
import javafx.scene.transform.Transform;
import javafx.stage.Stage;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.config.Configuration;
import org.dpsoftware.grabber.GrabberSingleton;
import org.dpsoftware.gui.controllers.ColorCorrectionDialogController;
import org.dpsoftware.gui.elements.DisplayInfo;
import org.dpsoftware.managers.DisplayManager;
import org.dpsoftware.managers.StorageManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.util.*;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Exercises a transparent JavaFX window without opening a desktop window.
 */
class GlowStreamOverlayTest {

    /**
     * Opens the panel alone and reopens the editor alongside it. Checks the same
     * panel, timeline, position and frame survive across previews and that each
     * window closes independently. All settings and monitors are local to the test.
     */
    private static void checkOverlayTransitions() {
        MainSingleton main = new MainSingleton();
        main.config = new Configuration();
        main.bundle = ResourceBundle.getBundle("messagebundle", Locale.ENGLISH);
        main.FPS_PRODUCER = 60;
        main.FPS_GW_CONSUMER = 60;
        main.config.setMonitorNumber(0);
        main.config.setFullFirmware(true);
        main.config.setWirelessStream(true);
        main.config.setScreenResX(3840);
        main.config.setScreenResY(2160);
        main.config.setOsScaling(125);
        GuiSingleton gui = new GuiSingleton();
        GrabberSingleton grabber = new GrabberSingleton();
        DisplayInfo monitor = new DisplayInfo();
        monitor.setWidth(3072);
        monitor.setHeight(1728);
        monitor.setMaxY(1680);
        try (var app = mockStatic(MainSingleton.class);
             var ui = mockStatic(GuiSingleton.class);
             var capture = mockStatic(GrabberSingleton.class);
             var storage = mockConstruction(StorageManager.class, (sm, context) ->
                     when(sm.readProfileInUseConfig()).thenReturn(main.config));
             var displays = mockConstruction(DisplayManager.class, (dm, context) -> {
                 when(dm.getDisplayInfo(0)).thenReturn(monitor);
                 when(dm.getDisplayList()).thenReturn(List.of(monitor));
             })) {
            app.when(MainSingleton::getInstance).thenReturn(main);
            ui.when(GuiSingleton::getInstance).thenReturn(gui);
            capture.when(GrabberSingleton::getInstance).thenReturn(grabber);
            TestCanvas image = spy(new TestCanvas());
            // Use a high-contrast pattern so even a single leaked edge pixel is detectable.
            doAnswer(call -> {
                image.getGc().setFill(Color.MAGENTA);
                image.getGc().fillRect(0, 0, image.getCanvas().getWidth(), image.getCanvas().getHeight());
                image.getInteractionHandler().enableDragging(main.config, new LinkedHashMap<>(), 0);
                return null;
            }).when(image).drawTestShapes(any(), anyInt());
            Group source = new Group();
            Stage settings = new Stage();
            settings.setScene(new Scene(source));
            InputEvent event = mock(InputEvent.class);
            when(event.getSource()).thenReturn(source);
            image.buildAndShowTestImage(event);
            gui.testCanvas = image;
            gui.colorDialog = new Stage();
            ColorCorrectionDialogController controller = new ColorCorrectionDialogController();
            controller.injectTestCanvas(image);
            var overlay = image.getRleVisualMapHandler();
            try {
                Canvas pattern = image.getCanvas();
                // A missing monitor must leave the editor available.
                gui.colorDialog.show();
                main.config.setMonitorNumber(1);
                controller.showOverlay();
                assertFalse(overlay.isShowing());
                assertTrue(image.getStage().isShowing() && gui.colorDialog.isShowing());
                main.config.setMonitorNumber(0);
                for (int count : new int[]{118, 478, 500, 600}) {
                    assertTrue(image.getStage().isShowing());
                    assertEquals(3072, pattern.getWidth());
                    assertEquals(1728, pattern.getHeight());
                    gui.colorDialog.show();
                    gui.udpOverlayColors = new java.awt.Color[count];
                    Arrays.fill(gui.udpOverlayColors, java.awt.Color.BLUE);
                    controller.showOverlay();
                    assertTrue(gui.rleVisualMapVisible && image.isRleOverlayOnlyMode());
                    assertFalse(gui.colorDialog.isShowing());
                    assertFalse(image.getStage().isShowing());
                    assertTrue(overlay.isShowing());
                    Canvas panel = overlay.getOverlayCanvas();
                    assertNotSame(pattern, panel);
                    assertEquals(Math.ceil(panel.getHeight()), panel.getHeight());
                    assertEquals(overlay.getRleOverlayPanelBounds().getHeight(), panel.getHeight());
                    assertCleanBottomEdge(panel);
                    assertSeparatedStrip(panel, count);
                    var animation = overlay.getRleOverlayAnimation();
                    var colors = gui.udpOverlayColors;
                    MouseEvent press = mock(MouseEvent.class);
                    when(press.getScreenY()).thenReturn(100.0);
                    panel.getOnMousePressed().handle(press);
                    MouseEvent drag = mock(MouseEvent.class);
                    when(drag.getScreenY()).thenReturn(75.0);
                    panel.getOnMouseDragged().handle(drag);
                    double panelY = overlay.getOverlayStage().getY();
                    int monitorQueries = displays.constructed().size();
                    overlay.redrawOverlay();
                    assertEquals(monitorQueries, displays.constructed().size());

                    assertSame(image, DialogManager.showTestCanvas(event));
                    assertSame(pattern, image.getCanvas());
                    assertTrue(image.getStage().isShowing());
                    assertTrue(overlay.isShowing() && gui.rleVisualMapVisible);
                    assertFalse(image.isRleOverlayOnlyMode());
                    assertSame(overlay, image.getRleVisualMapHandler());
                    assertSame(animation, overlay.getRleOverlayAnimation());
                    assertEquals(javafx.animation.Animation.Status.RUNNING, animation.getStatus());
                    assertSame(colors, gui.udpOverlayColors);
                    assertTrue(grabber.isLosslessCompressionLog());
                    assertEquals(panelY, overlay.getOverlayStage().getY());
                    overlay.redrawOverlay();
                    assertEquals(Color.MAGENTA, pattern.snapshot(null, null).getPixelReader().getColor(20, 72));
                    assertSeparatedStrip(panel, count);
                    gui.colorDialog.show();
                    if (count == 118) {
                        var close = overlay.getRleOverlayXBounds();
                        when(press.getX()).thenReturn(close.getMinX() + 2);
                        when(press.getY()).thenReturn(close.getMinY() + 2);
                        panel.getOnMousePressed().handle(press);
                    } else if (count == 478) {
                        controller.showOverlay();
                    } else {
                        image.getStage().hide();
                        assertTrue(overlay.isShowing() && image.isRleOverlayOnlyMode());
                        assertSame(animation, overlay.getRleOverlayAnimation());
                        DialogManager.showTestCanvas(event);
                        overlay.getOverlayStage().hide();
                    }
                    assertFalse(overlay.isShowing());
                    assertTrue(image.getStage().isShowing());
                    assertTrue(gui.colorDialog.isShowing());
                    assertNull(overlay.getRleOverlayAnimation());
                    assertEquals(javafx.animation.Animation.Status.STOPPED, animation.getStatus());
                    assertFalse(gui.rleVisualMapVisible);
                    assertNull(gui.udpOverlayColors);
                    assertFalse(grabber.isLosslessCompressionLog());
                }
            } finally {
                if (overlay.isShowing()) overlay.getOverlayStage().hide();
                image.getStage().hide();
                gui.colorDialog.hide();
                settings.hide();
            }
        }
    }

    /**
     * Counts separate blue cells even when every LED shares a color. Both ends of
     * the strip must be filled and both statistics columns must start on the same row.
     *
     * @param panel visible diagnostic surface
     * @param count expected number of physical LED cells
     */
    private static void assertSeparatedStrip(Canvas panel, int count) {
        WritableImage frame = panel.snapshot(null, null);
        int width = (int) frame.getWidth();
        int cells = 0;
        int first = width;
        int last = -1;
        boolean inCell = false;
        for (int x = 0; x < width; x++) {
            boolean blue = frame.getPixelReader().getArgb(x, 28) == 0xff0000ff;
            if (blue) {
                if (!inCell) cells++;
                first = Math.min(first, x);
                last = x;
            }
            inCell = blue;
        }
        assertEquals(count, cells);
        assertTrue(first <= 5 && last >= width - 6, "LEDs must span the entire inner row");
        int left = firstTextRow(frame, 0, width / 2);
        int right = firstTextRow(frame, width / 2, width);
        assertTrue(left >= 37 && right >= 37, "Leave room between the strip and the statistics");
        assertEquals(left, right, 1, "LED count and Firefly FPS must align");
    }

    /**
     * Finds the first bright text below the LED row in one statistics column.
     *
     * @param frame diagnostic snapshot
     * @param start inclusive first column
     * @param end   exclusive last column
     * @return first text row, or -1 if the entire column is empty
     */
    private static int firstTextRow(WritableImage frame, int start, int end) {
        for (int y = 34; y < frame.getHeight(); y++) {
            for (int x = start; x < end; x++) {
                if ((frame.getPixelReader().getArgb(x, y) & 0x0000ff00) >= 0x8000) return y;
            }
        }
        return -1;
    }

    /**
     * Checks every pixel in the last two rows after scaling the panel to 125 percent.
     *
     * @param canvas diagnostic canvas that must remain clear of the magenta Test Image
     */
    private static void assertCleanBottomEdge(Canvas canvas) {
        SnapshotParameters parameters = new SnapshotParameters();
        parameters.setFill(Color.TRANSPARENT);
        parameters.setTransform(Transform.scale(1.25, 1.25));
        var pixels = canvas.snapshot(parameters, null);
        for (int y = (int) pixels.getHeight() - 2; y < pixels.getHeight(); y++) {
            for (int x = 0; x < pixels.getWidth(); x++) {
                int argb = pixels.getPixelReader().getArgb(x, y);
                assertEquals(0, argb & 0x00ffffff, "Unexpected color at " + x + ", " + y);
            }
        }
    }

    /**
     * Verifies the two independent windows and the spacing of dense and sparse LED rows.
     * Run with -Dglass.platform=Headless to keep the test off the user's desktop.
     *
     * @throws Exception if the UI thread fails to run the test or an assertion fails
     */
    @Test
    @EnabledIfSystemProperty(named = "glass.platform", matches = "Headless")
    void keepsGlowStreamVisibleWhenReopeningTheTestImage() throws Exception {
        FutureTask<Void> test = new FutureTask<>(() -> {
            checkOverlayTransitions();
            return null;
        });
        Platform.startup(test);
        test.get(30, TimeUnit.SECONDS);
    }
}
