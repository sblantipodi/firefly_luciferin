/*
  UdpRgb24Test.java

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

import org.junit.jupiter.api.Test;

import java.awt.*;
import java.util.Arrays;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies the UDP datagrams consumed by Glow Worm's test/host/udp_rgb24.cpp.
 */
class UdpRgb24Test {

    /**
     * Verifies every chunk's header, length and pixel offset with one shared buffer.
     *
     * @param count physical LEDs in the synthetic frame
     */
    private static void checkFrame(int count) {
        Color[] leds = new Color[count];
        Arrays.setAll(leds, i -> new Color(i));
        byte[] packet = new byte[UdpRgb24.MAX_PACKET_SIZE];
        int chunks = (count + 479) / 480;
        assertEquals(chunks, UdpRgb24.chunkCount(count));
        int led = 0;
        for (int index = 0; index < chunks; index++) {
            int size = UdpRgb24.encode(packet, leds, 0, 255, index);
            assertEquals(10 + 3 * Math.min(count - led, 480), size);
            assertArrayEquals(new byte[]{'D', 'P', 'S', 1, 0, -1, (byte) (count >>> 8), (byte) count,
                    (byte) chunks, (byte) index}, Arrays.copyOf(packet, 10));
            for (int pos = 10; pos < size; pos += 3) {
                assertEquals(0, packet[pos]);
                assertEquals((byte) (led >>> 8), packet[pos + 1]);
                assertEquals((byte) led, packet[pos + 2]);
                led++;
            }
        }
        assertEquals(count, led);
    }

    /**
     * Checks the exact two-pixel vector shared with the firmware, including
     * embedded zeros, unsigned fields and RGB colors with different alpha values.
     */
    @Test
    void encodesRgbInStripOrder() {
        Color[] leds = {Color.BLUE, new Color(255, 128, 0, 0)};
        byte[] packet = new byte[16];
        assertEquals(16, UdpRgb24.encode(packet, leds, 255, 128, 0));
        assertArrayEquals(HexFormat.of().parseHex("44505301ff80000201000000ffff8000"), packet);
    }

    /**
     * Verifies the first split at 481 LEDs, every payload size in the target range
     * and both limits of the physical LED count.
     */
    @Test
    void coversAllChunkBoundaries() {
        assertEquals(1450, UdpRgb24.MAX_PACKET_SIZE);
        checkFrame(1);
        for (int count = 100; count <= 500; count++) {
            checkFrame(count);
        }
        checkFrame(65535);
    }

    /**
     * Rejects metadata that would wrap on the wire and buffers too short for a full pixel.
     */
    @Test
    void rejectsInvalidFieldsAndInsufficientSpace() {
        Color[] leds = {Color.RED};
        byte[] packet = new byte[13];
        assertThrows(IllegalArgumentException.class, () -> UdpRgb24.chunkCount(0));
        assertThrows(IllegalArgumentException.class, () -> UdpRgb24.chunkCount(65536));
        for (int invalid : new int[]{-1, 256}) {
            assertThrows(IllegalArgumentException.class, () -> UdpRgb24.encode(packet, leds, invalid, 0, 0));
            assertThrows(IllegalArgumentException.class, () -> UdpRgb24.encode(packet, leds, 0, invalid, 0));
        }
        assertThrows(IllegalArgumentException.class, () -> UdpRgb24.encode(packet, leds, 0, 0, -1));
        assertThrows(IllegalArgumentException.class, () -> UdpRgb24.encode(packet, leds, 0, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> UdpRgb24.encode(new byte[12], leds, 0, 0, 0));
    }
}
