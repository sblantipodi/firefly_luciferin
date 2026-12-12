/*
  NetworkSingleton.java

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
package org.dpsoftware.network;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.dpsoftware.LEDCoordinate;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.config.Configuration;
import org.dpsoftware.config.Enums;
import org.dpsoftware.config.LocalizedEnum;
import org.dpsoftware.grabber.GrabberSingleton;
import org.dpsoftware.utilities.CommonUtility;

import java.awt.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Network singleton used to share common data
 */
@Slf4j
@Getter
@Setter
@NoArgsConstructor
public class NetworkSingleton {

    @Getter
    private final static NetworkSingleton instance;

    static {
        instance = new NetworkSingleton();
    }

    public boolean udpBroadcastReceiverRunning = false;
    public MessageClient msgClient;
    public boolean closeServer = false;
    public int totalLedNum = MainSingleton.getInstance().ledNumber;
    public MessageServer messageServer;
    public String rleMapInUse = "";

    /**
     * Cached RLE debug data, populated by {@link #printVisualRleMap} so that the test canvas can render it live.
     */
    public static String lastRleEntries = "";
    public static String lastRleVisualBar = "";
    public static int lastRleLedCount = 0;
    public static int lastRleGroupsSum = 0;
    public static int lastRleGroupCount = 0;
    public static int lastRleLeaderCount = 0;
    public static Color[] lastRleLedsColors = null;

    // Publish the flags and their encoded layout together. The cache holds
    // one layout only, with no colors, frame history or configuration references.
    private static volatile StaticGroups lastStaticGroups;

    /**
     * Builds a fallback RLE map with one color per physical LED. Each group has
     * size one, and each map entry covers up to 255 consecutive groups to fit
     * the firmware's one-byte count field.
     *
     * @param totalLeds total number of physical LEDs
     * @return pairs of group count and size one, or an empty list for a nonpositive LED count
     */
    public static List<int[]> buildAllLeadersRleEntries(int totalLeds) {
        List<int[]> rle = new ArrayList<>();
        int remaining = totalLeds;
        while (remaining > 255) {
            rle.add(new int[]{255, 1});
            remaining -= 255;
        }
        if (remaining > 0) {
            rle.add(new int[]{remaining, 1});
        }
        return rle;
    }

    /**
     * Orders the zoned list based on the zones and monitor numbers.
     * This method will reorder the colors according to the zones and monitor numbers.
     *
     * @param zonedList   List of ZonedLedCoordinate objects containing zone and color information.
     * @param config2     Configuration for the second monitor (central).
     * @param orderedList List to store the ordered colors.
     */
    private static void orderZonedList(List<ZonedLedCoordinate> zonedList, Configuration config2, List<Color> orderedList) {
        // Find elements with zone TOP and monitorNumber 1, 2, 3
        List<Integer> topIndices = new ArrayList<>();
        List<ZonedLedCoordinate> topElements = new ArrayList<>();
        for (int idx = 0; idx < zonedList.size(); idx++) {
            ZonedLedCoordinate z = zonedList.get(idx);
            if (z.getZone() == Enums.PossibleZones.TOP) {
                topIndices.add(idx);
                topElements.add(z);
            }
        }
        // Order the elements in topElements by monitorNumber
        topElements.sort(Comparator.comparingInt(ZonedLedCoordinate::getMonitorNumber));
        // Put the ordered elements back into the original list at the same indices
        for (int idx = 0; idx < topIndices.size(); idx++) {
            zonedList.set(topIndices.get(idx), topElements.get(idx));
        }
        // Used when not splitting bottom rows, no need to split bottom rows on a dual monitor setup.
        // Triple monitor can split bottom rows on the central monitor only.
        if (MainSingleton.getInstance().config.getMultiMonitor() == 2
                || (MainSingleton.getInstance().config.getMultiMonitor() == 3 && !CommonUtility.isSplitBottomRow(config2.getSplitBottomMargin()))) {
            for (Enums.PossibleZones zone : Enums.PossibleZones.values()) {
                zonedList.forEach(zonedItem -> {
                    if (zonedItem.getZone() == zone) {
                        orderedList.add(zonedItem.getColor());
                    }
                });
            }
        } else {
            manageBottomRowSplit(zonedList, orderedList);
        }
    }

    /**
     * Manage the split of the bottom row for the zoned list.
     * This method orders the colors based on the zones and monitor numbers.
     *
     * @param zonedList   List of ZonedLedCoordinate objects containing zone and color information.
     * @param orderedList List to store the ordered colors.
     */
    private static void manageBottomRowSplit(List<ZonedLedCoordinate> zonedList, List<Color> orderedList) {
        zonedList.forEach(zonedItem -> {
            if (zonedItem.getZone() == Enums.PossibleZones.BOTTOM_RIGHT && zonedItem.getMonitorNumber() == 2) {
                orderedList.add(zonedItem.getColor());
            }
        });
        zonedList.forEach(zonedItem -> {
            if ((zonedItem.getZone() == Enums.PossibleZones.BOTTOM || zonedItem.getZone() == Enums.PossibleZones.BOTTOM_RIGHT)
                    && zonedItem.getMonitorNumber() == 1) {
                orderedList.add(zonedItem.getColor());
            }
        });
        zonedList.forEach(zonedItem -> {
            if (zonedItem.getZone() == Enums.PossibleZones.RIGHT && zonedItem.getMonitorNumber() == 1) {
                orderedList.add(zonedItem.getColor());
            }
        });
        zonedList.forEach(zonedItem -> {
            if (zonedItem.getZone() == Enums.PossibleZones.TOP && zonedItem.getMonitorNumber() == 1) {
                orderedList.add(zonedItem.getColor());
            }
        });
        zonedList.forEach(zonedItem -> {
            if (zonedItem.getZone() == Enums.PossibleZones.TOP && zonedItem.getMonitorNumber() == 2) {
                orderedList.add(zonedItem.getColor());
            }
        });
        zonedList.forEach(zonedItem -> {
            if (zonedItem.getZone() == Enums.PossibleZones.TOP && zonedItem.getMonitorNumber() == 3) {
                orderedList.add(zonedItem.getColor());
            }
        });
        zonedList.forEach(zonedItem -> {
            if (zonedItem.getZone() == Enums.PossibleZones.LEFT && zonedItem.getMonitorNumber() == 3) {
                orderedList.add(zonedItem.getColor());
            }
        });
        zonedList.forEach(zonedItem -> {
            if ((zonedItem.getZone() == Enums.PossibleZones.BOTTOM || zonedItem.getZone() == Enums.PossibleZones.BOTTOM_LEFT)
                    && zonedItem.getMonitorNumber() == 3) {
                orderedList.add(zonedItem.getColor());
            }
        });
        zonedList.forEach(zonedItem -> {
            if (zonedItem.getZone() == Enums.PossibleZones.BOTTOM_LEFT && zonedItem.getMonitorNumber() == 2) {
                orderedList.add(zonedItem.getColor());
            }
        });
    }

    /**
     * Pads a group size that exceeds the single-byte (255) limit imposed by the firmware protocol,
     * splitting it into multiple RLE entries sharing the same count.
     *
     * @param rle   the list of RLE entries being built, each entry is {count, size}
     * @param count how many consecutive groups share the given size
     * @param size  the LED group size shared by "count" consecutive groups
     */
    static void rleBytePadding(List<int[]> rle, int count, int size) {
        while (size > 255) {
            rle.add(new int[]{count, 255});
            size -= 255;
        }
        if (size > 0) {
            rle.add(new int[]{count, size});
        }
    }

    /**
     * Check if the multi screen single device LED stream must be reordered.
     * Reordering is needed when at least one monitor does not have a full strip around all its sides.
     *
     * @return true if LED data must be reordered before sending it to the device
     */
    public boolean isLedOrderRequired() {
        if (messageServer == null || !CommonUtility.isSingleDeviceMultiScreen()) {
            return false;
        }
        if (messageServer.getMonitorConfig1() == null || messageServer.getMonitorConfig2() == null
                || (MainSingleton.getInstance().config.getMultiMonitor() == 3 && messageServer.getMonitorConfig3() == null)) {
            return false;
        }
        if (MainSingleton.getInstance().config.getMultiMonitor() == 3) {
            return messageServer.getMonitorConfig1().getLeftLed() == 0
                    && messageServer.getMonitorConfig2().getLeftLed() == 0
                    && messageServer.getMonitorConfig2().getRightLed() == 0
                    && messageServer.getMonitorConfig3().getRightLed() == 0;
        }
        if (MainSingleton.getInstance().config.getMultiMonitor() == 2) {
            return messageServer.getMonitorConfig1().getLeftLed() == 0
                    && messageServer.getMonitorConfig2().getRightLed() == 0;
        }
        return false;
    }

    /**
     * Computes RLE-encoded group entries from an LED matrix annotated with leader/follower flags.
     * This is the single source of truth for RLE grouping: {@link #builtRleLeaders} uses it to
     * decide whether RLE compression is worth it, and the caller reuses the same result to build
     * the wire payload (see {@link org.dpsoftware.network.tcpUdp.UdpClient#buildRleGroupMap}), so
     * the grouping/encoding pass never runs twice for the same matrix.
     * Example: [3x3],[1x8],[6x3] -> take the first 3 colors and expand each to 3 LEDs, then take 1 color and expand it to 8 LEDs,
     * then take the last 6 colors and expand each to 3 LEDs
     *
     * @param ledMatrix LED matrix annotated with leader/follower flags
     * @return list of RLE entries, each one is {count, size}
     */
    public static List<int[]> computeRleEntries(LinkedHashMap<Integer, LEDCoordinate> ledMatrix) {
        if (ledMatrix == null || ledMatrix.isEmpty()) {
            return new ArrayList<>();
        }
        // build flat groupSize array (one entry per leader)
        List<Integer> groupSizes = new ArrayList<>();
        int currentGroupSize = 0;
        for (LEDCoordinate led : ledMatrix.values()) {
            if (!led.isGroupedLed()) {
                if (currentGroupSize > 0) {
                    groupSizes.add(currentGroupSize);
                }
                currentGroupSize = 1;
            } else {
                currentGroupSize++;
            }
        }
        if (currentGroupSize > 0) {
            groupSizes.add(currentGroupSize);
        }
        // RLE encode the flat array
        List<int[]> rle = new ArrayList<>();
        int i = 0;
        while (i < groupSizes.size()) {
            int size = groupSizes.get(i);
            int count = 0;
            while (i < groupSizes.size() && groupSizes.get(i) == size) {
                count++;
                i++;
                if (count == 255) {
                    rleBytePadding(rle, count, size);
                    count = 0;
                }
            }
            if (count > 0) {
                rleBytePadding(rle, count, size);
            }
        }
        return rle;
    }

    /**
     * Maps static group boundaries from capture order to the colors already
     * arranged by Firefly for the physical strip. A follower at index i shares
     * its color with i - 1. Reversing the strip moves that boundary to n - i,
     * one position beyond the reversed pixel. The starting offset then rotates
     * the boundaries left. Position zero always starts a group, so a group
     * crossing the strip ends contributes one color at each end.
     *
     * @param config source of the capture matrix, orientation and starting offset
     * @param leds colors in transmission order, shared by USB and UDP
     * @return physical leader flags and their RLE entries, shared as read-only data
     */
    private static RleLeadersResult staticGroups(Configuration config, Color[] leds) {
        var matrix = config.getLedMatrix() == null || config.getDefaultLedMatrix() == null
                ? null : config.getLedMatrixInUse(config.getDefaultLedMatrix());
        int count = leds.length;
        boolean[] followers = new boolean[count];
        // A different-sized satellite has no matching capture layout. With
        // every flag clear the receiver gets one color per physical LED.
        if (count == 0 || matrix == null || matrix.size() != count || matrix.firstEntry().getValue().isGroupedLed()) {
            return staticLayout(followers);
        }
        boolean clockwise = Enums.Orientation.CLOCKWISE.getBaseI18n().equalsIgnoreCase(config.getOrientation());
        int offset = Math.floorMod(config.getLedStartOffset(), count);
        int position = offset == 0 ? 0 : count - offset;
        for (LEDCoordinate led : matrix.values()) {
            // Satellite resampling can change colors even at the same strip length.
            // Never merge different RGB values or merge across a configured boundary.
            followers[position] = position != 0 && led.isGroupedLed()
                    && ((leds[position].getRGB() ^ leds[position - 1].getRGB()) & 0xFFFFFF) == 0;
            if (clockwise) {
                if (--position < 0) position = count - 1;
            } else if (++position == count) {
                position = 0;
            }
        }
        return staticLayout(followers);
    }

    /**
     * Reuses the last static layout only if every physical boundary still
     * matches. Checking the flags also detects edits made in place to the
     * capture matrix. Both transports always read colors from the current frame.
     *
     * @param followers new strip-order flags, owned by this method after the call
     * @return the shared layout, with no reference to frame colors
     */
    private static RleLeadersResult staticLayout(boolean[] followers) {
        StaticGroups cached = lastStaticGroups;
        if (cached != null && Arrays.equals(cached.followers(), followers)) return cached.layout();
        int count = followers.length;
        var physical = LinkedHashMap.<Integer, LEDCoordinate>newLinkedHashMap(count);
        for (int i = 0; i < count; ++i) {
            var coordinate = new LEDCoordinate();
            coordinate.setGroupedLed(followers[i]);
            physical.put(i + 1, coordinate);
        }
        var layout = new RleLeadersResult(physical, computeRleEntries(physical));
        lastStaticGroups = new StaticGroups(followers, layout);
        return layout;
    }

    /**
     * Selects the LED grouping and computes its RLE entries. Dynamic compression
     * groups consecutive equal colors and falls back to one color per LED when
     * the estimated encoded size exceeds the original color data. With dynamic
     * compression disabled, the configured groups follow the strip orientation
     * and offset. The input colors are already in that order and are never moved here.
     * Callers should verify that the map fits their transport and matches the frame.
     *
     * @param leds one color per physical LED, in strip order
     * @return the selected LED matrix and its precomputed RLE entries
     */
    @SuppressWarnings("all")
    public static RleLeadersResult builtRleLeaders(Color[] leds) {
        Configuration config = MainSingleton.getInstance().config;
        if (GrabberSingleton.getInstance().isLosslessCompressionLog()) {
            lastRleLedsColors = leds.clone();
        }
        if (!config.isUseLosslessCompression()) {
            return staticGroups(config, leds);
        }
        // Apply the dynamic color based grouping logic on the cloned matrix
        Color tmpC = null;
        LinkedHashMap<Integer, LEDCoordinate> clonedMatrix = new LinkedHashMap<>();
        int consecutiveFollowers = 0;
        int totalLeadersCounted = 0;
        for (int i = 0; i < leds.length; i++) {
            LEDCoordinate coord = new LEDCoordinate();
            if (coord != null) { // Safe check in case the leds array is longer than the matrix
                // If it's the very first LED or if its color is different from the previous one
                if (consecutiveFollowers == 254 || tmpC == null || leds[i].getRGB() != tmpC.getRGB()) {
                    // This LED becomes the new group leader
                    tmpC = leds[i];
                    coord.setGroupedLed(false); // It is not grouped, it's the leader
                    consecutiveFollowers = 0;
                    totalLeadersCounted++;
                } else {
                    // The color is IDENTICAL to the previous one, so it joins the current group
                    coord.setGroupedLed(true); // It is grouped (follower)
                    consecutiveFollowers++;
                }
            }
            if (i == 0) {
                coord.setGroupedLed(false);
                consecutiveFollowers = 0;
            }
            clonedMatrix.put(i + 1, coord);
        }
        // Compute the RLE entries ONCE here: this same result is returned to the caller and must be
        // reused to build the wire payload, the grouping/encoding pass must never run a second time.
        List<int[]> rleEntries = computeRleEntries(clonedMatrix);
        // If leaders + RLE map entries overhead exceeds the physical LED count, RLE compression costs
        // more than it saves: disable it by making every LED a leader (uncompressed, always correct).
        boolean wirelessStream = MainSingleton.getInstance().config.isWirelessStream();
        // we assume 9 byte for 1 led on UDP, 3 byte for Serial
        int ledTot = leds.length * (wirelessStream ? 9 : 3);
        int leadersTot = totalLeadersCounted * (wirelessStream ? 9 : 3);
        int rleEntriesTot = rleEntries.size() * (wirelessStream ? 4 : 2); // rle map is a string when using UDP
        if ((leadersTot + rleEntriesTot) > ledTot) {
            return allLeaders(leds.length);
        }
        // Return the duplicated and modified map together with its already-computed RLE entries
        return new RleLeadersResult(clonedMatrix, rleEntries);
    }

    /**
     * Builds the fallback matrix and RLE map in which each physical LED is its
     * own group leader. This preserves the frame's colors when a grouped map
     * exceeds the receiver's limits or does not match the strip.
     *
     * @param ledCount number of physical LEDs in the frame
     * @return a one-based LED matrix and the matching size-one RLE entries
     */
    public static RleLeadersResult allLeaders(int ledCount) {
        LinkedHashMap<Integer, LEDCoordinate> matrix = new LinkedHashMap<>();
        for (int i = 1; i <= ledCount; i++) {
            LEDCoordinate coord = new LEDCoordinate();
            coord.setGroupedLed(false);
            matrix.put(i, coord);
        }
        return new RleLeadersResult(matrix, buildAllLeadersRleEntries(ledCount));
    }

    private record StaticGroups(boolean[] followers, RleLeadersResult layout) {
    }

    /**
     * Orders the array of colors based on the zoned LED coordinates.
     * This method will reorder the colors according to the zones and monitor numbers.
     *
     * @param colorArray Array of Color objects to be ordered. Anticlockwise order by default, reverse happens before sending.
     */
    public void orderArray(Color[] colorArray) {
        Configuration config1 = NetworkSingleton.getInstance().messageServer.getMonitorConfig1();
        Configuration config2 = NetworkSingleton.getInstance().messageServer.getMonitorConfig2();
        Configuration config3 = NetworkSingleton.getInstance().messageServer.getMonitorConfig3();
        List<ZonedLedCoordinate> zonedList = new ArrayList<>();
        List<ZonedLedCoordinate> zonedList1 = new ArrayList<>();
        List<ZonedLedCoordinate> zonedList2 = new ArrayList<>();
        List<ZonedLedCoordinate> zonedList3 = new ArrayList<>();
        List<Color> orderedList = new ArrayList<>();
        AtomicInteger i = new AtomicInteger();
        config1.getLedMatrix().get(Enums.AspectRatio.FULLSCREEN.getBaseI18n()).forEach((_, value) -> {
            if (CommonUtility.isCommonZone(value.getZone())) {
                zonedList1.add(new ZonedLedCoordinate(1, LocalizedEnum.fromBaseStr(Enums.PossibleZones.class, value.getZone()), colorArray[i.getAndIncrement()]));
            }
        });
        config2.getLedMatrix().get(Enums.AspectRatio.FULLSCREEN.getBaseI18n()).forEach((_, value) -> {
            if (CommonUtility.isCommonZone(value.getZone())) {
                zonedList2.add(new ZonedLedCoordinate(2, LocalizedEnum.fromBaseStr(Enums.PossibleZones.class, value.getZone()), colorArray[i.getAndIncrement()]));
            }
        });
        if (MainSingleton.getInstance().config.getMultiMonitor() == 3) {
            config3.getLedMatrix().get(Enums.AspectRatio.FULLSCREEN.getBaseI18n()).forEach((_, value) -> {
                if (CommonUtility.isCommonZone(value.getZone())) {
                    zonedList3.add(new ZonedLedCoordinate(3, LocalizedEnum.fromBaseStr(Enums.PossibleZones.class, value.getZone()), colorArray[i.getAndIncrement()]));
                }
            });
            zonedList.addAll(zonedList3);
        }
        zonedList.addAll(zonedList2);
        zonedList.addAll(zonedList1);
        orderZonedList(zonedList, config2, orderedList);
        if (orderedList.size() != colorArray.length) {
            log.debug("Custom ordering produced {} colors for {} LEDs; keeping the original order", orderedList.size(), colorArray.length);
            return;
        }
        orderedList.toArray(colorArray);
    }

    /**
     * Read-only layout of the physical LED strip. Static layouts can be reused
     * across frames, so callers must leave the matrix, flags and entries unchanged.
     * Callers (e.g. {@link org.dpsoftware.network.tcpUdp.UdpClient})
     * must reuse {@link #rleEntries()} to build the wire payload instead of recomputing the grouping,
     * since the grouping/RLE-encoding pass already ran once inside {@link #builtRleLeaders}.
     *
     * @param ledMatrix  LED matrix annotated with leader/follower flags
     * @param rleEntries pre-computed RLE entries, each one is {count, size}
     */
    public record RleLeadersResult(LinkedHashMap<Integer, LEDCoordinate> ledMatrix, List<int[]> rleEntries) {
    }

    /**
     * Print RLE maps for debugging purposes, only if debug logging is enabled and the RLE map has changed since the last print to avoid log flooding.
     *
     * @param ledMatrixWithLeaders array of leaders
     * @param groups               string builder containing the RLE groups
     * @param length               total number of LEDs in the strip
     */
    public static void printVisualRleMap(LinkedHashMap<Integer, LEDCoordinate> ledMatrixWithLeaders, StringBuilder groups, int length) {
        StringBuilder visual = new StringBuilder();
        int leadersCount = 0;
        for (LEDCoordinate coord : ledMatrixWithLeaders.values()) {
            if (!coord.isGroupedLed()) {
                leadersCount++;
                visual.append("█");
            } else {
                visual.append("░");
            }
        }
        String rleVisualBar = visual.toString(); // snapshot before StringBuilder is reused below
        int groupsSum = 0;
        Pattern pattern = Pattern.compile("(\\d+)x(\\d+)");
        Matcher matcher = pattern.matcher(groups);
        while (matcher.find()) {
            int qty = Integer.parseInt(matcher.group(1));
            int val = Integer.parseInt(matcher.group(2));
            groupsSum += (qty * val);
        }
        if (GrabberSingleton.getInstance().isLosslessCompressionLog()) {
            log.trace(visual.toString());
            visual = new StringBuilder();
            visual.append("[")
                    .append("LEDs: ")
                    .append(length)
                    .append(", Total sum of groups: ")
                    .append(groupsSum)
                    .append(", Group by: ")
                    .append(MainSingleton.getInstance().config.getGroupBy())
                    .append(", Leaders: ")
                    .append(leadersCount)
                    .append("]");
            log.trace(visual.toString());
        }

        lastRleEntries = getInstance().getRleMapInUse();
        lastRleVisualBar = rleVisualBar;
        lastRleLedCount = length;
        lastRleGroupsSum = groupsSum;
        String groupsString = groups.toString();
        lastRleGroupCount = groupsString.isEmpty() ? 0 : groupsString.split(",").length;
        lastRleLeaderCount = leadersCount;
    }

}
