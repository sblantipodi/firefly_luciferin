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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * UDP Client to manage UDP wireless stream, this is an alternative to MQTT stream
 */
@Slf4j
public class UdpClient {

    public final DatagramSocket socket;
    final int UDP_PORT = Constants.UDP_PORT;
    private final InetAddress address;

    /**
     * Rolling frame sequence counter (0-255). Incremented for every new captured frame.
     * The firmware uses this to detect when chunks belong to different frames,
     * allowing safe rejection of orphaned chunks without relying on a timing threshold.
     */
    private int frameNum = 0;

    /**
     * UDP constructor for the socket
     *
     * @param deviceIP device IP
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
     * Send message
     *
     * @param msg to send
     */
    public void sendUdpStream(String msg) {
        byte[] buf = msg.getBytes();
        DatagramPacket packet = new DatagramPacket(buf, buf.length, address, UDP_PORT);
        try {
            socket.send(packet);
        } catch (IOException e) {
            socket.close();
            log.error(e.getMessage());
        }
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

    // Only RGB is transmitted. Opaque ARGB keeps each signed decimal color
    // within nine characters, even for inputs with an alpha channel.
    private static int wireRgb(Color color) {
        return color.getRGB() | 0xFF000000;
    }

    /**
     * Organize led data and send it via UDP stream
     *
     * @param leds array containing color information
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
        String[] rleparts = rleMap.split(",", 4);
        String rleInline = rleparts[2] + "," + rleparts[3]; // "numEntries,c1xs1,..."
        int numLedsPhysical = leds.length;
        int chunkTotal = (int) Math.ceil((double) compressedLeds.length / Constants.UDP_CHUNK_SIZE);
        // How big is first chunk with and inline RLE map?
        Color[] firstChunk = Arrays.copyOfRange(compressedLeds, 0, Math.min(Constants.UDP_CHUNK_SIZE, compressedLeds.length));
        int colorsLen = 0;
        for (Color c : firstChunk) colorsLen += String.valueOf(wireRgb(c)).length() + 1;
        int headerLen = 40; // header length estimation with a 40 bytes
        int inlineChunk0Size = headerLen + rleInline.length() + colorsLen;
        boolean rleInlineFits = inlineChunk0Size <= Constants.SAFE_PACKET_SIZE;
        if (!rleInlineFits) {
            // This is too big send a separate RLE map
            sendUdpStream("DPsoftwareGRP," + rleparts[1] + "," + rleInline + "," + frameNum);
            if (Constants.UDP_MICROCONTROLLER_REST_TIME > 0) {
                CommonUtility.sleepMilliseconds(Constants.UDP_MICROCONTROLLER_REST_TIME);
            }
        }
        for (int chunkNum = 0; chunkNum < chunkTotal; chunkNum++) {
            StringBuilder sb = new StringBuilder();
            sb.append("DPsoftware").append(",");
            sb.append(numLedsPhysical).append(",");
            sb.append((AudioSingleton.getInstance().AUDIO_BRIGHTNESS == 255 ? CommonUtility.getNightBrightness() : AudioSingleton.getInstance().AUDIO_BRIGHTNESS)).append(",");
            sb.append(chunkTotal).append(",");
            sb.append(chunkNum).append(",");
            sb.append(frameNum).append(",");
            sb.append(rleInlineFits ? "1" : "0").append(","); // flag: 1=RLE inline in chunk0, 0=separate packet GRP
            if (chunkNum == 0 && rleInlineFits) {
                sb.append(rleInline).append(",");
            }
            int chunkSizeInteger = Constants.UDP_CHUNK_SIZE * chunkNum;
            int nextChunk = chunkSizeInteger + Constants.UDP_CHUNK_SIZE;
            Color[] ledChunk = Arrays.copyOfRange(compressedLeds, chunkSizeInteger, Math.min(nextChunk, compressedLeds.length));
            for (int i = 0; i < ledChunk.length; i++) {
                sb.append(wireRgb(ledChunk[i]));
                if (i < ledChunk.length - 1) sb.append(",");
            }
            sendUdpStream(sb.toString());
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
     * Builds a compact RLE (Run-Length Encoding) group map string from already-computed RLE entries.
     * The map is used by the ESP32 to expand compressed color streams.
     * Format: "DPsoftwareGRP,<numLedsPhysical>,<numRleEntries>,<count1>x<size1>,..."
     * The RLE entries must come from {@link NetworkSingleton#computeRleEntries} (via
     * {@link NetworkSingleton#builtRleLeaders}), this method does not recompute the grouping.
     *
     * @param numLedsPhysical total number of physical LEDs
     * @param rleEntries      pre-computed RLE entries, each one is {count, size}
     * @return the RLE-encoded group map string ready to send via UDP
     */
    public String buildRleGroupMap(int numLedsPhysical, List<int[]> rleEntries) {
        if (rleEntries == null || rleEntries.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("DPsoftwareGRP").append(",");
        sb.append(numLedsPhysical).append(",");
        sb.append(rleEntries.size()).append(",");
        for (int j = 0; j < rleEntries.size(); j++) {
            sb.append(rleEntries.get(j)[0]).append("x").append(rleEntries.get(j)[1]);
            if (j < rleEntries.size() - 1) sb.append(",");
        }
        return sb.toString();
    }

}
