/*
  UdpServer.java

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

import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.config.Constants;
import org.dpsoftware.config.Enums;
import org.dpsoftware.config.LocalizedEnum;
import org.dpsoftware.gui.GuiSingleton;
import org.dpsoftware.gui.elements.Satellite;
import org.dpsoftware.managers.FirmwareStateSync;
import org.dpsoftware.managers.ManagerSingleton;
import org.dpsoftware.managers.NetworkManager;
import org.dpsoftware.managers.dto.TcpResponse;
import org.dpsoftware.network.NetworkSingleton;
import org.dpsoftware.utilities.CommonUtility;

import java.io.IOException;
import java.net.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * UDP server class
 */
@Slf4j
public class UdpServer {

    DatagramSocket socket;
    List<InterfaceAddress> eligibleInterfaceAddresses = Collections.emptyList();
    boolean firstConnection = true;
    private ScheduledExecutorService socketRetryExecutor;
    private boolean udpReceiverStarted = false;

    /**
     * Initialize the main socket for receiving devices infos.
     * Find local IP address, used to get local broadcast address. This way works well when there are multiple network interfaces.
     */
    public UdpServer() {
        initSocket();
    }

    private void initSocket() {
        if (isSocketAvailable()) {
            return;
        }
        try {
            if (MainSingleton.getInstance().whoAmI == 1) {
                socket = new DatagramSocket(Constants.UDP_BROADCAST_PORT);
            } else if (MainSingleton.getInstance().whoAmI == 2) {
                socket = new DatagramSocket(Constants.UDP_BROADCAST_PORT_2);
            } else if (MainSingleton.getInstance().whoAmI == 3) {
                socket = new DatagramSocket(Constants.UDP_BROADCAST_PORT_3);
            }
            if (socket == null) {
                log.warn("UDP discovery socket not initialized for instance={}", MainSingleton.getInstance().whoAmI);
                return;
            }
            socket.setBroadcast(true);
            log.debug("UDP discovery socket initialized on port={}", socket.getLocalPort());
        } catch (SocketException e) {
            log.error(e.getMessage());
        }
    }

    private boolean isSocketAvailable() {
        return socket != null && !socket.isClosed();
    }

    private static boolean interfaceMatchesExcludedKeywords(NetworkInterface networkInterface) {
        String interfaceName = networkInterface.getName() != null ? networkInterface.getName().toLowerCase() : "";
        String displayName = networkInterface.getDisplayName() != null ? networkInterface.getDisplayName().toLowerCase() : "";
        return Enums.InterfaceToExclude.contains(interfaceName) || Enums.InterfaceToExclude.contains(displayName);
    }

    /**
     * Receive UDP broadcast from Glow Worm Luciferin device
     */
    @SuppressWarnings("Duplicates")
    public void receiveBroadcastUDPPacket() {
        if (!isSocketAvailable()) {
            retrySocketInitialization();
            return;
        }
        startUdpReceiver();
    }

    private void retrySocketInitialization() {
        if (socketRetryExecutor != null && !socketRetryExecutor.isShutdown()) {
            return;
        }
        log.warn("UDP discovery socket is not available, retrying bind in background");
        socketRetryExecutor = Executors.newSingleThreadScheduledExecutor();
        socketRetryExecutor.scheduleWithFixedDelay(() -> {
            initSocket();
            if (isSocketAvailable()) {
                socketRetryExecutor.shutdown();
                startUdpReceiver();
            }
        }, 1, 1, TimeUnit.SECONDS);
    }

    /**
     * Receive a single UDP datagram and return its payload as a String.
     * Before calling receive() the packet length is reset to the full buffer capacity,
     * because the previous call left it set to the size of the last datagram.
     * Without this reset, a later, longer device status payload would be silently truncated.
     *
     * @param socket the bound UDP socket used for receiving
     * @param packet reusable packet whose backing buffer holds the received payload
     * @return the received datagram payload converted to a String
     * @throws IOException if a socket read error occurs
     */
    static String receiveDatagram(DatagramSocket socket, DatagramPacket packet) throws IOException {
        packet.setLength(packet.getData().length - packet.getOffset());
        socket.receive(packet);
        return new String(packet.getData(), packet.getOffset(), packet.getLength());
    }

    /**
     * Allocate a receive packet large enough for a full Glow Worm status datagram.
     * The firmware can serialize discovery responses larger than its 512-byte scratch buffer.
     *
     * @return reusable packet with room for the maximum IPv4 UDP payload
     */
    static DatagramPacket newDiscoveryPacket() {
        byte[] buffer = new byte[65_507];
        return new DatagramPacket(buffer, buffer.length);
    }

    private void startUdpReceiver() {
        if (udpReceiverStarted) {
            return;
        }
        udpReceiverStarted = true;
        NetworkSingleton.getInstance().udpBroadcastReceiverRunning = true;
        broadcastToCorrectNetworkAdapter();
        CompletableFuture.supplyAsync(() -> {
            try {
                if (!isSocketAvailable()) {
                    return null;
                }
                log.debug("UDP broadcast listen on {}", socket.getLocalAddress());
                DatagramPacket packet = newDiscoveryPacket();
                while (NetworkSingleton.getInstance().udpBroadcastReceiverRunning) {
                    try {
                        String received = receiveDatagram(socket, packet);
                        if (!received.startsWith(Constants.UDP_DEVICE_NAME) && !received.startsWith(Constants.UDP_DEVICE_NAME_STATIC)) {
                            if (!received.contains(Constants.UDP_PING)) {
                                log.trace("Received UDP broadcast={}", received);
                                // Share received broadcast with other Firefly Luciferin instances
                                shareBroadCastToOtherInstances(received);
                            }
                            if (LocalizedEnum.fromBaseStr(Enums.Effect.class, received) != null) {
                                MainSingleton.getInstance().config.setEffect(received);
                                if (!MainSingleton.getInstance().RUNNING) {
                                    MainSingleton.getInstance().guiManager.startCapturingThreads();
                                }
                            }
                            if (!Constants.UDP_PONG.equals(received) && !Constants.UDP_PING.equals(received) && !received.contains(Constants.UDP_PING)) {
                                JsonNode responseJson = CommonUtility.fromJsonToObject(received);
                                if (responseJson != null && "STOP".equals(responseJson.path(Constants.START_STOP_INSTANCES).asText())
                                        && isSelectedDeviceOrRelay(packet.getAddress())) {
                                    FirmwareStateSync.request();
                                    continue;
                                }
                                if (responseJson != null && responseJson.get(Constants.STATE) != null && responseJson.get(Constants.MQTT_DEVICE_NAME) != null) {
                                    turnOnLightFirstTime(responseJson);
                                    CommonUtility.updateDeviceTable(Objects.requireNonNull(responseJson));
                                    CommonUtility.updateFpsWithDeviceTopic(Objects.requireNonNull(responseJson));
                                } else if (responseJson != null && responseJson.get(Constants.MQTT_FRAMERATE) != null) {
                                    CommonUtility.updateFpsWithFpsTopic(Objects.requireNonNull(responseJson));
                                } else if (ManagerSingleton.getInstance().deviceNameForSerialDevice.equals(received)) {
                                    logUpdateSuccessful(received);
                                    CommonUtility.sleepSeconds(60);
                                    MainSingleton.getInstance().guiManager.startCapturingThreads();
                                } else {
                                    GuiSingleton.getInstance().deviceTableData.forEach(glowWormDevice -> {
                                        if (glowWormDevice.getDeviceName().equals(received)) {
                                            logUpdateSuccessful(received);
                                            shareBroadCastToOtherInstances(received);
                                        }
                                    });
                                }
                            }
                        }
                    } catch (Exception e) {
                        log.error(e.getMessage());
                        log.error("UDP msg contains errors");
                    }
                }
            } catch (Exception e) {
                log.error(e.getMessage());
            }
            return null;
        });
    }

    /**
     * Turn ON lights at first startup
     *
     * @param udpMsg message arrived from Glow Worm devices via UDP broadcast
     */
    private void turnOnLightFirstTime(JsonNode udpMsg) {
        String deviceName = udpMsg.get(Constants.MQTT_DEVICE_NAME).textValue();
        if (firstConnection && deviceName != null && CommonUtility.getDeviceToUse() != null
                && deviceName.equals(CommonUtility.getDeviceToUse().getDeviceName())) {
            firstConnection = false;
            CommonUtility.turnOnLEDs();
        }
    }

    // Secondary instances receive discovery notifications relayed by this machine.
    private boolean isSelectedDeviceOrRelay(InetAddress sender) throws SocketException {
        var device = CommonUtility.getDeviceToUse();
        return device != null && (sender.getHostAddress().equals(device.getDeviceIP())
                || (MainSingleton.getInstance().whoAmI != 1
                && (sender.isLoopbackAddress() || NetworkInterface.getByInetAddress(sender) != null)));
    }

    private void logUpdateSuccessful(String received) {
        log.info("Update successful={}", received);
    }

    /**
     * Manage UDP communication with Glow Worm
     */
    @SuppressWarnings("Duplicates")
    void broadcastToCorrectNetworkAdapter() {
        if (!isSocketAvailable()) {
            log.warn("Skipping UDP discovery tasks because the socket is not available");
            return;
        }
        try {
            String staticIp = MainSingleton.getInstance().config.getStaticGlowWormIp();
            boolean useBroadcast = !NetworkManager.isValidIp(staticIp);
            log.debug("Starting UDP discovery. mode={}, staticGlowWormIp={}",
                    useBroadcast ? "broadcast" : "static-ip", MainSingleton.getInstance().config.getStaticGlowWormIp());
            eligibleInterfaceAddresses = getEligibleInterfaceAddresses();
            log.info("Eligible UDP interface addresses count={}", eligibleInterfaceAddresses.size());
            for (InterfaceAddress interfaceAddress : eligibleInterfaceAddresses) {
                InetAddress address = interfaceAddress.getAddress();
                if (address != null) {
                    log.info("Local IP={}", address.getHostAddress());
                }
                if (useBroadcast && interfaceAddress.getBroadcast() != null) {
                    log.info("Broadcast address found={}", interfaceAddress.getBroadcast());
                } else if (!useBroadcast) {
                    log.debug("Candidate interface for static IP address={} has localIp={}",
                            MainSingleton.getInstance().config.getStaticGlowWormIp(), address != null ? address.getHostAddress() : "unknown");
                }
                pingTask(interfaceAddress);
                setIpTask(interfaceAddress);
            }
            if (eligibleInterfaceAddresses.isEmpty()) {
                log.warn("No eligible network adapter found for UDP discovery. useBroadcast={}", useBroadcast);
            }
        } catch (SocketException e) {
            log.error(e.getMessage());
        }
    }

    /**
     * Find all IPv4 interfaces that can be used for UDP discovery.
     *
     * @return eligible interface addresses
     */
    private List<InterfaceAddress> getEligibleInterfaceAddresses() throws SocketException {
        List<InterfaceAddress> interfaceAddresses = new ArrayList<>();
        Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
        while (interfaces.hasMoreElements()) {
            NetworkInterface networkInterface = interfaces.nextElement();
            log.debug("Inspecting interface name={}, displayName={}, up={}, loopback={}, virtual={}",
                    networkInterface.getName(), networkInterface.getDisplayName(), networkInterface.isUp(),
                    networkInterface.isLoopback(), networkInterface.isVirtual());
            if (!isEligibleNetworkInterface(networkInterface)) {
                log.debug("Skipping interface {} because it is not eligible for UDP discovery", networkInterface.getDisplayName());
                continue;
            }
            log.debug("Network adapter candidate={}", networkInterface.getDisplayName());
            for (InterfaceAddress interfaceAddress : networkInterface.getInterfaceAddresses()) {
                InetAddress address = interfaceAddress.getAddress();
                log.debug("Inspecting interface address ip={}, broadcast={}, prefixLength={}",
                        address != null ? address.getHostAddress() : "null",
                        interfaceAddress.getBroadcast(),
                        interfaceAddress.getNetworkPrefixLength());
                if (!(address instanceof Inet4Address)) {
                    log.debug("Skipping interface address {} because it is not IPv4",
                            address != null ? address.getHostAddress() : "null");
                    continue;
                }
                // A unicast satellite can use an interface that has no broadcast address.
                interfaceAddresses.add(interfaceAddress);
            }
        }
        return interfaceAddresses;
    }

    /**
     * Find the source address selected by the operating system for the UDP destination.
     * Connecting a wildcard socket lets the operating system choose the source without sending a datagram.
     *
     * @param targetIp destination address
     * @return selected local address, or {@code null} if the socket cannot resolve the route
     */
    private InetAddress routeSource(String targetIp) {
        try (DatagramSocket probe = new DatagramSocket()) {
            probe.connect(new InetSocketAddress(targetIp, Constants.UDP_BROADCAST_PORT));
            return probe.getLocalAddress();
        } catch (SocketException | IllegalArgumentException e) {
            log.debug("Unable to resolve UDP route to {}: {}", targetIp, e.getMessage());
            return null;
        }
    }

    /**
     * Resolve the discovery destination for the main device on a candidate interface.
     *
     * @param candidate local interface address under consideration
     * @param staticIp configured address of the main device
     * @param useBroadcast whether to use the subnet broadcast address
     * @return destination for this interface, or {@code null} if no broadcast address exists or the unicast route uses a different source
     * @throws UnknownHostException if the selected static address cannot be resolved
     */
    private InetAddress mainDiscoveryTarget(InterfaceAddress candidate, String staticIp, boolean useBroadcast) throws UnknownHostException {
        if (useBroadcast) {
            return candidate.getBroadcast();
        }
        return candidate.getAddress().equals(routeSource(staticIp)) ? InetAddress.getByName(staticIp) : null;
    }

    /**
     * Send a UDP packet using the given local interface as source address.
     *
     * @param interfaceAddress local interface used for the outgoing packet
     * @param packet           packet to send
     * @throws IOException if send fails
     */
    private void sendFromInterface(InterfaceAddress interfaceAddress, DatagramPacket packet) throws IOException {
        InetAddress localAddress = interfaceAddress != null ? interfaceAddress.getAddress() : null;
        if (localAddress instanceof Inet4Address) {
            try (DatagramSocket interfaceSocket = new DatagramSocket(new InetSocketAddress(localAddress, 0))) {
                interfaceSocket.setBroadcast(true);
                log.trace("Sending UDP packet from localIp={} to targetIp={}", localAddress.getHostAddress(), packet.getAddress().getHostAddress());
                interfaceSocket.send(packet);
                return;
            }
        }
        socket.send(packet);
    }

    /**
     *
     * @param interfaceAddress local interface used for the outgoing packet
     * @param packet           packet to send
     */
    public void sendTcpPing(InterfaceAddress interfaceAddress, DatagramPacket packet) {
        boolean deviceFound = GuiSingleton.getInstance().deviceTableData != null
                && GuiSingleton.getInstance().deviceTableData.stream()
                .anyMatch(d -> d.getDeviceIP().equals(packet.getAddress().getHostAddress()));
        if (!deviceFound) {
            CommonUtility.delaySeconds(() -> {
                boolean isPresentNow = GuiSingleton.getInstance().deviceTableData != null
                        && GuiSingleton.getInstance().deviceTableData.stream()
                        .anyMatch(d -> d.getDeviceIP().equals(packet.getAddress().getHostAddress()));
                String targetIp = packet.getAddress().getHostAddress();
                if (!isPresentNow && interfaceAddress.getAddress().equals(routeSource(targetIp))) {
                    String localIp = interfaceAddress.getAddress().getHostAddress();
                    TcpResponse tcpResponse = TcpClient.httpGet(localIp, Constants.HTTP_SET_IP, targetIp);
                    log.debug("TCP ping to {} advertising localIp={} returned {}", targetIp, localIp, tcpResponse.getErrorCode());
                }
            }, 10);
        }
    }

    /**
     * Validate a network interface before using it for discovery.
     *
     * @param networkInterface interface to check
     * @return true if the interface can be used
     */
    private boolean isEligibleNetworkInterface(NetworkInterface networkInterface) throws SocketException {
        if (!networkInterface.isUp()) {
            log.debug("Interface {} excluded because it is down", networkInterface.getDisplayName());
            return false;
        }
        if (networkInterface.isLoopback()) {
            log.debug("Interface {} excluded because it is loopback", networkInterface.getDisplayName());
            return false;
        }
        if (networkInterface.isVirtual()) {
            log.debug("Interface {} excluded because it is virtual", networkInterface.getDisplayName());
            return false;
        }
        if (networkInterface.isPointToPoint()) {
            log.debug("Interface {} excluded because it is point-to-point", networkInterface.getDisplayName());
            return false;
        }
        if (interfaceMatchesExcludedKeywords(networkInterface)) {
            log.debug("Interface {} excluded because it matches the interface exclusion list", networkInterface.getDisplayName());
            return false;
        }
        return networkInterface.isUp()
                && !networkInterface.isLoopback()
                && !networkInterface.isVirtual()
                && !networkInterface.isPointToPoint()
                && !interfaceMatchesExcludedKeywords(networkInterface);
    }

    /**
     * Send device name to GW. If the device name is the one used by the GW device,
     * GW will use the Firefly Luciferin IP for the next communications.
     *
     * @param interfaceAddress inet address
     */
    private void setIpTask(InterfaceAddress interfaceAddress) {
        // Send device name every 2 seconds
        ScheduledExecutorService udpIpExecutorService = Executors.newScheduledThreadPool(1);
        Runnable setIpTask = () -> {
            try {
                if (!isSocketAvailable()) {
                    udpIpExecutorService.shutdown();
                    return;
                }
                DatagramPacket broadCastPing;
                // Send the name of the device where Firefly wants to connect
                if (!Constants.SERIAL_PORT_AUTO.equals(MainSingleton.getInstance().config.getOutputDevice())) {
                    if (MainSingleton.getInstance().config.getSatellites() != null) {
                        String staticIp = MainSingleton.getInstance().config.getStaticGlowWormIp();
                        boolean useBroadcast = !NetworkManager.isValidIp(staticIp);
                        InetAddress target = mainDiscoveryTarget(interfaceAddress, staticIp, useBroadcast);
                        if (target != null) {
                            String prefix = useBroadcast ? Constants.UDP_DEVICE_NAME : Constants.UDP_DEVICE_NAME_STATIC;
                            broadCastPing = getDatagramPacket(prefix, MainSingleton.getInstance().config.getOutputDevice(), target);
                            sendFromInterface(interfaceAddress, broadCastPing);
                            if (!useBroadcast) {
                                sendTcpPing(interfaceAddress, broadCastPing);
                            }
                        }
                        for (Map.Entry<String, Satellite> sat : MainSingleton.getInstance().config.getSatellites().entrySet()) {
                            if (!interfaceAddress.getAddress().equals(routeSource(sat.getValue().getDeviceIp()))) {
                                log.trace("Skipping UDP satellite device-name packet from interfaceIp={} to satelliteIp={} because route does not use this interface",
                                        interfaceAddress.getAddress() != null ? interfaceAddress.getAddress().getHostAddress() : "unknown",
                                        sat.getValue().getDeviceIp());
                                continue;
                            }
                            broadCastPing = getDatagramPacket(Constants.UDP_DEVICE_NAME_STATIC, sat.getValue().getDeviceIp(), InetAddress.getByName(sat.getValue().getDeviceIp()));
                            log.trace("Sending UDP satellite device-name packet from interfaceIp={} to satelliteIp={}",
                                    interfaceAddress.getAddress() != null ? interfaceAddress.getAddress().getHostAddress() : "unknown",
                                    sat.getValue().getDeviceIp());
                            sendFromInterface(interfaceAddress, broadCastPing);
                            if (!useBroadcast) {
                                sendTcpPing(interfaceAddress, broadCastPing);
                            }
                        }
                    }
                }
            } catch (Exception e) {
                log.error(e.getMessage());
            }
        };
        udpIpExecutorService.scheduleAtFixedRate(setIpTask, 0, 2, TimeUnit.SECONDS);
    }

    /**
     * Send a broadcast PING every second to the correct Network Adapter on the correct broadcast address
     * This is needed on some routers that blocks UDP traffic when there is no bidirectional traffic.
     * Glow Worm receives the PING and uses the IP from the Firefly instance for next communications.
     *
     * @param interfaceAddress inet address
     */
    private void pingTask(InterfaceAddress interfaceAddress) {
        // PING broadcast every seconds
        ScheduledExecutorService udpBrExecutorService = Executors.newScheduledThreadPool(1);
        Runnable pingTask = () -> {
            try {
                if (!isSocketAvailable()) {
                    udpBrExecutorService.shutdown();
                    return;
                }
                DatagramPacket broadCastPing;
                if (MainSingleton.getInstance().config.getSatellites() != null) {
                    String staticIp = MainSingleton.getInstance().config.getStaticGlowWormIp();
                    boolean useBroadcast = !NetworkManager.isValidIp(staticIp);
                    InetAddress target = mainDiscoveryTarget(interfaceAddress, staticIp, useBroadcast);
                    if (target != null) {
                        String pingIp = useBroadcast ? target.getHostAddress() : interfaceAddress.getAddress().getHostAddress();
                        broadCastPing = getDatagramPacket(Constants.UDP_PING, pingIp, target);
                        sendDiscoveryPing(interfaceAddress, broadCastPing);
                    }
                    for (Map.Entry<String, Satellite> sat : MainSingleton.getInstance().config.getSatellites().entrySet()) {
                        if (!interfaceAddress.getAddress().equals(routeSource(sat.getValue().getDeviceIp()))) {
                            log.trace("Skipping UDP ping from interfaceIp={} to satelliteIp={} because route does not use this interface",
                                    interfaceAddress.getAddress() != null ? interfaceAddress.getAddress().getHostAddress() : "unknown",
                                    sat.getValue().getDeviceIp());
                            continue;
                        }
                        broadCastPing = getDatagramPacket(Constants.UDP_PING, interfaceAddress.getAddress().toString().substring(1), InetAddress.getByName(sat.getValue().getDeviceIp()));
                        log.trace("Sending UDP ping from interfaceIp={} to satelliteIp={}",
                                interfaceAddress.getAddress() != null ? interfaceAddress.getAddress().getHostAddress() : "unknown",
                                sat.getValue().getDeviceIp());
                        sendFromInterface(interfaceAddress, broadCastPing);
                    }
                }
            } catch (Exception e) {
                log.error(e.getMessage());
            }
        };
        udpBrExecutorService.scheduleAtFixedRate(pingTask, 0, 1, TimeUnit.SECONDS);
    }

    /**
     * Preserve per-interface discovery and additionally announce the main listening port.
     * Glow Worm sends status to port 5001 regardless of the sender's ephemeral port.
     * Some firewalls require outgoing broadcast traffic from that listening port.
     * Only PING uses this compatibility path: device name messages must retain their
     * explicitly bound source address, and secondary instances receive via the relay.
     */
    void sendDiscoveryPing(InterfaceAddress interfaceAddress, DatagramPacket packet) throws IOException {
        sendFromInterface(interfaceAddress, packet);
        if (socket.getLocalPort() == Constants.UDP_BROADCAST_PORT
                && packet.getPort() == Constants.UDP_BROADCAST_PORT
                && packet.getAddress().equals(interfaceAddress.getBroadcast())) {
            try {
                socket.send(packet);
            } catch (IOException e) {
                // The per nterface packet was already sent. A failed compatibility announcement must not prevent the subsequent satellite pings.
                log.debug("Unable to send discovery PING from the listening port: {}", e.getMessage());
            }
        }
    }

    /**
     * Set Ip datagram packet
     *
     * @param outputDevice device name
     * @param deviceIp     device IP for communication
     * @return datagram packet to use for sending the msg
     */
    private DatagramPacket getDatagramPacket(String prefix, String outputDevice, InetAddress deviceIp) {
        byte[] bufferBroadcastPing;
        DatagramPacket broadCastPing;
        String udpMsg;
        udpMsg = (prefix + outputDevice);
        bufferBroadcastPing = udpMsg.getBytes();
        log.trace(udpMsg);
        broadCastPing = new DatagramPacket(bufferBroadcastPing, bufferBroadcastPing.length,
                deviceIp, Constants.UDP_BROADCAST_PORT);
        return broadCastPing;
    }

    /**
     * Share received broadcast with other Firefly Luciferin instances
     *
     * @param received received brodcast
     */
    private void shareBroadCastToOtherInstances(String received) {
        if (!MainSingleton.getInstance().config.isMultiScreenSingleDevice() && MainSingleton.getInstance().whoAmI == 1 && MainSingleton.getInstance().config.getMultiMonitor() >= 2) {
            shareBroadCastToOtherInstance(received.getBytes(), Constants.UDP_BROADCAST_PORT_2);
            log.trace("Sharing to instance 2 ={}", received);
        }
        if (!MainSingleton.getInstance().config.isMultiScreenSingleDevice() && MainSingleton.getInstance().whoAmI == 1 && MainSingleton.getInstance().config.getMultiMonitor() == 3) {
            shareBroadCastToOtherInstance(received.getBytes(), Constants.UDP_BROADCAST_PORT_3);
            log.trace("Sharing to instance 3 ={}", received);
        }
    }

    /**
     * Share received broadcast with other Firefly Luciferin instance
     *
     * @param bufferBroadcastPing message received on the main broadcast port from the devices
     * @param broadcastPort       boradcast to where to share the received msg
     */
    @SuppressWarnings("Duplicates")
    void shareBroadCastToOtherInstance(byte[] bufferBroadcastPing, int broadcastPort) {
        if (!isSocketAvailable()) {
            return;
        }
        String staticIp = MainSingleton.getInstance().config.getStaticGlowWormIp();
        boolean staticDiscovery = NetworkManager.isValidIp(staticIp);
        InetAddress localSource = staticDiscovery ? routeSource(staticIp) : null;
        for (InterfaceAddress candidate : eligibleInterfaceAddresses) {
            InetAddress broadcast = candidate.getBroadcast();
            if (broadcast == null || (staticDiscovery && !candidate.getAddress().equals(localSource))) {
                continue;
            }
            DatagramPacket packet = new DatagramPacket(bufferBroadcastPing, bufferBroadcastPing.length, broadcast, broadcastPort);
            try {
                sendFromInterface(candidate, packet);
                if (staticDiscovery) {
                    return;
                }
            } catch (IOException e) {
                log.debug("Unable to relay to {} on port {}: {}", broadcast, broadcastPort, e.getMessage());
            }
        }
        // Secondary instances listen locally even if the device route is down or has no broadcast.
        if (staticDiscovery) {
            try {
                socket.send(new DatagramPacket(bufferBroadcastPing, bufferBroadcastPing.length, InetAddress.getLoopbackAddress(), broadcastPort));
            } catch (IOException e) {
                log.error("Unable to relay to local instance on port {}: {}", broadcastPort, e.getMessage());
            }
        }
    }
}
