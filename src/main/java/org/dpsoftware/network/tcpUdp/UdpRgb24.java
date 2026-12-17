/*
  UdpRgb24.java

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

import java.awt.*;

/**
 * GlowStream v1 over UDP. Keep the wire format in sync with Glow Worm's UdpRgb24.h.
 * The ten-byte header contains the DPS signature, version, sequence, brightness,
 * physical LED count in network order, chunk count and zero-based chunk index.
 * Each physical LED contributes one RGB triple in strip order.
 */
public final class UdpRgb24 {

    private static final int HEADER_SIZE = 10;
    private static final int LEDS_PER_CHUNK = 480;
    static final int MAX_PACKET_SIZE = HEADER_SIZE + 3 * LEDS_PER_CHUNK;

    /**
     * Prevents instantiation of the stateless GlowStream encoder.
     */
    private UdpRgb24() {
    }

    /**
     * Computes the number of datagrams for one nonempty frame.
     *
     * @param ledCount physical LED count of the complete frame
     * @return number of chunks, including the last partial chunk if present
     * @throws IllegalArgumentException if the count is outside the unsigned 16-bit range or zero
     */
    public static int chunkCount(int ledCount) {
        if (ledCount < 1 || ledCount > 0xFFFF) {
            throw new IllegalArgumentException("Invalid GlowStream LED count: " + ledCount);
        }
        return Math.ceilDiv(ledCount, LEDS_PER_CHUNK);
    }

    /**
     * Writes one datagram into a reusable buffer. The alpha channel is ignored.
     * Only the returned prefix belongs to the datagram, including for the last chunk.
     *
     * @param packet destination buffer starting at offset zero
     * @param leds   all physical LED colors in strip order
     * @param frame  unsigned sequence number shared by the frame's chunks
     * @param level  unsigned global brightness shared by the frame's chunks
     * @param index  zero-based chunk index
     * @return exact datagram length in bytes, including the header
     * @throws IllegalArgumentException if the LED count, sequence, brightness or index is out of range,
     *                                  or if the destination cannot hold the chunk
     * @throws NullPointerException     if either array or a color in this chunk is null
     */
    static int encode(byte[] packet, Color[] leds, int frame, int level, int index) {
        int chunks = chunkCount(leds.length);
        if (frame < 0 || frame > 255 || level < 0 || level > 255 || index < 0 || index >= chunks) {
            throw new IllegalArgumentException("Invalid GlowStream frame, brightness or chunk index");
        }
        int first = index * LEDS_PER_CHUNK;
        int end = Math.min(first + LEDS_PER_CHUNK, leds.length);
        if (packet.length < HEADER_SIZE + 3 * (end - first)) {
            throw new IllegalArgumentException("GlowStream packet buffer too small");
        }

        packet[0] = 'D';
        packet[1] = 'P';
        packet[2] = 'S';
        packet[3] = 1;
        packet[4] = (byte) frame;
        packet[5] = (byte) level;
        packet[6] = (byte) (leds.length >>> 8);
        packet[7] = (byte) leds.length;
        packet[8] = (byte) chunks;
        packet[9] = (byte) index;
        int offset = HEADER_SIZE;
        for (int i = first; i < end; i++) {
            int rgb = leds[i].getRGB();
            packet[offset++] = (byte) (rgb >>> 16);
            packet[offset++] = (byte) (rgb >>> 8);
            packet[offset++] = (byte) rgb;
        }
        return offset;
    }
}
