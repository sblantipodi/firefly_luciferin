/*
  UdpClientRoutingTest.java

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

import org.dpsoftware.MainSingleton;
import org.dpsoftware.config.Configuration;
import org.dpsoftware.config.Constants;
import org.junit.jupiter.api.Test;

import java.awt.*;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockStatic;

class UdpClientRoutingTest {

    /**
     * Reconstructs one loopback frame using the wire specification independently of the encoder.
     *
     * @param receiver   socket listening on the firmware stream port
     * @param sourcePort expected sender port for all packets
     * @param leds       physical colors before transmission
     * @param sequence   expected sequence number
     * @param replay     destination for the firmware test's length-prefixed datagrams
     * @throws IOException if receiving a datagram or writing the capture fails
     */
    private static void checkReceivedFrame(DatagramSocket receiver, int sourcePort, Color[] leds, int sequence,
                                           DataOutputStream replay) throws IOException {
        replay.writeShort(leds.length);
        int chunks = Math.ceilDiv(leds.length, 480);
        int pixel = 0;
        for (int index = 0; index < chunks; index++) {
            DatagramPacket packet = new DatagramPacket(new byte[1451], 1451);
            receiver.receive(packet);
            assertEquals(receiver.getLocalAddress(), packet.getAddress());
            assertEquals(sourcePort, packet.getPort());
            assertEquals(10 + 3 * Math.min(480, leds.length - pixel), packet.getLength());
            replay.writeShort(packet.getLength());
            replay.write(packet.getData(), packet.getOffset(), packet.getLength());
            ByteBuffer data = ByteBuffer.wrap(packet.getData(), packet.getOffset(), packet.getLength());
            assertEquals(0x44505301, data.getInt());
            assertEquals(sequence, Byte.toUnsignedInt(data.get()));
            assertEquals(192, Byte.toUnsignedInt(data.get()));
            assertEquals(leds.length, Short.toUnsignedInt(data.getShort()));
            assertEquals(chunks, Byte.toUnsignedInt(data.get()));
            assertEquals(index, Byte.toUnsignedInt(data.get()));
            while (data.hasRemaining()) {
                Color color = leds[pixel++];
                assertEquals(color.getRed(), Byte.toUnsignedInt(data.get()));
                assertEquals(color.getGreen(), Byte.toUnsignedInt(data.get()));
                assertEquals(color.getBlue(), Byte.toUnsignedInt(data.get()));
            }
        }
        assertEquals(leds.length, pixel);
    }

    /**
     * Checks the source route and every RGB byte over a real loopback socket.
     * The 600-LED case uses four LEDs per sample and must still send 600 RGB triples.
     * Saves the received datagrams for optional replay by Glow Worm's host test.
     * Each frame starts with its expected LED count and each packet with its
     * length, both as unsigned 16-bit integers in network order.
     *
     * @throws IOException if a socket, datagram or replay file operation fails
     */
    @Test
    void sendsFromTheOsSelectedSourceToTheStreamPort() throws IOException {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        MainSingleton main = new MainSingleton();
        main.config = new Configuration();
        main.config.setUseLosslessCompression(true);
        Path capture = Files.createDirectories(Path.of("target")).resolve("udp-rgb24.bin");
        try (DatagramSocket receiver = new DatagramSocket(Constants.UDP_PORT, loopback);
             DataOutputStream replay = new DataOutputStream(Files.newOutputStream(capture));
             var singleton = mockStatic(MainSingleton.class)) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            receiver.setSoTimeout(2000);
            try (UdpClient client = new UdpClient(loopback.getHostAddress())) {
                assertTrue(client.socket.getLocalAddress().isAnyLocalAddress());
                // Exercise the sequence wrap and transitions between one, two, three and four packets.
                int[] sizes = IntStream.concat(IntStream.rangeClosed(100, 500), IntStream.of(600, 960, 961, 1500, 100)).toArray();
                for (int i = 0; i < sizes.length; i++) {
                    int count = sizes[i];
                    int groupSize = count == 600 ? 4 : 1;
                    main.config.setGroupBy(groupSize);
                    int sequence = (i + 1) & 255;
                    Color[] leds = new Color[count];
                    Arrays.setAll(leds, pixel -> {
                        int sample = pixel / groupSize;
                        return new Color(sequence, sample >> 8, sample & 255, 0);
                    });
                    assertTrue(client.manageStream(leds, 192));
                    checkReceivedFrame(receiver, client.socket.getLocalPort(), leds, sequence, replay);
                }
            }
        }
    }
}
