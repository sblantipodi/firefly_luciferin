/*
  RleVisualMapHandler.java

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
package org.dpsoftware.gui.tc;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Rectangle2D;
import javafx.scene.Cursor;
import javafx.scene.Group;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.input.KeyCode;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.NativeExecutor;
import org.dpsoftware.config.Constants;
import org.dpsoftware.config.Enums;
import org.dpsoftware.grabber.GrabberSingleton;
import org.dpsoftware.grabber.ImageProcessor;
import org.dpsoftware.gui.GuiSingleton;
import org.dpsoftware.gui.LabelKey;
import org.dpsoftware.gui.TestCanvas;
import org.dpsoftware.gui.elements.DisplayInfo;
import org.dpsoftware.managers.DisplayManager;
import org.dpsoftware.network.NetworkSingleton;
import org.dpsoftware.network.tcpUdp.UdpRgb24;
import org.dpsoftware.utilities.CommonUtility;

import java.util.ArrayList;
import java.util.List;

/**
 * Draws GlowStream and RLE diagnostics in a reusable transparent window.
 * Its canvas and animation remain independent of the Test Image and live preview.
 */
@Getter
@Setter
@Slf4j
public class RleVisualMapHandler {

    private static final String GLOW_STREAM_LABEL = "[GLOWSTREAM protocol]";
    private static final Color CELL_BORDER = new Color(0.15, 0.15, 0.35, 1);
    private final TestCanvas tc;
    private Stage overlayStage;
    private Canvas overlayCanvas;
    private DisplayInfo panelDisplay;
    private double dragStartY;
    private double dragStartOffset;
    private boolean previousCompressionLog;
    private Rectangle2D rleOverlayXBounds;
    private Rectangle2D rleOverlayPanelBounds;
    private volatile boolean rleOverlayOnlyMode;
    private double rleOverlayYOffset = 0;
    private Timeline rleOverlayAnimation;

    /**
     * Binds diagnostics to the editor without creating a window until first use.
     *
     * @param tc Test Image to hide on first activation and reuse when reopened
     */
    public RleVisualMapHandler(TestCanvas tc) {
        this.tc = tc;
    }

    /**
     * Determines whether the current output uses uncompressed UDP datagrams.
     *
     * @return true for the full firmware's GlowStream network stream
     */
    private static boolean isGlowStream() {
        var config = MainSingleton.getInstance().config;
        return config.isFullFirmware() && config.isWirelessStream()
                && Enums.StreamType.UDP.getStreamType().equals(config.getStreamType());
    }

    /**
     * Creates the compact window once. The Test Image and the panel share the settings
     * window as owner so hiding either view leaves the other one running.
     */
    private void createOverlayWindow() {
        overlayCanvas = new Canvas();
        overlayStage = new Stage(StageStyle.TRANSPARENT);
        overlayStage.initOwner(tc.getStage().getOwner());
        Scene scene = new Scene(new Group(overlayCanvas), Color.TRANSPARENT);
        overlayStage.setScene(scene);
        overlayStage.setAlwaysOnTop(true);
        overlayStage.setOnHidden(_ -> releaseOverlay());
        scene.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ESCAPE) overlayStage.hide();
        });
        overlayCanvas.setOnMouseMoved(event -> overlayCanvas.setCursor(
                rleOverlayXBounds != null && rleOverlayXBounds.contains(event.getX(), event.getY())
                        ? Cursor.HAND : Cursor.V_RESIZE));
        overlayCanvas.setOnMousePressed(event -> {
            if (rleOverlayXBounds != null && rleOverlayXBounds.contains(event.getX(), event.getY())) {
                overlayStage.hide();
                return;
            }
            dragStartY = event.getScreenY();
            dragStartOffset = rleOverlayYOffset;
        });
        overlayCanvas.setOnMouseDragged(event -> {
            rleOverlayYOffset = dragStartOffset + event.getScreenY() - dragStartY;
            updateStageBounds();
        });
    }

    /**
     * Fits the compact window and its canvas to the same whole-pixel panel bounds.
     * Retains the monitor geometry for subsequent draws to avoid enumerating
     * desktop displays on every animation frame.
     *
     * @return true on success, false if the configured monitor is unavailable
     */
    private boolean updateStageBounds() {
        DisplayInfo display = new DisplayManager().getDisplayInfo(MainSingleton.getInstance().config.getMonitorNumber());
        if (display == null) return false;
        panelDisplay = display;
        RleLayout layout = calculateRleLayout(display);
        overlayStage.setX(display.getMinX() + layout.leftMargin - 4);
        overlayStage.setY(display.getMinY() + layout.panelTopY - 2);
        overlayStage.setWidth(layout.panelWidth);
        overlayStage.setHeight(layout.panelHeight);
        overlayCanvas.setWidth(layout.panelWidth);
        overlayCanvas.setHeight(layout.panelHeight);
        return true;
    }

    /**
     * Checks the diagnostic window on the JavaFX application thread.
     *
     * @return true while the panel is visible, including alongside the Test Image
     */
    public boolean isShowing() {
        return overlayStage != null && overlayStage.isShowing();
    }

    /**
     * Opens diagnostics in place of the Test Image. Enables data collection for one
     * animation and keeps the editor canvas intact for a subsequent independent reopen.
     *
     * @return true when diagnostics are visible, false if no monitor could be resolved
     */
    public boolean startOverlayOnlyMode() {
        if (isShowing()) return true;
        if (overlayStage == null) createOverlayWindow();
        if (!updateStageBounds()) return false;
        tc.getStage().hide();
        tc.getStage().setFullScreen(false);
        previousCompressionLog = GrabberSingleton.getInstance().isLosslessCompressionLog();
        GrabberSingleton.getInstance().setLosslessCompressionLog(true);
        rleOverlayOnlyMode = true;
        GuiSingleton.getInstance().rleVisualMapVisible = true;
        overlayStage.show();
        overlayStage.toFront();
        redrawOverlay();
        double fps = Math.max(Integer.parseInt(Constants.DEFAULT_FRAMERATE), MainSingleton.getInstance().FPS_GW_CONSUMER);
        rleOverlayAnimation = new Timeline(new KeyFrame(javafx.util.Duration.millis(1000 / fps), _ -> redrawOverlay()));
        rleOverlayAnimation.setCycleCount(Timeline.INDEFINITE);
        rleOverlayAnimation.play();
        return true;
    }

    /**
     * Restores the panel above a reopened Test Image while preserving its drag offset,
     * frame snapshot and running animation.
     */
    public void showAboveTestImage() {
        if (!isShowing()) return;
        rleOverlayOnlyMode = false;
        updateStageBounds();
        overlayStage.toFront();
    }

    /**
     * Stops data collection and the animation when the panel itself is hidden.
     * Closing the Test Image must leave these resources active.
     */
    private void releaseOverlay() {
        rleOverlayOnlyMode = false;
        if (rleOverlayAnimation != null) {
            rleOverlayAnimation.stop();
            rleOverlayAnimation = null;
        }
        GuiSingleton gui = GuiSingleton.getInstance();
        gui.rleVisualMapVisible = false;
        gui.udpOverlayColors = null;
        GrabberSingleton.getInstance().setLosslessCompressionLog(previousCompressionLog);
        rleOverlayPanelBounds = null;
        rleOverlayXBounds = null;
    }

    /**
     * Draw an "HDR" badge (colored gradient) or "SDR" label (gray) to the left of the close button.
     * The HDR label uses a horizontal red→orange→yellow→green gradient; SDR is rendered in gray.
     *
     * @param rleCloseX X coordinate of the close button
     * @param rleCloseY Y coordinate of the close button
     * @param gc        graphics context for drawing
     */
    private static void drawHdrSdrIndicator(double rleCloseX, double rleCloseY, GraphicsContext gc) {
        Font labelFont = Font.font(java.awt.Font.MONOSPACED, FontWeight.BOLD, 13);
        Text labelText = new Text(MainSingleton.getInstance().hdrActive ? Constants.HDR : Constants.SDR);
        labelText.setFont(labelFont);
        double labelW = labelText.getLayoutBounds().getWidth();
        double hdrGap = 8;
        double labelX = rleCloseX - labelW - hdrGap;
        double labelY = rleCloseY + labelText.getLayoutBounds().getHeight() - 4;
        if (MainSingleton.getInstance().hdrActive) {
            LinearGradient hdrGradient = new LinearGradient(
                    0, 0, 1, 0, true, CycleMethod.NO_CYCLE,
                    new Stop(0, Color.RED),
                    new Stop(0.33, Color.ORANGE),
                    new Stop(0.66, Color.YELLOW),
                    new Stop(1, Color.GREEN)
            );
            gc.setFill(hdrGradient);
            gc.setFont(labelFont);
            gc.fillText(Constants.HDR, labelX, labelY);
        } else {
            gc.setFill(new Color(0.55, 0.55, 0.55, 0.85));
            gc.setFont(labelFont);
            gc.fillText(Constants.SDR, labelX, labelY);
        }
    }

    /**
     * Clears only the diagnostic surface, ignoring callbacks queued before closure.
     */
    public void redrawOverlay() {
        if (!isShowing()) return;
        overlayCanvas.getGraphicsContext2D().clearRect(0, 0, overlayCanvas.getWidth(), overlayCanvas.getHeight());
        drawRleVisualMap();
    }

    /**
     * Draws the diagnostic panel and its close button. The UDP panel stays
     * available while waiting for the first frame, even without an RLE map.
     */
    private void drawRleVisualMap() {
        if (!isGlowStream() && NetworkSingleton.lastRleEntries.isEmpty()) return;
        RleLayout layout = calculateRleLayout(panelDisplay);
        Font fpsFont = Font.font(java.awt.Font.MONOSPACED, FontWeight.BOLD, 11);
        GraphicsContext gc = overlayCanvas.getGraphicsContext2D();
        gc.save();
        gc.translate(4 - layout.leftMargin, 2 - layout.panelTopY);
        gc.setFill(new Color(0, 0, 0, 0.65));
        gc.fillRoundRect(layout.leftMargin - 4, layout.panelTopY - 2, layout.panelWidth, layout.panelHeight, 4, 4);
        rleOverlayPanelBounds = new Rectangle2D(0, 0, layout.panelWidth, layout.panelHeight);
        double rleCloseSize = 14;
        double rleCloseMargin = 6;
        double rleCloseX = layout.leftMargin + layout.availWidth + 8 - rleCloseSize - rleCloseMargin;
        double rleCloseY = layout.panelTopY - 2 + rleCloseMargin;
        TestCanvas.drawCloseButton(gc, rleCloseX, rleCloseY, rleCloseSize);
        if (NativeExecutor.isWindows()) drawHdrSdrIndicator(rleCloseX, rleCloseY, gc);
        rleOverlayXBounds = new Rectangle2D(rleCloseX - layout.leftMargin + 4, rleCloseMargin, rleCloseSize, rleCloseSize);
        drawRleVisualMapContent(fpsFont, layout);
        gc.restore();
    }

    /**
     * Draws the RLE grid with the color and group leader rows.
     *
     * @param cursorY top of the visual area
     * @param availWidth available width in canvas units
     * @param cellSize side length of each square
     * @param cellGap horizontal gap between squares
     * @param visualHeight vertical spacing between rows
     * @param visualXStart left edge of the first square
     */
    private void drawRleBlockCells(double cursorY, double availWidth, int cellSize, int cellGap,
                                   double visualHeight, double visualXStart) {
        final char FULL_BLOCK = '█';
        String visualPattern = NetworkSingleton.lastRleVisualBar;
        int charsPerLine = (int) (availWidth / (cellSize + cellGap));
        if (charsPerLine < 10) charsPerLine = 10;
        double rowBaseY = cellSize <= 6 ? cursorY + visualHeight : cursorY;
        GraphicsContext gc = overlayCanvas.getGraphicsContext2D();
        for (int vi = 0; vi < visualPattern.length(); vi += charsPerLine) {
            int endLimit = Math.min(vi + charsPerLine, visualPattern.length());
            double lineCursorY = rowBaseY;
            for (int ci = vi; ci < endLimit; ci++) {
                char ch = visualPattern.charAt(ci);
                boolean isLeader = ch == FULL_BLOCK || ch == '#';
                double cellX = visualXStart + (ci - vi) * (cellSize + cellGap);
                Color cellColor;
                // Draw a contrasting background frame behind each cell so it stands out
                gc.setFill(CELL_BORDER);
                gc.fillRect(cellX - 1, lineCursorY - 1, cellSize + 2, cellSize + 2);
                if (NetworkSingleton.lastRleLedsColors != null && ci < NetworkSingleton.lastRleLedsColors.length) {
                    java.awt.Color ledColor = ImageProcessor.inverseGammaCorrection(NetworkSingleton.lastRleLedsColors[ci]);
                    cellColor = new Color(ledColor.getRed() / 255.0, ledColor.getGreen() / 255.0,
                            ledColor.getBlue() / 255.0, ledColor.getAlpha() / 255.0);
                    gc.setFill(isLeader ? new Color(0, 1, 0, 0.85) : new Color(0.25, 0.25, 0.25, 0.7));
                    gc.fillRect(cellX, lineCursorY + visualHeight, cellSize, cellSize);
                } else {
                    cellColor = isLeader ? Color.WHITE : new Color(0.35, 0.35, 0.35, 1.0);
                }
                gc.setFill(cellColor);
                gc.fillRect(cellX, lineCursorY, cellSize, cellSize);
            }
            rowBaseY += visualHeight;
        }
    }

    /**
     * Spreads GlowStream colors across the full strip. Shared edges are calculated
     * in render pixels so fractional display scaling cannot accumulate rounding errors.
     * Reserve a separator wherever the strip can fit a pixel for every LED and gap.
     *
     * @param layout panel dimensions and snapshot of the last successful GlowStream frame
     * @param y      top edge of the strip in canvas coordinates
     */
    private void drawUdpColors(RleLayout layout, double y) {
        java.awt.Color[] colors = layout.udpColors;
        if (colors == null || colors.length == 0) return;
        GraphicsContext gc = overlayCanvas.getGraphicsContext2D();
        double scale = overlayStage.getRenderScaleX();
        int width = (int) Math.round(layout.availWidth * scale);
        int gap = width >= 2 * colors.length - 1 ? 1 : 0;
        double x = layout.leftMargin;
        gc.setFill(CELL_BORDER);
        gc.fillRect(x - 1, y - 1, width / scale + 2, 10);
        int left = 0;
        for (int i = 0; i < colors.length; i++) {
            int right = (int) ((long) (i + 1) * (width + gap) / colors.length) - gap;
            if (right > left) {
                java.awt.Color pixel = ImageProcessor.inverseGammaCorrection(colors[i]);
                gc.setFill(Color.rgb(pixel.getRed(), pixel.getGreen(), pixel.getBlue()));
                gc.fillRect(x + left / scale, y, (right - left) / scale, 8);
            }
            left = right + gap;
        }
    }

    /**
     * Draws the active protocol's colors and statistics alongside the shared FPS labels.
     *
     * @param fpsFont font for the statistics and FPS labels
     * @param layout  panel coordinates and optional UDP snapshot for this draw
     */
    private void drawRleVisualMapContent(Font fpsFont, RleLayout layout) {
        double marginX = layout.leftMargin;
        double availWidth = layout.availWidth;
        double entriesLineY = layout.entriesLineY;
        double statsLineY = layout.statsLineY;
        GraphicsContext gc = overlayCanvas.getGraphicsContext2D();
        // Entries text wrap onto new lines when exceeding available width
        Font currentFont = Font.font(java.awt.Font.MONOSPACED, FontWeight.BOLD, fpsFont.getSize() * 0.85);
        Text tempText = new Text();
        tempText.setFont(currentFont);
        List<String> entryLines = layout.glowStream ? List.of(GLOW_STREAM_LABEL)
                : wrapLongRleEntries(NetworkSingleton.lastRleEntries, availWidth, currentFont);
        gc.setFill(new Color(0.9, 0.75, 0.3, 1));
        double lineH = tempText.getLayoutBounds().getHeight();
        int lineGap = entryLines.size() > 1 ? 0 : 1; // tighter spacing when wrapping
        double cursorY = entriesLineY;
        for (String line : entryLines) {
            gc.setFont(currentFont);
            gc.fillText(line, marginX, cursorY);
            cursorY += lineH + lineGap;
        }
        // Visual pattern block cells always anchored at the original entries line position
        // so they don't shift when RLE entries wrap onto multiple lines
        if (layout.glowStream) {
            drawUdpColors(layout, layout.panelTopY + 22);
        } else {
            drawRleBlockCells(entriesLineY + lineH + lineGap, availWidth, (int) layout.cellSize,
                    (int) layout.cellGap, layout.visualHeight, layout.visualXStart);
        }
        // Both GlowStream columns share their baselines and the same clearance below the color row.
        String producerFps = CommonUtility.getWord(LabelKey.INFO_PRODUCING) + MainSingleton.getInstance().FPS_PRODUCER + Constants.FPS_VAL;
        String consumerFps = CommonUtility.getWord(LabelKey.INFO_CONSUMING) + MainSingleton.getInstance().FPS_GW_CONSUMER + Constants.FPS_VAL;
        Text fpsMeasure = new Text(consumerFps);
        fpsMeasure.setFont(fpsFont);
        double rightEdge = marginX + availWidth;
        double consumerY = statsLineY + fpsFont.getSize() * 2 - 2;
        double producerY = consumerY - fpsMeasure.getLayoutBounds().getHeight() - 2;
        gc.setFont(fpsFont);
        gc.setFill(new Color(0.7, 1, 0.7, 1));
        gc.fillText(layout.statsMain, marginX, layout.glowStream ? producerY : statsLineY);
        gc.setFill(new Color(1.0, 0.5, 0, 1));
        gc.fillText(layout.statsGamma, marginX + 2, layout.glowStream ? consumerY : statsLineY + 5 + fpsFont.getSize());
        gc.setFill(new Color(1, 1, 1, 0.85));
        gc.fillText(consumerFps, rightEdge - fpsMeasure.getLayoutBounds().getWidth(), consumerY);
        fpsMeasure.setText(producerFps);
        gc.fillText(producerFps, rightEdge - fpsMeasure.getLayoutBounds().getWidth(), producerY);
    }

    /**
     * Sizes the panel using the active transport and takes a single UDP snapshot for this draw.
     *
     * @param display current monitor bounds and available desktop area
     * @return dimensions, labels and snapshot used for a single panel draw
     */
    private RleLayout calculateRleLayout(DisplayInfo display) {
        double virtualWidth = display.getWidth();
        double virtualHeight = display.getHeight();
        RleLayout layout = new RleLayout();
        Font fpsFont = Font.font(java.awt.Font.MONOSPACED, FontWeight.BOLD, 11);
        layout.availWidth = virtualWidth * 0.80;
        layout.leftMargin = (virtualWidth - layout.availWidth) / 2;
        layout.glowStream = isGlowStream();
        Text tempText = new Text(layout.glowStream ? GLOW_STREAM_LABEL : "[Entries: " + NetworkSingleton.lastRleEntries + "]");
        tempText.setFont(fpsFont);
        double entriesLineHeight = tempText.getLayoutBounds().getHeight();
        int charCount = Math.max(1, NetworkSingleton.lastRleLedCount);
        if (layout.glowStream) {
            layout.udpColors = GuiSingleton.getInstance().udpOverlayColors;
            int count = layout.udpColors == null ? 0 : layout.udpColors.length;
            int packets = count == 0 ? 0 : UdpRgb24.chunkCount(count);
            layout.statsMain = "[LEDs: " + count + ", Packets: " + packets + "]";
            layout.visualHeight = 16;
        } else {
            double cellsTargetWidth = layout.availWidth * 0.75;
            layout.cellGap = 1;
            layout.cellSize = Math.max(1, (int) (cellsTargetWidth / charCount) - layout.cellGap);
            if (layout.cellSize > 8) {
                layout.cellSize = 8;
            }
            layout.visualHeight = layout.cellSize + 4;
            layout.statsMain = "[LEDs: " + NetworkSingleton.lastRleLedCount
                    + ", Group by: " + MainSingleton.getInstance().config.getGroupBy()
                    + ", Group count: " + NetworkSingleton.lastRleGroupCount
                    + ", Leaders: " + NetworkSingleton.lastRleLeaderCount + "]";
        }
        layout.statsGamma = "Adaptive Gamma: " + String.format("%.3f", Double.longBitsToDouble(ImageProcessor.currentGammaAtomic.get()));
        tempText = new Text(layout.statsMain);
        tempText.setFont(fpsFont);
        double statsHeight = tempText.getLayoutBounds().getHeight();
        // Use the same monitor snapshot for sizing and Windows taskbar clearance.
        double baseOffset = NativeExecutor.isWindows()
                ? Math.max(0, virtualHeight - (display.getMaxY() - display.getMinY())) : 100;
        double bottomAnchor = virtualHeight - baseOffset + rleOverlayYOffset;
        double currentY = bottomAnchor;
        currentY -= (layout.glowStream ? 2 : 1) * statsHeight + 4;
        layout.statsLineY = currentY;
        currentY -= layout.visualHeight;
        double visualCellWidth = (layout.cellSize + layout.cellGap) * charCount;
        layout.visualXStart = layout.leftMargin + (layout.availWidth - visualCellWidth) / 2;
        currentY -= entriesLineHeight + 4;
        layout.entriesLineY = currentY;
        layout.panelTopY = layout.entriesLineY - fpsFont.getSize();
        layout.panelBottomY = bottomAnchor;
        double minPanelTopY = 4;
        double maxPanelBottomY = virtualHeight - 4;
        double correction = 0;
        if (layout.panelTopY < minPanelTopY) {
            correction = minPanelTopY - layout.panelTopY;
        } else if (layout.panelBottomY > maxPanelBottomY) {
            correction = maxPanelBottomY - layout.panelBottomY;
        }
        if (correction != 0) {
            rleOverlayYOffset += correction;
            layout.statsLineY += correction;
            layout.entriesLineY += correction;
            layout.panelTopY += correction;
            layout.panelBottomY += correction;
        }
        // Fractional font metrics can leave a partially cleared edge when Windows scales the window.
        layout.panelWidth = Math.ceil(layout.availWidth + 8);
        layout.panelHeight = Math.ceil(layout.panelBottomY - layout.panelTopY);
        // The GlowStream strip has its own row above both lines of statistics.
        if (!layout.glowStream) layout.statsLineY = (layout.panelTopY + layout.panelBottomY) / 2.0;
        return layout;
    }

    /**
     * Wrap a comma-separated RLE entries string so that each line fits within {@code maxWidth}.
     * Returns a list of lines. Breaks only at comma boundaries to keep individual groups intact.
     */
    private List<String> wrapLongRleEntries(String rleEntries, double maxWidth, Font font) {
        Text measure = new Text();
        measure.setFont(font);
        String[] groups = rleEntries.split(",");
        if (groups.length == 0 || (groups.length == 1 && groups[0].isEmpty())) {
            return List.of("[Entries: " + rleEntries + "]");
        }
        double currentLineW = 0;
        StringBuilder lineBuilder = new StringBuilder();
        List<String> lines = new ArrayList<>();
        for (String group : groups) {
            String entry;
            if (MainSingleton.getInstance().config.isFullFirmware() && MainSingleton.getInstance().config.isWirelessStream()) {
                entry = "[" + group + "]";
            } else {
                entry = group;
            }
            measure.setText(entry);
            double entryW = measure.getLayoutBounds().getWidth() + 2; // include separator
            if (currentLineW + entryW > maxWidth && currentLineW > 0) {
                lines.add(lineBuilder.toString());
                lineBuilder.setLength(0);
                currentLineW = 0;
            }
            if (!lineBuilder.isEmpty()) {
                lineBuilder.append(", ");
                currentLineW += 10; // space for separator in monospace
            }
            lineBuilder.append(entry);
            currentLineW += entryW;
        }
        if (!lineBuilder.isEmpty()) {
            lines.add(lineBuilder.toString());
        }
        return lines;
    }

    /**
     * Layout coordinates and properties shared by the GlowStream and RLE panels.
     */
    private static class RleLayout {
        boolean glowStream;
        double panelWidth;
        double panelHeight;
        java.awt.Color[] udpColors;
        double leftMargin;
        double panelTopY;
        double panelBottomY;
        double availWidth;
        double entriesLineY;
        double statsLineY;
        double cellSize;
        double cellGap;
        double visualHeight;
        double visualXStart;
        String statsMain;
        String statsGamma;
    }
}
