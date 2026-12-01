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

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockStatic;

class UdpClientRoutingTest {

    /**
     * Verify that a wildcard-bound stream socket delivers a frame to the firmware port over loopback.
     *
     * @throws Exception if the UDP sockets cannot be opened or the datagram cannot be received
     */
    @Test
    void sendsFromTheOsSelectedSourceToTheStreamPort() throws Exception {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        MainSingleton main = new MainSingleton();
        main.config = new Configuration();
        try (DatagramSocket receiver = new DatagramSocket(Constants.UDP_PORT, loopback);
             var singleton = mockStatic(MainSingleton.class)) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            UdpClient client = new UdpClient(loopback.getHostAddress());
            try {
                assertTrue(client.socket.getLocalAddress().isAnyLocalAddress());
                client.sendUdpStream("frame");
                receiver.setSoTimeout(2000);
                DatagramPacket frame = new DatagramPacket(new byte[64], 64);
                receiver.receive(frame);
                assertEquals(loopback, frame.getAddress());
                assertEquals("frame", new String(frame.getData(), 0, frame.getLength(), StandardCharsets.UTF_8));
            } finally {
                client.close();
            }
        }
    }
}
