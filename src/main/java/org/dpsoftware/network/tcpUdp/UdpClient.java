/*
  UdpClient.java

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
package org.dpsoftware.network.tcpUdp;

import lombok.extern.slf4j.Slf4j;
import org.dpsoftware.LEDCoordinate;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.audio.AudioSingleton;
import org.dpsoftware.config.Constants;
import org.dpsoftware.grabber.GrabberSingleton;
import org.dpsoftware.network.NetworkSingleton;
import org.dpsoftware.utilities.CommonUtility;

import java.awt.*;
import java.io.IOException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * UDP Client to manage UDP wireless stream, this is an alternative to MQTT stream
 */
@Slf4j
public class UdpClient {

    private static final String GROUP_PREFIX = "DPsoftwareGRP,";
    public final DatagramSocket socket;
    final int UDP_PORT = Constants.UDP_PORT;
    private final InetAddress address;

    /**
     * Sequence number for this socket's outgoing frames. Each nonempty frame advances
     * it modulo 256. Its map and all of its chunks carry the same value.
     */
    private int frameNum = 0;

    /**
     * Opens a UDP socket for LED streaming and requests a send buffer sized for a burst of frame chunks.
     *
     * @param deviceIP address or host name of the Glow Worm device
     * @throws SocketException if the socket cannot be opened or configured
     * @throws UnknownHostException if the device address cannot be resolved
     */
    public UdpClient(String deviceIP) throws SocketException, UnknownHostException {
        address = InetAddress.getByName(deviceIP);
        // Each datagram carries its destination, so the OS can select the source for that route.
        socket = new DatagramSocket();
        log.info("UDP stream socket using OS-selected interface for targetIp={}", address.getHostAddress());
        socket.setSendBufferSize(Constants.UDP_SEND_BUFFER_SIZE);
        setTrafficClass();
    }

    /**
     * UDP priority is really important for latency.
     * Linux firewalls may block "unusual" priority classes
     * |------------------------------ |----------|-----------|------------------|------------------|
     * | QoS Class                     | DSCP Dec | DSCP Hex  | TrafficClass Dec | TrafficClass Hex |
     * |------------------------------ |----------|-----------|------------------|------------------|
     * | Network Control              | 56       | 0x38      | 224              | 0xE0             |
     * | Internetwork Control         | 48       | 0x30      | 192              | 0xC0             |
     * | Expedited Forwarding (EF)    | 46       | 0x2E      | 184              | 0xB8             |
     * | Voice, less than 10ms        | 40       | 0x28      | 160              | 0xA0             |
     * | Video, less than 100ms       | 32       | 0x20      | 128              | 0x80             |
     * | Assured Forwarding Class 4   | 34       | 0x22      | 136              | 0x88             |
     * | Assured Forwarding Class 3   | 26       | 0x1A      | 104              | 0x68             |
     * | Assured Forwarding Class 2   | 18       | 0x12      | 72               | 0x48             |
     * | Critical Applications        | 24       | 0x18      | 96               | 0x60             |
     * | Assured Forwarding Class 1   | 10       | 0x0A      | 40               | 0x28             |
     * | Excellent Effort             | 16       | 0x10      | 64               | 0x40             |
     * | Background                   | 8        | 0x08      | 32               | 0x20             |
     */
    private void setTrafficClass() {
        try {
            if (MainSingleton.getInstance().config.getUdpTrafficClass() != 0) {
                socket.setTrafficClass(MainSingleton.getInstance().config.getUdpTrafficClass());
            }
        } catch (SocketException e) {
            log.warn("Cannot set UDP traffic class {}, (not supported on this OS/NIC): {}", MainSingleton.getInstance().config.getUdpTrafficClass(), e.getMessage());
        }
    }

    /**
     * Packs a color for the UDP protocol. Forcing an opaque alpha byte keeps the
     * signed decimal representation within nine characters.
     *
     * @param color source color
     * @return the packed RGB value with an opaque alpha byte
     */
    private static int wireRgb(Color color) {
        return color.getRGB() | 0xFF000000;
    }

    /**
     * Populate RLE map data in NetworkSingleton so the canvas overlay can render it.
     * Logging is gated by LUCIFERIN_LOSSLESS_COMPRESSION_LOG; data population always happens.
     *
     * @param rleMap               array of rle gropup
     * @param ledMatrixWithLeaders array of leaders
     * @param length               total number of LEDs in the strip
     */
    private static void printRleMapForDebug(String rleMap, LinkedHashMap<Integer, LEDCoordinate> ledMatrixWithLeaders, int length) {
        // Log only if the lossless compression log flag is enabled
        if (!GrabberSingleton.getInstance().isLosslessCompressionLog()) {
            return;
        }
        String[] parts = rleMap.split(",", 4);
        if (parts.length != 4) {
            return;
        }
        // Group details
        String rleInline = parts[3]; // "7x2,1x3,42x2,1x3,7x2"
        if (NetworkSingleton.getInstance().getRleMapInUse().contentEquals(rleInline)) {
            return;
        }
        NetworkSingleton.getInstance().setRleMapInUse(rleInline);
        String[] entries = rleInline.split(",");
        int total = entries.length;
        StringBuilder groups = new StringBuilder();
        for (int i = 0; i < total; i++) {
            groups.append("[")
                    .append(entries[i])
                    .append("]");
            if (i < total - 1) {
                groups.append(",");
            }
        }
        // Always populate visual RLE map for canvas overlay
        NetworkSingleton.printVisualRleMap(ledMatrixWithLeaders, groups, length);
        String formatted = "UDP RLE Entries Array [Total: " +
                total +
                "] -> " +
                groups;
        log.trace(formatted);
    }

    /**
     * Sends one datagram. UTF-8 keeps every ASCII field in the LED protocol
     * at one byte per character, independent of the platform default charset.
     *
     * @param msg complete wire payload without a trailing NUL
     */
    public void sendUdpStream(String msg) {
        byte[] buf = msg.getBytes(StandardCharsets.UTF_8);
        DatagramPacket packet = new DatagramPacket(buf, buf.length, address, UDP_PORT);
        try {
            socket.send(packet);
        } catch (IOException e) {
            socket.close();
            log.error(e.getMessage());
        }
    }

    /**
     * Sends one LED frame as UDP color chunks. The receiver gets the RLE map
     * in the first chunk when it fits, or in a separate datagram before the chunks.
     * A map that cannot describe the frame within the firmware's limits is replaced
     * by size-one groups so every physical LED gets its own color.
     *
     * @param leds one color per physical LED, in strip order
     */
    public void manageStream(Color[] leds) {
        if (leds.length == 0) return;
        // Advance frame sequence counter (wraps 0-255)
        frameNum = (frameNum + 1) & 0xFF;
        // Create new RLE leaders (grouping + RLE entries are computed once inside builtRleLeaders)
        NetworkSingleton.RleLeadersResult rleLeadersResult = NetworkSingleton.builtRleLeaders(leds);
        LinkedHashMap<Integer, LEDCoordinate> ledMatrixWithLeaders = rleLeadersResult.ledMatrix();
        List<int[]> entries = rleLeadersResult.rleEntries();
        String rleMap = buildRleGroupMap(leds.length, entries);
        int expectedColors = 0;
        for (int[] entry : entries) expectedColors += entry[0];
        List<Color> leaderColors = new ArrayList<>(expectedColors);
        // Static grouping may describe the primary strip while sending to a satellite.
        if (ledMatrixWithLeaders != null && ledMatrixWithLeaders.size() == leds.length) {
            int ledIndex = 0;
            for (LEDCoordinate coord : ledMatrixWithLeaders.values()) {
                if (!coord.isGroupedLed()) leaderColors.add(leds[ledIndex]);
                ledIndex++;
            }
        }
        // Splitting a static group larger than 255 can require more colors than
        // there are leaders. A separate map must also fit, including ",255".
        Color[] compressedLeds;
        if (leaderColors.isEmpty() || leaderColors.size() != expectedColors
                || entries.size() > Constants.UDP_MAX_RLE_ENTRIES || rleMap.length() + 4 > Constants.UDP_MAX_BUFFER_SIZE) {
            var uncompressed = NetworkSingleton.allLeaders(leds.length);
            ledMatrixWithLeaders = uncompressed.ledMatrix();
            rleMap = buildRleGroupMap(leds.length, uncompressed.rleEntries());
            compressedLeds = leds;
        } else {
            compressedLeds = leaderColors.toArray(new Color[0]);
        }
        printRleMapForDebug(rleMap, ledMatrixWithLeaders, leds.length);
        sendChunks(leds.length, compressedLeds, rleMap, frameNum);
    }

    /**
     * Encodes each color once. All wire fields are ASCII, so the exact length
     * of chunk zero determines whether its map fits the firmware buffer.
     * Keep the fixed color count per chunk even when the map needs its own
     * datagram, since older receivers calculate offsets from the chunk number.
     *
     * @param physical number of LEDs after expansion
     * @param colors   one color per RLE group, in strip order
     * @param rleMap   validated standalone map without its sequence suffix
     * @param sequence shared frame number for the map and all color packets
     */
    private void sendChunks(int physical, Color[] colors, String rleMap, int sequence) {
        int brightness = AudioSingleton.getInstance().AUDIO_BRIGHTNESS;
        if (brightness == 255) brightness = CommonUtility.getNightBrightness();
        int chunkTotal = Math.ceilDiv(colors.length, Constants.UDP_CHUNK_SIZE);
        StringBuilder packet = new StringBuilder(Constants.UDP_MAX_BUFFER_SIZE);
        boolean inline = true;
        for (int chunkNum = 0; chunkNum < chunkTotal; chunkNum++) {
            packet.setLength(0);
            packet.append("DPsoftware,").append(physical).append(',').append(brightness)
                    .append(',').append(chunkTotal).append(',').append(chunkNum).append(',').append(sequence)
                    .append(',').append(inline ? '1' : '0');
            int headerEnd = packet.length();
            int start = chunkNum * Constants.UDP_CHUNK_SIZE;
            int end = Math.min(start + Constants.UDP_CHUNK_SIZE, colors.length);
            for (int i = start; i < end; i++) packet.append(',').append(wireRgb(colors[i]));
            if (chunkNum == 0) {
                // Include the comma before the entry count, omitting the standalone prefix and LED count.
                int mapStart = rleMap.indexOf(',', GROUP_PREFIX.length());
                inline = packet.length() + rleMap.length() - mapStart <= Constants.UDP_MAX_BUFFER_SIZE;
                if (inline) {
                    packet.insert(headerEnd, rleMap, mapStart, rleMap.length());
                } else {
                    packet.setCharAt(headerEnd - 1, '0');
                    sendUdpStream(rleMap + "," + sequence);
                    if (Constants.UDP_MICROCONTROLLER_REST_TIME > 0) {
                        CommonUtility.sleepMilliseconds(Constants.UDP_MICROCONTROLLER_REST_TIME);
                    }
                }
            }
            sendUdpStream(packet.toString());
            if (Constants.UDP_MICROCONTROLLER_REST_TIME > 0) {
                CommonUtility.sleepMilliseconds(Constants.UDP_MICROCONTROLLER_REST_TIME);
            }
        }
    }

    /**
     * Close stream
     */
    public void close() {
        socket.close();
    }

    /**
     * Formats precomputed RLE entries for the UDP receiver. The result starts with
     * {@code DPsoftwareGRP,<numLedsPhysical>,<numRleEntries>} followed by
     * comma-separated {@code countxsize} pairs. The caller appends the frame sequence
     * when sending the map as a separate datagram.
     *
     * @param numLedsPhysical total number of physical LEDs
     * @param rleEntries      pairs of consecutive group count and group size
     * @return the map before the frame sequence, or an empty string for a null or empty list
     */
    public String buildRleGroupMap(int numLedsPhysical, List<int[]> rleEntries) {
        if (rleEntries == null || rleEntries.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(GROUP_PREFIX);
        sb.append(numLedsPhysical).append(",");
        sb.append(rleEntries.size()).append(",");
        for (int j = 0; j < rleEntries.size(); j++) {
            sb.append(rleEntries.get(j)[0]).append("x").append(rleEntries.get(j)[1]);
            if (j < rleEntries.size() - 1) sb.append(",");
        }
        return sb.toString();
    }

}
