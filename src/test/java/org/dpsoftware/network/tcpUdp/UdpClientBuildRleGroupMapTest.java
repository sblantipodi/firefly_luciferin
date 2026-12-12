/*
  UdpClientBuildRleGroupMapTest.java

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

  You should have received a copy of the GNU Lesser General Public License
  along with this program.  If not, see <https://www.gnu.org/licenses/>.
*/
package org.dpsoftware.network.tcpUdp;

import org.dpsoftware.LEDCoordinate;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.config.Configuration;
import org.dpsoftware.config.Constants;
import org.dpsoftware.config.Enums;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import java.awt.*;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.util.*;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Checks the UDP wire format, including map placement and complete color chunks.
 */
class UdpClientBuildRleGroupMapTest {

    private UdpClient client;
    private final List<String> packets = new ArrayList<>();
    private MockedStatic<MainSingleton> mockedMainSingleton;

    @BeforeEach
    void setUp() throws SocketException, UnknownHostException {
        // UdpClient constructor calls setTrafficClass() which reads MainSingleton.config
        MainSingleton fakeInstance = new MainSingleton();
        fakeInstance.config = new Configuration();
        fakeInstance.config.setUdpTrafficClass(0);
        fakeInstance.config.setWirelessStream(true);
        fakeInstance.config.setUseLosslessCompression(true);
        fakeInstance.config.setBrightness(255);
        mockedMainSingleton = Mockito.mockStatic(MainSingleton.class);
        mockedMainSingleton.when(MainSingleton::getInstance).thenReturn(fakeInstance);

        client = new UdpClient("127.0.0.1") {
            @Override
            public void sendUdpStream(String msg) {
                packets.add(msg);
            }
        };
    }

    @AfterEach
    void tearDown() {
        if (client != null) {
            client.close();
        }
        if (mockedMainSingleton != null) {
            mockedMainSingleton.close();
        }
    }

    @Test
    void keepsExactly250RunsAndFallsBackForLargerMaps() {
        // Alternating runs of one and two LEDs generate two map entries per triplet.
        Color[] leds = new Color[378];
        for (int i = 0; i < leds.length; i++) {
            leds[i] = new Color(i / 3 * 2 + Math.min(i % 3, 1));
        }
        client.manageStream(Arrays.copyOf(leds, 375));
        assertTrue(packets.getFirst().startsWith("DPsoftwareGRP,375,250,"));
        packets.clear();
        client.manageStream(leds);
        assertTrue(packets.getFirst().contains(",3,0,2,1,2,255x1,123x1,"));
        assertUncompressed(leds, true);
    }

    @Test
    void fallsBackWhenTheMapFitsTheEntryLimitButExceedsOneDatagram() {
        // 250 entries alternating "1x100" and "1x101" need over 1,500 bytes.
        Color[] leds = new Color[125 * 201];
        for (int i = 0; i < 125; i++) {
            Arrays.fill(leds, i * 201, i * 201 + 100, Color.BLACK);
            Arrays.fill(leds, i * 201 + 100, (i + 1) * 201, Color.BLUE);
        }
        client.manageStream(leds);
        assertUncompressed(leds, false);
    }

    @Test
    void sendsCompleteChunksForLongStrips() {
        for (int count : new int[]{140, 141, 280, 300, 500, 600, 1000}) {
            packets.clear();
            Color[] leds = new Color[count];
            for (int i = 0; i < count; i++) leds[i] = new Color(i);
            client.manageStream(leds);
            assertUncompressed(leds, count <= 600);
        }
    }

    @Test
    void includesTheMapAtTheExactWireLimitButSendsItSeparatelyOneByteOver() {
        // 140 nine-character colors. Moving nine single LEDs between the
        // first and last runs adds one digit to the map without changing the colors' width.
        for (int first : new int[]{1, 10}) {
            packets.clear();
            Color[] leds = new Color[144];
            int index = 0;
            for (int i = 0; i < 140; ++i) {
                int size = i == first || i == first + 2 ? 3 : 1;
                Arrays.fill(leds, index, index + size, new Color(i));
                index += size;
            }
            client.manageStream(leds);
            if (first == 1) {
                assertEquals(1, packets.size());
                assertEquals(Constants.UDP_MAX_BUFFER_SIZE, packets.getFirst().length());
                assertTrue(packets.getFirst().startsWith("DPsoftware,144,255,1,0,1,1,5,1x1,1x3,1x1,1x3,136x1,"));
            } else {
                assertEquals(2, packets.size());
                assertEquals("DPsoftwareGRP,144,5,10x1,1x3,1x1,1x3,127x1,2", packets.getFirst());
                assertTrue(packets.getLast().startsWith("DPsoftware,144,255,1,0,2,0,"));
            }
        }
    }

    @Test
    void keepsTheMapInlineForFiveHundredLedsAcrossTheSequenceWrap() {
        Color[] leds = new Color[500];
        for (int i = 0; i < leds.length; ++i) leds[i] = new Color(i);
        for (int frame = 1; frame <= 256; ++frame) {
            packets.clear();
            client.manageStream(leds);
            assertEquals(4, packets.size());
            assertTrue(packets.getFirst().startsWith("DPsoftware,500,255,4,0," + (frame & 255) + ",1,2,255x1,245x1,"));
            assertTrue(packets.getFirst().length() <= Constants.UDP_MAX_BUFFER_SIZE);
        }
    }

    @Test
    void validatesStaticGroupsAgainstTheActualStrip() {
        Configuration config = MainSingleton.getInstance().config;
        config.setUseLosslessCompression(false);
        config.setDefaultLedMatrix("test");
        LinkedHashMap<Integer, LEDCoordinate> matrix = new LinkedHashMap<>();
        config.setLedMatrix(Map.of("test", matrix));
        Color[] leds = new Color[300];
        Arrays.fill(leds, Color.BLACK);
        for (int i = 0; i < leds.length; i++) {
            LEDCoordinate coord = new LEDCoordinate();
            coord.setGroupedLed(i % 3 != 0);
            matrix.put(i + 1, coord);
        }
        client.manageStream(leds);
        assertEquals(1, packets.size());
        assertTrue(packets.getFirst().contains(",1,100x3,"));
        packets.clear();
        client.manageStream(Arrays.copyOf(leds, 150));
        assertUncompressed(Arrays.copyOf(leds, 150), true);
        packets.clear();
        matrix.forEach((index, coord) -> coord.setGroupedLed(index > 1));
        client.manageStream(leds);
        assertUncompressed(leds, true);
    }

    @Test
    void reversesStaticGroupBoundariesBeforeApplyingTheStripOffset() {
        Configuration config = MainSingleton.getInstance().config;
        config.setUseLosslessCompression(false);
        config.setOrientation(Enums.Orientation.CLOCKWISE.getBaseI18n());
        config.setDefaultLedMatrix("test");
        var matrix = new LinkedHashMap<Integer, LEDCoordinate>();
        // Capture order AABBBCCCC. Each row below is already in strip order.
        for (int i = 0; i < 9; i++) {
            var led = new LEDCoordinate();
            led.setGroupedLed(i != 0 && i != 2 && i != 5);
            matrix.put(i + 1, led);
        }
        config.setLedMatrix(Map.of("test", matrix));
        Color a = Color.RED, b = Color.GREEN, c = Color.BLUE;
        client.manageStream(new Color[]{c, c, c, c, b, b, b, a, a});
        assertEquals(List.of("DPsoftware,9,255,1,0,1,1,3,1x4,1x3,1x2,-16776961,-16711936,-65536"), packets);
        packets.clear();
        config.setLedStartOffset(2);
        client.manageStream(new Color[]{c, c, b, b, b, a, a, c, c});
        assertEquals(List.of("DPsoftware,9,255,1,0,2,1,3,1x2,1x3,2x2,-16776961,-16711936,-65536,-16776961"), packets);
        // Equal colors across a configured boundary still have distinct leaders.
        packets.clear();
        client.manageStream(new Color[]{a, a, a, a, a, a, a, a, a});
        assertEquals(List.of("DPsoftware,9,255,1,0,3,1,3,1x2,1x3,2x2,-65536,-65536,-65536,-65536"), packets);
    }

    @Test
    void splitsOnlyMismatchedFollowersAndReadsCurrentColorsAfterLayoutChanges() {
        Configuration config = MainSingleton.getInstance().config;
        config.setUseLosslessCompression(false);
        config.setDefaultLedMatrix("test");
        var matrix = new LinkedHashMap<Integer, LEDCoordinate>();
        for (int i = 0; i < 6; ++i) {
            var led = new LEDCoordinate();
            led.setGroupedLed(i % 3 != 0);
            matrix.put(i + 1, led);
        }
        config.setLedMatrix(Map.of("test", matrix));
        Color a = Color.RED, b = Color.GREEN, c = Color.BLUE;
        // A satellite can have the primary strip's length but different colors.
        client.manageStream(new Color[]{a, a, b, c, c, c});
        assertTrue(packets.getLast().endsWith(",3,1x2,1x1,1x3,-65536,-16711936,-16776961"));
        client.manageStream(new Color[]{a, a, a, b, b, b});
        assertTrue(packets.getLast().endsWith(",1,2x3,-65536,-16711936"));
        client.manageStream(new Color[]{c, c, c, a, a, a});
        assertTrue(packets.getLast().endsWith(",1,2x3,-16776961,-65536"));
        matrix.get(2).setGroupedLed(false);
        client.manageStream(new Color[]{c, c, c, a, a, a});
        assertTrue(packets.getLast().endsWith(",3,1x1,1x2,1x3,-16776961,-16776961,-65536"));
    }

    @Test
    void ignoresAlphaWhenSizingAndSendingColors() {
        Color[] leds = new Color[300];
        for (int i = 0; i < leds.length; i++) leds[i] = new Color(0x80000000 | i, true);
        client.manageStream(leds);
        assertUncompressed(leds, true);
    }

    private void assertUncompressed(Color[] leds, boolean inline) {
        int chunks = Math.ceilDiv(leds.length, Constants.UDP_CHUNK_SIZE);
        int firstChunk = inline ? 0 : 1;
        assertEquals(chunks + firstChunk, packets.size());
        String[] first = packets.getFirst().split(",");
        String frame = inline ? first[5] : first[first.length - 1];
        int entries = Math.ceilDiv(leds.length, 255);
        int mapOffset = inline ? 7 : 2;
        if (!inline) assertEquals("DPsoftwareGRP", first[0]);
        assertEquals(String.valueOf(entries), first[mapOffset]);
        for (int i = 0; i < entries; ++i) {
            assertEquals(Math.min(255, leds.length - 255 * i) + "x1", first[mapOffset + 1 + i]);
        }
        int index = 0;
        for (int chunk = 0; chunk < chunks; chunk++) {
            String[] fields = packets.get(chunk + firstChunk).split(",");
            assertEquals("DPsoftware", fields[0]);
            assertEquals(String.valueOf(leds.length), fields[1]);
            assertEquals(String.valueOf(chunks), fields[3]);
            assertEquals(String.valueOf(chunk), fields[4]);
            assertEquals(frame, fields[5]);
            assertEquals(inline ? "1" : "0", fields[6]);
            int colors = inline && chunk == 0 ? 8 + entries : 7;
            assertEquals(Math.min(Constants.UDP_CHUNK_SIZE, leds.length - index), fields.length - colors);
            for (int i = colors; i < fields.length; i++) {
                assertEquals(leds[index++].getRGB() | 0xFF000000, Integer.parseInt(fields[i]));
            }
        }
        assertEquals(leds.length, index);
        assertTrue(packets.stream().allMatch(p -> p.length() <= Constants.UDP_MAX_BUFFER_SIZE));
    }

    @Test
    void buildRleGroupMap_singleEntry() {
        List<int[]> entries = new ArrayList<>();
        entries.add(new int[]{10, 3});

        String result = client.buildRleGroupMap(30, entries);

        assertEquals("DPsoftwareGRP,30,1,10x3", result);
    }

    @Test
    void buildRleGroupMap_multipleEntries() {
        List<int[]> entries = new ArrayList<>();
        entries.add(new int[]{7, 2});
        entries.add(new int[]{1, 3});
        entries.add(new int[]{42, 2});
        entries.add(new int[]{1, 3});
        entries.add(new int[]{7, 2});

        String result = client.buildRleGroupMap(60, entries);

        assertEquals("DPsoftwareGRP,60,5,7x2,1x3,42x2,1x3,7x2", result);
    }

    @Test
    void buildRleGroupMap_emptyListReturnsEmptyString() {
        String result = client.buildRleGroupMap(10, Collections.emptyList());
        assertEquals("", result);
    }

    @Test
    void buildRleGroupMap_nullListReturnsEmptyString() {
        String result = client.buildRleGroupMap(10, null);
        assertEquals("", result);
    }

    @Test
    void buildRleGroupMap_singleLedSingleEntry() {
        List<int[]> entries = new ArrayList<>();
        entries.add(new int[]{1, 1});

        String result = client.buildRleGroupMap(1, entries);

        assertEquals("DPsoftwareGRP,1,1,1x1", result);
    }

    @Test
    void buildRleGroupMap_largeNumberOfEntries() {
        List<int[]> entries = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            entries.add(new int[]{i + 1, 1});
        }

        String result = client.buildRleGroupMap(500, entries);

        assertTrue(result.startsWith("DPsoftwareGRP,500,100,"));
        assertTrue(result.contains("1x1,2x1"));
        assertTrue(result.endsWith("100x1"));
    }

    @Test
    void buildRleGroupMap_entryWithLargeCount() {
        List<int[]> entries = new ArrayList<>();
        entries.add(new int[]{255, 255});

        String result = client.buildRleGroupMap(500, entries);

        assertEquals("DPsoftwareGRP,500,1,255x255", result);
    }

    @Test
    void buildRleGroupMap_noTrailingComma() {
        List<int[]> entries = new ArrayList<>();
        entries.add(new int[]{3, 4});
        entries.add(new int[]{5, 6});

        String result = client.buildRleGroupMap(20, entries);

        assertFalse(result.endsWith(","), "Should not have trailing comma");
        assertEquals("DPsoftwareGRP,20,2,3x4,5x6", result);
    }
}
