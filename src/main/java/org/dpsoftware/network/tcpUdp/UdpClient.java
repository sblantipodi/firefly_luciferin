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
import org.dpsoftware.MainSingleton;
import org.dpsoftware.config.Constants;

import java.awt.*;
import java.io.IOException;
import java.net.*;

/**
 * Sends uncompressed GlowStream frames to one Glow Worm device on the OS-selected route.
 */
@Slf4j
public class UdpClient implements AutoCloseable {

    public final DatagramSocket socket;
    private final byte[] buffer = new byte[UdpRgb24.MAX_PACKET_SIZE];
    private final DatagramPacket packet;
    private int frameNum;

    /**
     * Opens a wildcard-bound UDP socket and prepares one reusable datagram for this destination.
     * Requests space for a burst of eight full chunks in the socket send buffer.
     *
     * @param deviceIP address or host name of the Glow Worm device
     * @throws SocketException if the socket cannot be opened or its send buffer cannot be configured
     * @throws UnknownHostException if the device address cannot be resolved
     */
    public UdpClient(String deviceIP) throws SocketException, UnknownHostException {
        InetAddress address = InetAddress.getByName(deviceIP);
        packet = new DatagramPacket(buffer, buffer.length, address, Constants.UDP_PORT);
        socket = new DatagramSocket();
        try {
            socket.setSendBufferSize(8 * UdpRgb24.MAX_PACKET_SIZE);
            setTrafficClass();
        } catch (SocketException e) {
            socket.close();
            throw e;
        }
        log.info("UDP stream socket using OS-selected interface for targetIp={}", address.getHostAddress());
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
     * Sends one GlowStream frame in strip order, reusing this client's packet and byte buffer.
     * Each nonempty frame advances the sequence modulo 256 once, even if a send fails.
     * A failed send abandons the remaining chunks and closes the socket for reconnection.
     *
     * @param leds       one color per physical LED, including repeated colors
     * @param brightness global brightness for every chunk, from 0 to 255
     * @return true if all datagrams were sent, false for an empty frame or an I/O failure
     * @throws IllegalArgumentException if the frame exceeds 65535 LEDs or its brightness is out of range
     * @throws NullPointerException if the frame or any of its colors is null
     */
    public synchronized boolean manageStream(Color[] leds, int brightness) {
        if (leds.length == 0) return false;
        int chunks = UdpRgb24.chunkCount(leds.length);
        frameNum = (frameNum + 1) & 0xFF;
        try {
            for (int index = 0; index < chunks; index++) {
                packet.setLength(UdpRgb24.encode(buffer, leds, frameNum, brightness, index));
                socket.send(packet);
            }
            return true;
        } catch (IOException e) {
            close();
            log.error("UDP stream to {} failed: {}", packet.getAddress().getHostAddress(), e.getMessage());
            return false;
        }
    }

    /**
     * Closes this device's stream socket. Repeated calls are safe.
     */
    @Override
    public void close() {
        socket.close();
    }
}
