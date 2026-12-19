/*
  MessageServerTest.java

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

import org.dpsoftware.LEDCoordinate;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.config.Configuration;
import org.dpsoftware.config.Constants;
import org.dpsoftware.config.Enums;
import org.dpsoftware.grabber.ColorFloat;
import org.dpsoftware.gui.elements.Satellite;
import org.dpsoftware.managers.StorageManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

import java.awt.*;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Exercises shared-strip assembly with changing monitor layouts and rounding modes.
 */
class MessageServerTest {

    private final MainSingleton main = new MainSingleton();
    private final NetworkSingleton network = new NetworkSingleton();
    private final MessageServer server = new MessageServer();
    private final Map<String, Configuration> profiles = new HashMap<>();
    private MockedStatic<MainSingleton> mainState;
    private MockedStatic<NetworkSingleton> networkState;
    private MockedConstruction<StorageManager> storage;

    /**
     * Builds a fullscreen capture layout with UDP output.
     *
     * @param count LED count for one monitor
     * @return the corresponding monitor profile
     */
    private static Configuration monitor(int count) {
        Configuration config = new Configuration();
        config.setWirelessStream(true);
        config.setFullFirmware(true);
        LinkedHashMap<Integer, LEDCoordinate> matrix = new LinkedHashMap<>();
        for (int i = 1; i <= count; i++) matrix.put(i, new LEDCoordinate());
        config.setLedMatrix(Map.of(Enums.AspectRatio.FULLSCREEN.getBaseI18n(), matrix));
        return config;
    }

    /**
     * Supplies monitor layouts in memory and isolates the frame queue from other tests.
     */
    @BeforeEach
    void setUp() {
        main.config = monitor(1);
        main.config.setMultiMonitor(2);
        main.config.setMultiScreenSingleDevice(true);
        main.config.setDithering(true);
        main.config.getSatellites().put("test", new Satellite());
        main.sharedQueue = new LinkedBlockingQueue<>(1);
        profiles.put(Constants.CONFIG_FILENAME, main.config);
        profiles.put(Constants.CONFIG_FILENAME_2, monitor(1));
        mainState = mockStatic(MainSingleton.class);
        mainState.when(MainSingleton::getInstance).thenReturn(main);
        networkState = mockStatic(NetworkSingleton.class);
        networkState.when(NetworkSingleton::getInstance).thenReturn(network);
        storage = mockConstruction(StorageManager.class, (manager, context) ->
                when(manager.readConfigFile(anyString())).thenAnswer(call -> profiles.get(call.getArgument(0))));
    }

    /**
     * Releases the isolated storage and application state.
     */
    @AfterEach
    void tearDown() {
        storage.close();
        networkState.close();
        mainState.close();
    }

    /**
     * Verifies both monitor rounding modes retain identical source precision.
     * Enabling or disabling satellite capture must discard a partially assembled frame.
     */
    @Test
    void changesPrecisionOnlyBetweenCompleteFrames() {
        ColorFloat color = new ColorFloat(0.4f, 0.1f, 0.3f);
        String first = MessageClient.encodeFrame(1, new ColorFloat[]{color}, main.config);
        String second = MessageClient.encodeFrame(2, new ColorFloat[]{color}, profiles.get(Constants.CONFIG_FILENAME_2));
        assertTrue(first.startsWith("1,D:"));
        assertTrue(second.startsWith("2,F:"));
        assertEquals(first.substring(4), second.substring(4));

        server.collectAndSendData(first);
        main.config.getSatellites().clear();
        server.collectAndSendData(second);
        assertTrue(main.sharedQueue.isEmpty());
        server.collectAndSendData(first);
        var primaryOnly = main.sharedQueue.remove();
        assertNull(primaryOnly.satelliteSource());
        assertArrayEquals(new Color[]{new Color(1, 0, 0), Color.BLACK}, primaryOnly.colors());

        server.collectAndSendData(second);
        main.config.getSatellites().put("test", new Satellite());
        server.collectAndSendData(first);
        assertTrue(main.sharedQueue.isEmpty());
        server.collectAndSendData(second);
        var full = main.sharedQueue.remove();
        assertArrayEquals(primaryOnly.colors(), full.colors());
        assertArrayEquals(new ColorFloat[]{color, color}, full.satelliteSource());
    }

    /**
     * A 2+1 layout replaced by 1+2 must not reuse a pending sample from the old boundary.
     */
    @Test
    void discardsPartialFrameWhenMonitorCountsChangeButTotalDoesNot() {
        profiles.put(Constants.CONFIG_FILENAME, monitor(2));
        server.collectAndSendData("1,-1,-1,");
        profiles.put(Constants.CONFIG_FILENAME, monitor(1));
        profiles.put(Constants.CONFIG_FILENAME_2, monitor(2));
        server.collectAndSendData("2,-16711936,-16776961,");
        assertTrue(main.sharedQueue.isEmpty());
        server.collectAndSendData("1,-65536,");
        var frame = main.sharedQueue.remove();
        assertArrayEquals(new Color[]{Color.RED, Color.GREEN, Color.BLUE}, frame.colors());
        assertArrayEquals(new ColorFloat[]{new ColorFloat(255, 0, 0), new ColorFloat(0, 255, 0),
                new ColorFloat(0, 0, 255)}, frame.satelliteSource());
    }

    /**
     * A missing third profile must leave all known monitor boundaries intact.
     */
    @Test
    void keepsLastCompleteLayoutDuringPartialProfileUpdates() {
        main.config.setMultiMonitor(3);
        profiles.put(Constants.CONFIG_FILENAME_3, monitor(1));
        server.initNumLed();
        profiles.put(Constants.CONFIG_FILENAME, monitor(4));
        profiles.remove(Constants.CONFIG_FILENAME_3);
        server.initNumLed();
        assertEquals(1, server.getFirstDisplayLedNum());
        assertEquals(3, network.totalLedNum);
        profiles.put(Constants.CONFIG_FILENAME_3, monitor(2));
        server.initNumLed();
        assertEquals(4, server.getFirstDisplayLedNum());
        assertEquals(7, network.totalLedNum);
    }

    /**
     * A truncated, invalid or wrong-sized message must not complete an earlier partial frame.
     */
    @Test
    void recoversFromDamagedFloatAndPackedFrames() {
        for (String invalid : new String[]{"2,D:AA==", "2,F:!", "2,invalid,", "2,-1,-1,"}) {
            server.collectAndSendData("1,-1,");
            server.collectAndSendData(invalid);
            server.collectAndSendData("2,-1,");
            assertTrue(main.sharedQueue.isEmpty());
            server.collectAndSendData("1,-16777216,");
            assertArrayEquals(new Color[]{Color.BLACK, Color.WHITE}, main.sharedQueue.remove().colors());
        }
    }

    /**
     * Interleaves capture and status requests on one loopback connection and checks
     * that every caller receives its own response.
     *
     * @throws Exception if a connection, request or response fails
     */
    @Test
    @Timeout(10)
    void pairsResponsesWithConcurrentRequests() throws Exception {
        MessageClient client = network.msgClient;
        InetAddress loopback = InetAddress.getLoopbackAddress();
        try (ServerSocket listener = new ServerSocket(0, 1, loopback)) {
            assertTrue(client.startConnection(loopback.getHostAddress(), listener.getLocalPort()));
            client.clientSocket.setSoTimeout(3000);
            try (Socket peer = listener.accept();
                 var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                peer.setSoTimeout(3000);
                var input = new BufferedReader(new InputStreamReader(peer.getInputStream()));
                var output = new PrintWriter(peer.getOutputStream(), true);
                var replies = new ArrayList<Future<String>>();
                for (int i = 0; i < 12; i++) {
                    String request = "request-" + i;
                    replies.add(executor.submit(() -> client.sendMessage(request)));
                }
                for (int i = 0; i < replies.size(); i++) output.println(input.readLine());
                for (int i = 0; i < replies.size(); i++) assertEquals("request-" + i, replies.get(i).get());
            }
        } finally {
            client.stopConnection();
        }
    }
}
