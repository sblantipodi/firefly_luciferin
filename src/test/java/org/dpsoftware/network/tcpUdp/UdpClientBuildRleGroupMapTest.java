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
 * Unit tests for {@link UdpClient#buildRleGroupMap(int, List)}.
 * Tests the RLE group map string construction logic.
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
        assertEquals("DPsoftwareGRP,378,2,255x1,123x1,2", packets.getFirst());
        assertUncompressed(leds);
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
        assertUncompressed(leds);
    }

    @Test
    void sendsCompleteChunksForLongStrips() {
        for (int count : new int[]{300, 600, 1000}) {
            packets.clear();
            Color[] leds = new Color[count];
            for (int i = 0; i < count; i++) leds[i] = new Color(i);
            client.manageStream(leds);
            assertUncompressed(leds);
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
        assertUncompressed(Arrays.copyOf(leds, 150));
        packets.clear();
        matrix.forEach((index, coord) -> coord.setGroupedLed(index > 1));
        client.manageStream(leds);
        assertUncompressed(leds);
    }

    @Test
    void ignoresAlphaWhenSizingAndSendingColors() {
        Color[] leds = new Color[300];
        for (int i = 0; i < leds.length; i++) leds[i] = new Color(0x80000000 | i, true);
        client.manageStream(leds);
        assertUncompressed(leds);
    }

    private void assertUncompressed(Color[] leds) {
        int chunks = Math.ceilDiv(leds.length, Constants.UDP_CHUNK_SIZE);
        assertEquals(chunks + 1, packets.size());
        String map = packets.getFirst();
        String frame = map.substring(map.lastIndexOf(',') + 1);
        int index = 0;
        for (int chunk = 0; chunk < chunks; chunk++) {
            String[] fields = packets.get(chunk + 1).split(",");
            assertEquals("DPsoftware", fields[0]);
            assertEquals(String.valueOf(leds.length), fields[1]);
            assertEquals(String.valueOf(chunks), fields[3]);
            assertEquals(String.valueOf(chunk), fields[4]);
            assertEquals(frame, fields[5]);
            assertEquals("0", fields[6]);
            assertEquals(Math.min(Constants.UDP_CHUNK_SIZE, leds.length - index), fields.length - 7);
            for (int i = 7; i < fields.length; i++) {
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
