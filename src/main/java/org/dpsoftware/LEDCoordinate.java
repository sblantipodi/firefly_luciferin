/*
  LEDCoordinate.java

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
package org.dpsoftware;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.dpsoftware.config.Configuration;
import org.dpsoftware.config.Constants;
import org.dpsoftware.config.Enums;
import org.dpsoftware.config.LocalizedEnum;
import org.dpsoftware.gui.elements.Satellite;
import org.dpsoftware.managers.dto.LedMatrixInfo;
import org.dpsoftware.utilities.CommonUtility;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;


/**
 * X Y coordinate for LEDs, generate fullscreen, letterbox and pillarbox matrix.
 */
@NoArgsConstructor
@AllArgsConstructor
@Getter
@Setter
@Slf4j
public class LEDCoordinate {

    private int x;
    private int y;
    private int width;
    private int height;
    private boolean active = true;
    private boolean groupedLed;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String zone;

    /**
     * Converts a LED matrix key to the physical strip number displayed by the desktop and web layouts.
     * Applies the configured strip orientation and starting offset, wrapping the result into
     * the range {@code 1..totalLeds}.
     *
     * @param config    configuration providing the strip orientation and starting offset
     * @param key       one-based LED matrix key, including grouped LED entries
     * @param totalLeds total number of LEDs in the numbering domain; must be positive
     * @return one-based physical LED number after applying orientation and offset
     * @throws ArithmeticException if {@code totalLeds} is zero
     */
    public static int displayNumber(Configuration config, int key, int totalLeds) {
        int offset = config.getLedStartOffset();
        boolean clockwise = Enums.Orientation.CLOCKWISE.equals(
                LocalizedEnum.fromBaseStr(Enums.Orientation.class, config.getOrientation()));
        return Math.floorMod(clockwise ? totalLeds - key - offset : key - offset - 1, totalLeds) + 1;
    }

    public LEDCoordinate(int x, int y, int width, int height, boolean groupedLed, String zone) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        this.groupedLed = groupedLed;
        this.zone = zone;
    }

    /**
     * Calculate tale border size
     *
     * @param width screen width
     * @return tale border size
     */
    public static int calculateTaleBorder(int width) {
        return (Constants.TEST_CANVAS_BORDER_RATIO * width) / Constants.REFERENCE_RESOLUTION_FOR_SCALING_X;
    }

    /**
     * Resolves the inclusive LED range for a configured satellite.
     *
     * @param sat satellite where to do the calculation
     * @return record with start and end
     */
    public static getStartEndLeds getGetStartEndLeds(Satellite sat) {
        return satelliteRange(sat.getZone(), MainSingleton.getInstance().ledNumber);
    }

    /**
     * Resolves the selected zone without modifying the satellite when the bottom row is split.
     *
     * @param zone     stored zone name
     * @param ledCount number of samples in the current capture
     * @return one-based inclusive range, or zero bounds for a missing zone
     */
    public static getStartEndLeds satelliteRange(String zone, int ledCount) {
        int start, end;
        if (zone.equals(Enums.PossibleZones.ENTIRE_SCREEN.getBaseI18n())) {
            start = 1;
            end = ledCount;
        } else {
            LinkedHashMap<Integer, LEDCoordinate> ledMatrix = MainSingleton.getInstance().config.getLedMatrixInUse(MainSingleton.getInstance().config.getDefaultLedMatrix());
            String correctedColor = zone;
            if (zone.equals(Enums.PossibleZones.TOP_RIGHT.getBaseI18n()) || zone.equals(Enums.PossibleZones.TOP_LEFT.getBaseI18n())) {
                correctedColor = Enums.PossibleZones.TOP.getBaseI18n();
            }
            if (!CommonUtility.isSplitBottomRow(MainSingleton.getInstance().config.getSplitBottomMargin())) {
                if (zone.equals(Enums.PossibleZones.BOTTOM_RIGHT.getBaseI18n()) || zone.equals(Enums.PossibleZones.BOTTOM_LEFT.getBaseI18n())) {
                    correctedColor = Enums.PossibleZones.BOTTOM.getBaseI18n();
                }
            }
            String finalCorrectedColor = correctedColor;
            List<Integer> filteredList;
            filteredList = ledMatrix.entrySet().stream()
                    .filter(e -> finalCorrectedColor.equals(e.getValue().getZone()))
                    .map(Map.Entry::getKey)
                    .toList();
            start = filteredList
                    .stream()
                    .mapToInt(v -> v)
                    .min().orElse(0);
            end = filteredList
                    .stream()
                    .mapToInt(v -> v)
                    .max().orElse(0);
            if (zone.equals(Enums.PossibleZones.TOP_RIGHT.getBaseI18n())) {
                end = start + ((end - start) / 3);
            }
            if (zone.equals(Enums.PossibleZones.TOP_LEFT.getBaseI18n())) {
                int segment = (end - start) / 3;
                start = start + (segment * 2);
            }
            if (!CommonUtility.isSplitBottomRow(MainSingleton.getInstance().config.getSplitBottomMargin())) {
                if (zone.equals(Enums.PossibleZones.BOTTOM_LEFT.getBaseI18n())) {
                    end = start + ((end - start) / 3);
                }
                if (zone.equals(Enums.PossibleZones.BOTTOM_RIGHT.getBaseI18n())) {
                    int segment = (end - start) / 3;
                    start = start + (segment * 2);
                }
            }
        }
        return new getStartEndLeds(start, end);
    }

    /**
     * Calculate borders for fit to screen, 4:3, 16:9, 21:9, 32:9
     *
     * @param screenWidth  screen width
     * @param screenHeight screen height
     */
    int calculateBorders(int screenWidth, int screenHeight) {
        var monitorAR = CommonUtility.checkMonitorAspectRatio(screenWidth, screenHeight);
        return switch (monitorAR) {
            case AR_43 -> 0;
            case AR_169 -> ((screenWidth * 480) / Constants.REFERENCE_RESOLUTION_FOR_SCALING_X) + 100;
            case AR_219 -> ((screenWidth * 440) / 3440) + 100;
            case AR_329 -> ((screenWidth * 960) / Constants.REFERENCE_RESOLUTION_FOR_SCALING_X) + 100;
        };
    }

    /**
     * Initialize the full, letterbox and pillarbox LED matrices from the given info.
     *
     * @param info LED matrix info
     * @return map of aspect ratio to generated matrix
     */
    public static Map<Enums.AspectRatio, LinkedHashMap<Integer, LEDCoordinate>> initializeAllMatrices(LedMatrixInfo info) {
        Map<Enums.AspectRatio, LinkedHashMap<Integer, LEDCoordinate>> result = new LinkedHashMap<>();
        try {
            LEDCoordinate instance = new LEDCoordinate();
            result.put(Enums.AspectRatio.FULLSCREEN, instance.initializeLedMatrix(Enums.AspectRatio.FULLSCREEN, (LedMatrixInfo) info.clone()));
            result.put(Enums.AspectRatio.LETTERBOX, instance.initializeLedMatrix(Enums.AspectRatio.LETTERBOX, (LedMatrixInfo) info.clone()));
            result.put(Enums.AspectRatio.PILLARBOX, instance.initializeLedMatrix(Enums.AspectRatio.PILLARBOX, (LedMatrixInfo) info.clone()));
        } catch (CloneNotSupportedException e) {
            log.error("Unable to clone LED matrix info: {}", e.getMessage());
        }
        return result;
    }

    /**
     * Init LEFT side LEDs
     *
     * @param defaultLedMatrix matrix to store
     * @param ledMatrixInfo    infos used to create the LED matrix
     * @param ledNum           current LEDs
     * @return next LED to process
     */
    @SuppressWarnings("SuspiciousNameCombination")
    private int leftLed(LinkedHashMap<Integer, LEDCoordinate> defaultLedMatrix, LedMatrixInfo ledMatrixInfo, int ledNum) {
        if (ledMatrixInfo.getLeftLed() > 0) {
            int totalLeds = ledMatrixInfo.getLeftLedOriginal();
            int numGroups = ledMatrixInfo.getLeftLed();
            int baseSize = totalLeds / numGroups;
            int remainder = totalLeds % numGroups;
            var leftLedDistance = (ledMatrixInfo.getScreenHeight() - (ledMatrixInfo.getCornerGapTopBottom() * 2)) / numGroups;
            int cornerGapTopBottomAccurate = (ledMatrixInfo.getScreenHeight() - (leftLedDistance * numGroups)) / 2;
            int x, y, taleWidth, taleHeight;
            for (int i = numGroups; i >= 1; i--) {
                int groupSize = baseSize + (i <= remainder ? 1 : 0);
                x = ledMatrixInfo.getPillarboxBorder();
                y = Math.max(0, (((ledMatrixInfo.getScreenHeight() - (leftLedDistance * i)) - cornerGapTopBottomAccurate) + ledMatrixInfo.getLetterboxBorder()) - calculateTaleBorder(ledMatrixInfo.getScreenWidth()));
                taleWidth = ledMatrixInfo.getSideAreaWidth();
                taleHeight = leftLedDistance;
                for (int groupIndex = 0; groupIndex < groupSize; groupIndex++) {
                    defaultLedMatrix.put(++ledNum, new LEDCoordinate(x, y, taleWidth, taleHeight, groupIndex != 0, Enums.PossibleZones.LEFT.getBaseI18n()));
                }
            }
        }
        return ledNum;
    }

    /**
     * Init BOTTOM LEFT LEDs
     *
     * @param defaultLedMatrix matrix to store
     * @param ledMatrixInfo    infos used to create the LED matrix
     * @param ledNum           current LEDs
     */
    private void bottomLeft(LinkedHashMap<Integer, LEDCoordinate> defaultLedMatrix, LedMatrixInfo ledMatrixInfo, int ledNum) {
        if (CommonUtility.isSplitBottomRow(ledMatrixInfo.getSplitBottomRow())) {
            if (ledMatrixInfo.getBottomLeftLed() > 0) {
                int totalLeds = ledMatrixInfo.getBottomLeftLedOriginal();
                int numGroups = ledMatrixInfo.getBottomLeftLed();
                int baseSize = totalLeds / numGroups;
                int remainder = totalLeds % numGroups;
                var bottomLedLeftDistance = (((ledMatrixInfo.getScreenWidth() - (ledMatrixInfo.getCornerGapSide() * 2)) - ledMatrixInfo.getSplitBottomMargin()) / 2) / numGroups;
                int x, y, taleWidth, taleHeight;
                for (int i = 1; i <= numGroups; i++) {
                    int groupSize = baseSize + (i <= remainder ? 1 : 0);
                    x = (((bottomLedLeftDistance * i) - bottomLedLeftDistance) + ledMatrixInfo.getCornerGapSide()) + ledMatrixInfo.getPillarboxBorder();
                    y = (ledMatrixInfo.getScreenHeight() - ledMatrixInfo.getTopBottomAreaHeight()) + ledMatrixInfo.getLetterboxBorder();
                    taleWidth = bottomLedLeftDistance;
                    taleHeight = ledMatrixInfo.getTopBottomAreaHeight();
                    for (int groupIndex = 0; groupIndex < groupSize; groupIndex++) {
                        defaultLedMatrix.put(++ledNum, new LEDCoordinate(x, y, taleWidth, taleHeight, groupIndex != 0, Enums.PossibleZones.BOTTOM_LEFT.getBaseI18n()));
                    }
                }
            }
        }
    }

    /**
     * Init TOP LEDs
     *
     * @param defaultLedMatrix matrix to store
     * @param ledMatrixInfo    infos used to create the LED matrix
     * @param ledNum           current LEDs
     * @return next LED to process
     */
    @SuppressWarnings("SuspiciousNameCombination")
    private int topLed(LinkedHashMap<Integer, LEDCoordinate> defaultLedMatrix, LedMatrixInfo ledMatrixInfo, int ledNum) {
        if (ledMatrixInfo.getTopLed() > 0) {
            int totalLeds = ledMatrixInfo.getTopLedOriginal();
            int numGroups = ledMatrixInfo.getTopLed();
            int baseSize = totalLeds / numGroups;
            int remainder = totalLeds % numGroups;
            var topLedDistance = (ledMatrixInfo.getScreenWidth() - (ledMatrixInfo.getCornerGapSide() * 2)) / numGroups;
            int cornerGapSideAccurate = (ledMatrixInfo.getScreenWidth() - (topLedDistance * numGroups)) / 2;
            int x, y, taleWidth, taleHeight;
            for (int i = 1; i <= numGroups; i++) {
                int groupSize = baseSize + (i <= remainder ? 1 : 0);
                x = ((ledMatrixInfo.getScreenWidth() - (topLedDistance * i)) - cornerGapSideAccurate) + ledMatrixInfo.getPillarboxBorder();
                y = ledMatrixInfo.getLetterboxBorder();
                taleWidth = topLedDistance;
                taleHeight = ledMatrixInfo.getTopBottomAreaHeight();
                for (int groupIndex = 0; groupIndex < groupSize; groupIndex++) {
                    defaultLedMatrix.put(++ledNum, new LEDCoordinate(x, y, taleWidth, taleHeight, groupIndex != 0, Enums.PossibleZones.TOP.getBaseI18n()));
                }
            }
        }
        return ledNum;
    }

    /**
     * Init RIGHT side LEDs
     *
     * @param defaultLedMatrix matrix to store
     * @param ledMatrixInfo    infos used to create the LED matrix
     * @param ledNum           current LEDs
     * @return next LED to process
     */
    @SuppressWarnings("SuspiciousNameCombination")
    private int rightLed(LinkedHashMap<Integer, LEDCoordinate> defaultLedMatrix, LedMatrixInfo ledMatrixInfo, int ledNum) {
        if (ledMatrixInfo.getRightLed() > 0) {
            int totalLeds = ledMatrixInfo.getRightLedOriginal();
            int numGroups = ledMatrixInfo.getRightLed();
            int baseSize = totalLeds / numGroups;
            int remainder = totalLeds % numGroups;
            var rightLedDistance = (ledMatrixInfo.getScreenHeight() - (ledMatrixInfo.getCornerGapTopBottom() * 2)) / numGroups;
            int cornerGapTopBottomAccurate = (ledMatrixInfo.getScreenHeight() - (rightLedDistance * numGroups)) / 2;
            int x, y, taleWidth, taleHeight;
            for (int i = 1; i <= numGroups; i++) {
                int groupSize = baseSize + (i <= remainder ? 1 : 0);
                x = (ledMatrixInfo.getScreenWidth() - ledMatrixInfo.getSideAreaWidth()) + ledMatrixInfo.getPillarboxBorder();
                y = Math.max(0, (((ledMatrixInfo.getScreenHeight() - (rightLedDistance * i)) - cornerGapTopBottomAccurate) + ledMatrixInfo.getLetterboxBorder()) - calculateTaleBorder(ledMatrixInfo.getScreenWidth()));
                taleWidth = ledMatrixInfo.getSideAreaWidth();
                taleHeight = rightLedDistance;
                for (int groupIndex = 0; groupIndex < groupSize; groupIndex++) {
                    defaultLedMatrix.put(++ledNum, new LEDCoordinate(x, y, taleWidth, taleHeight, groupIndex != 0, Enums.PossibleZones.RIGHT.getBaseI18n()));
                }
            }
        }
        return ledNum;
    }

    /**
     * Init BOTTOM LEDs
     *
     * @param defaultLedMatrix matrix to store
     * @param ledMatrixInfo    infos used to create the LED matrix
     * @param ledNum           current LEDs
     * @return next LED to process
     */
    private int bottomLed(LinkedHashMap<Integer, LEDCoordinate> defaultLedMatrix, LedMatrixInfo ledMatrixInfo, int ledNum) {
        if (ledMatrixInfo.getBottomRowLed() > 0) {
            int totalLeds = ledMatrixInfo.getBottomRowLedOriginal();
            int numGroups = ledMatrixInfo.getBottomRowLed();
            int baseSize = totalLeds / numGroups;
            int remainder = totalLeds % numGroups;
            int cornerGapSideAccurate = (ledMatrixInfo.getScreenWidth() - (ledMatrixInfo.getBottomLedDistance() * numGroups)) / 2;
            int x, y, taleWidth, taleHeight;
            for (int i = 1; i <= numGroups; i++) {
                int groupSize = baseSize + (i <= remainder ? 1 : 0);
                x = (((ledMatrixInfo.getBottomLedDistance() * i) - ledMatrixInfo.getBottomLedDistance()) + cornerGapSideAccurate) + ledMatrixInfo.getPillarboxBorder();
                y = (ledMatrixInfo.getScreenHeight() - ledMatrixInfo.getTopBottomAreaHeight()) + ledMatrixInfo.getLetterboxBorder();
                taleWidth = ledMatrixInfo.getBottomLedDistance();
                taleHeight = ledMatrixInfo.getTopBottomAreaHeight();
                for (int groupIndex = 0; groupIndex < groupSize; groupIndex++) {
                    defaultLedMatrix.put(++ledNum, new LEDCoordinate(x, y, taleWidth, taleHeight, groupIndex != 0, Enums.PossibleZones.BOTTOM.getBaseI18n()));
                }
            }
        }
        return ledNum;
    }

    /**
     * Init BOTTOM RIGHT LEDs
     *
     * @param defaultLedMatrix matrix to store
     * @param ledMatrixInfo    infos used to create the LED matrix
     * @param ledNum           current LEDs
     * @return next LED to process
     */
    private int bottomRightLed(LinkedHashMap<Integer, LEDCoordinate> defaultLedMatrix, LedMatrixInfo ledMatrixInfo, int ledNum) {
        if (ledMatrixInfo.getBottomRightLed() > 0) {
            int totalLeds = ledMatrixInfo.getBottomRightLedOriginal();
            int numGroups = ledMatrixInfo.getBottomRightLed();
            int baseSize = totalLeds / numGroups;
            int remainder = totalLeds % numGroups;
            int x, y, taleWidth, taleHeight;
            for (int i = numGroups; i > 0; i--) {
                int groupSize = baseSize + (i <= remainder ? 1 : 0);
                x = ledMatrixInfo.getScreenWidth() - (ledMatrixInfo.getBottomLedDistance() * i) - ledMatrixInfo.getCornerGapSide() + ledMatrixInfo.getPillarboxBorder();
                y = (ledMatrixInfo.getScreenHeight() - ledMatrixInfo.getTopBottomAreaHeight()) + ledMatrixInfo.getLetterboxBorder();
                taleWidth = ledMatrixInfo.getBottomLedDistance();
                taleHeight = ledMatrixInfo.getTopBottomAreaHeight();
                for (int groupIndex = 0; groupIndex < groupSize; groupIndex++) {
                    defaultLedMatrix.put(++ledNum, new LEDCoordinate(x, y, taleWidth, taleHeight, groupIndex != 0, Enums.PossibleZones.BOTTOM_RIGHT.getBaseI18n()));
                }
            }
        }
        return ledNum;
    }

    /**
     * +
     * Small record for satellites
     *
     * @param start zone where satellite starts
     * @param end   zone where satellite ends
     */
    public record getStartEndLeds(int start, int end) {
    }

    /**
     * Init LED Matrixes
     *
     * @param aspectRatio   aspect ratio in use
     * @param ledMatrixInfo infos used to create the LED matrix
     * @return
     */
    @SuppressWarnings({"All"})
    public LinkedHashMap<Integer, LEDCoordinate> initializeLedMatrix(Enums.AspectRatio aspectRatio, LedMatrixInfo ledMatrixInfo) {
        LinkedHashMap<Integer, LEDCoordinate> defaultLedMatrix = new LinkedHashMap<>();
        // Store original values before grouping them
        ledMatrixInfo.setBottomRightLedOriginal(ledMatrixInfo.getBottomRightLed());
        ledMatrixInfo.setRightLedOriginal(ledMatrixInfo.getRightLed());
        ledMatrixInfo.setTopLedOriginal(ledMatrixInfo.getTopLed());
        ledMatrixInfo.setLeftLedOriginal(ledMatrixInfo.getLeftLed());
        ledMatrixInfo.setBottomLeftLedOriginal(ledMatrixInfo.getBottomLeftLed());
        ledMatrixInfo.setBottomRowLedOriginal(ledMatrixInfo.getBottomRowLed());
        CommonUtility.groupByCalc(ledMatrixInfo);
        // Group default values
        ledMatrixInfo.setBottomRightLed((int) Math.ceil(ledMatrixInfo.getBottomRightLed() / ledMatrixInfo.getGroupBy()));
        ledMatrixInfo.setRightLed((int) Math.ceil(ledMatrixInfo.getRightLed() / ledMatrixInfo.getGroupBy()));
        ledMatrixInfo.setTopLed((int) Math.ceil(ledMatrixInfo.getTopLed() / ledMatrixInfo.getGroupBy()));
        ledMatrixInfo.setLeftLed((int) Math.ceil(ledMatrixInfo.getLeftLed() / ledMatrixInfo.getGroupBy()));
        ledMatrixInfo.setBottomLeftLed((int) Math.ceil(ledMatrixInfo.getBottomLeftLed() / ledMatrixInfo.getGroupBy()));
        ledMatrixInfo.setBottomRowLed((int) Math.ceil(ledMatrixInfo.getBottomRowLed() / ledMatrixInfo.getGroupBy()));
        // Aspect ratio
        var ledNum = 0;
        if (aspectRatio == Enums.AspectRatio.LETTERBOX) {
            ledMatrixInfo.setLetterboxBorder(ledMatrixInfo.getScreenHeight() / Constants.LETTERBOX_RATIO);
        } else if (aspectRatio == Enums.AspectRatio.PILLARBOX) {
            ledMatrixInfo.setPillarboxBorder(calculateBorders(ledMatrixInfo.getScreenWidth(), ledMatrixInfo.getScreenHeight()));
        }
        ledMatrixInfo.setScreenWidth(ledMatrixInfo.getScreenWidth() - (ledMatrixInfo.getPillarboxBorder() * 2));
        ledMatrixInfo.setScreenHeight(ledMatrixInfo.getScreenHeight() - (ledMatrixInfo.getLetterboxBorder() * 2));
        ledMatrixInfo.setTopBottomAreaHeight((ledMatrixInfo.getScreenHeight() * Integer.parseInt(ledMatrixInfo.getGrabberTopBottom().replace(Constants.PERCENT, ""))) / 100);
        ledMatrixInfo.setSideAreaWidth((ledMatrixInfo.getScreenWidth() * Integer.parseInt(ledMatrixInfo.getGrabberSide().replace(Constants.PERCENT, ""))) / 100);
        ledMatrixInfo.setSplitBottomMargin((ledMatrixInfo.getScreenWidth() * Integer.parseInt(ledMatrixInfo.getSplitBottomRow().replace(Constants.PERCENT, ""))) / 100);
        ledMatrixInfo.setCornerGapTopBottom((ledMatrixInfo.getScreenHeight() * Integer.parseInt(ledMatrixInfo.getGapTypeTopBottom().replace(Constants.PERCENT, ""))) / 100);
        ledMatrixInfo.setCornerGapSide((ledMatrixInfo.getScreenWidth() * Integer.parseInt(ledMatrixInfo.getGapTypeSide().replace(Constants.PERCENT, ""))) / 100);
        if (ledMatrixInfo.getBottomRightLed() > 0 && CommonUtility.isSplitBottomRow(ledMatrixInfo.getSplitBottomRow())) {
            ledMatrixInfo.setBottomLedDistance((((ledMatrixInfo.getScreenWidth() - (ledMatrixInfo.getCornerGapSide() * 2)) - ledMatrixInfo.getSplitBottomMargin()) / 2) / ledMatrixInfo.getBottomRightLed());
        } else if (ledMatrixInfo.getBottomRowLed() > 0 && !CommonUtility.isSplitBottomRow(ledMatrixInfo.getSplitBottomRow())) {
            ledMatrixInfo.setBottomLedDistance((((ledMatrixInfo.getScreenWidth() - (ledMatrixInfo.getCornerGapSide() * 2)) - ledMatrixInfo.getSplitBottomMargin())) / ledMatrixInfo.getBottomRowLed());
        }
        if (CommonUtility.isSplitBottomRow(ledMatrixInfo.getSplitBottomRow())) {
            ledNum = bottomRightLed(defaultLedMatrix, ledMatrixInfo, ledNum);
        } else {
            ledNum = bottomLed(defaultLedMatrix, ledMatrixInfo, ledNum);
        }
        ledNum = rightLed(defaultLedMatrix, ledMatrixInfo, ledNum);
        ledNum = topLed(defaultLedMatrix, ledMatrixInfo, ledNum);
        ledNum = leftLed(defaultLedMatrix, ledMatrixInfo, ledNum);
        bottomLeft(defaultLedMatrix, ledMatrixInfo, ledNum);
        return defaultLedMatrix;
    }

}
