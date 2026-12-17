/*
  UdpClientStreamingTest.java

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

import org.dpsoftware.FireflyLuciferin;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.audio.AudioSingleton;
import org.dpsoftware.config.Configuration;
import org.dpsoftware.config.Enums;
import org.dpsoftware.gui.GuiSingleton;
import org.dpsoftware.gui.elements.GlowWormDevice;
import org.dpsoftware.managers.ManagerSingleton;
import org.dpsoftware.managers.NetworkManager;
import org.dpsoftware.utilities.CommonUtility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.awt.*;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Checks GlowStream state and socket reuse independently of the network.
 */
class UdpClientStreamingTest {

    private MockedStatic<MainSingleton> singleton;

    /**
     * Isolates the UDP client from the running application's configuration.
     * Enabling lossless compression must have no effect on binary UDP frames.
     */
    @BeforeEach
    void setUp() {
        MainSingleton main = new MainSingleton();
        main.config = new Configuration();
        main.config.setWirelessStream(true);
        main.config.setUseLosslessCompression(true);
        main.config.setUdpTrafficClass(0);
        singleton = mockStatic(MainSingleton.class);
        singleton.when(MainSingleton::getInstance).thenReturn(main);
    }

    /**
     * Restores the application singleton after each test.
     */
    @AfterEach
    void tearDown() {
        singleton.close();
    }

    /**
     * Checks the datagram and byte array identities at each send, including across
     * the 255 to 0 sequence wrap. Every repeated color must occupy three bytes.
     *
     * @throws IOException if the client or the simulated socket cannot be configured
     */
    @Test
    void reusesOneBufferAndPacketAcrossCompleteFrames() throws IOException {
        Color[] leds = new Color[600];
        Arrays.fill(leds, Color.BLACK);
        AtomicReference<DatagramPacket> firstPacket = new AtomicReference<>();
        AtomicReference<byte[]> firstBuffer = new AtomicReference<>();
        AtomicInteger sends = new AtomicInteger();
        try (var sockets = mockConstruction(DatagramSocket.class);
             UdpClient client = new UdpClient("127.0.0.1")) {
            doAnswer(call -> {
                DatagramPacket packet = call.getArgument(0);
                byte[] bytes = packet.getData();
                firstPacket.compareAndSet(null, packet);
                firstBuffer.compareAndSet(null, bytes);
                assertSame(firstPacket.get(), packet);
                assertSame(firstBuffer.get(), bytes);
                int sent = sends.getAndIncrement();
                int index = sent % 2;
                assertEquals(index == 0 ? 1450 : 370, packet.getLength());
                assertEquals((byte) (sent / 2 + 1), bytes[4]);
                assertEquals((byte) (sent / 2), bytes[5]);
                assertEquals(2, bytes[8]);
                assertEquals(index, bytes[9]);
                return null;
            }).when(sockets.constructed().getFirst()).send(any());
            assertFalse(client.manageStream(new Color[0], 0));
            for (int level = 0; level <= 255; level++) {
                assertTrue(client.manageStream(leds, level));
            }
            assertEquals(512, sends.get());
        }
    }

    /**
     * Exercises the consumer's UDP branch above the MQTT text limit. Checks that
     * the entire strip reaches the sender with night or audio brightness and
     * only a successful primary write increments the frame counter.
     *
     * @throws ReflectiveOperationException if the private output method cannot be invoked
     */
    @Test
    void routesTheWholeStripWithFrameBrightness() throws ReflectiveOperationException {
        MainSingleton main = MainSingleton.getInstance();
        main.ledNumber = 1500;
        main.config.setFullFirmware(true);
        main.config.setStreamType(Enums.StreamType.UDP.getStreamType());
        main.config.setPowerSaving(Enums.PowerSaving.DISABLED.getBaseI18n());
        main.config.setOrientation(Enums.Orientation.ANTICLOCKWISE.getBaseI18n());
        main.config.setBrightness(160);
        main.config.setNightModeBrightness("50%");
        main.nightMode = true;
        Color[] leds = new Color[main.ledNumber];
        Arrays.fill(leds, Color.GREEN);
        FireflyLuciferin app = mock(FireflyLuciferin.class);
        var send = FireflyLuciferin.class.getDeclaredMethod("sendColors", Color[].class);
        send.setAccessible(true);
        AudioSingleton audio = new AudioSingleton();
        try (var audioState = mockStatic(AudioSingleton.class);
             var network = mockStatic(NetworkManager.class)) {
            audioState.when(AudioSingleton::getInstance).thenReturn(audio);
            network.when(() -> NetworkManager.streamUdp(leds, 80)).thenReturn(true);
            send.invoke(app, (Object) leds);
            network.verify(() -> NetworkManager.streamUdp(leds, 80));
            assertEquals(1f, main.FPS_CONSUMER_COUNTER);
            audio.AUDIO_BRIGHTNESS = 127;
            network.when(() -> NetworkManager.streamUdp(leds, 127)).thenReturn(false);
            send.invoke(app, (Object) leds);
            network.verify(() -> NetworkManager.streamUdp(leds, 127));
            network.verifyNoMoreInteractions();
            assertEquals(1f, main.FPS_CONSUMER_COUNTER);
        }
    }

    /**
     * Checks that only a visible overlay captures the primary frame and that
     * reusing the caller's color array cannot change an already published preview.
     */
    @Test
    void publishesUdpColorsOnlyForTheVisibleOverlay() {
        MainSingleton.getInstance().config.setFullFirmware(true);
        var gui = new GuiSingleton();
        var manager = new ManagerSingleton();
        var device = mock(GlowWormDevice.class);
        when(device.getDeviceIP()).thenReturn("127.0.0.1");
        Color[] colors = {Color.RED, Color.BLUE};
        try (var guiState = mockStatic(GuiSingleton.class);
             var managers = mockStatic(ManagerSingleton.class);
             var utility = mockStatic(CommonUtility.class);
             var sockets = mockConstruction(DatagramSocket.class)) {
            guiState.when(GuiSingleton::getInstance).thenReturn(gui);
            managers.when(ManagerSingleton::getInstance).thenReturn(manager);
            utility.when(CommonUtility::getDeviceToUse).thenReturn(device);
            assertTrue(NetworkManager.streamUdp(colors, 255));
            assertNull(gui.udpOverlayColors);
            gui.rleVisualMapVisible = true;
            assertTrue(NetworkManager.streamUdp(colors, 255));
            colors[0] = Color.GREEN;
            assertArrayEquals(new Color[]{Color.RED, Color.BLUE}, gui.udpOverlayColors);
            gui.rleVisualMapVisible = false;
            assertTrue(NetworkManager.streamUdp(colors, 255));
            assertNull(gui.udpOverlayColors);
            assertEquals(1, sockets.constructed().size());
        }
    }

    /**
     * Verifies that a failed send aborts the remaining chunks, closes the failed
     * socket and lets the manager create a fresh client for the next frame.
     *
     * @throws IOException if the simulated socket cannot be configured or verified
     */
    @Test
    void reconnectsAfterAnInterruptedFrame() throws IOException {
        ManagerSingleton manager = new ManagerSingleton();
        GlowWormDevice device = mock(GlowWormDevice.class);
        when(device.getDeviceIP()).thenReturn("127.0.0.1");
        Color[] leds = new Color[1500];
        Arrays.fill(leds, Color.BLUE);
        try (var managers = mockStatic(ManagerSingleton.class);
             var utility = mockStatic(CommonUtility.class);
             var sockets = mockConstruction(DatagramSocket.class, (socket, context) -> {
                 if (context.getCount() == 1) {
                     doNothing().doThrow(new IOException("interrupted frame")).when(socket).send(any());
                     doAnswer(call -> {
                         when(socket.isClosed()).thenReturn(true);
                         return null;
                     }).when(socket).close();
                 }
             })) {
            managers.when(ManagerSingleton::getInstance).thenReturn(manager);
            utility.when(CommonUtility::getDeviceToUse).thenReturn(device);
            assertFalse(NetworkManager.streamUdp(leds, 255));
            DatagramSocket first = sockets.constructed().getFirst();
            verify(first, times(2)).send(any());
            verify(first).close();
            assertTrue(NetworkManager.streamUdp(leds, 255));
            assertTrue(NetworkManager.streamUdp(leds, 255));
            assertEquals(2, sockets.constructed().size());
            verify(sockets.constructed().getLast(), times(8)).send(any());
        }
    }
}
