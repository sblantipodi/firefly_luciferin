/*
  UdpServerDiscoveryTest.java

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
import org.dpsoftware.gui.GuiSingleton;
import org.dpsoftware.gui.elements.Satellite;
import org.dpsoftware.managers.dto.TcpResponse;
import org.dpsoftware.utilities.CommonUtility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.awt.*;
import java.io.IOException;
import java.lang.reflect.Method;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UdpServerDiscoveryTest {

    private UdpServer server;
    private InterfaceAddress networkAddress;
    private InetAddress localAddress;
    private InetAddress broadcastAddress;

    @BeforeEach
    void setUp() throws Exception {
        localAddress = InetAddress.getByName("192.168.0.110");
        broadcastAddress = InetAddress.getByName("192.168.0.255");
        server = mock(UdpServer.class, CALLS_REAL_METHODS);
        server.socket = mock(DatagramSocket.class);
        when(server.socket.getLocalPort()).thenReturn(Constants.UDP_BROADCAST_PORT);
        networkAddress = mock(InterfaceAddress.class);
        when(networkAddress.getAddress()).thenReturn(localAddress);
        when(networkAddress.getBroadcast()).thenReturn(broadcastAddress);
    }

    @ParameterizedTest
    @ValueSource(ints = {5001, 5002, 5003})
    void keepsInterfaceBoundPingForEveryInstanceAndAddsCompatibilityPingOnlyForMain(int port) throws Exception {
        when(server.socket.getLocalPort()).thenReturn(port);
        DatagramPacket packet = ping(broadcastAddress);
        try (var sockets = mockConstruction(DatagramSocket.class, (socket, context) ->
                assertEquals(List.of(new InetSocketAddress(localAddress, 0)), context.arguments()))) {
            server.sendDiscoveryPing(networkAddress, packet);
            assertEquals(1, sockets.constructed().size());
            DatagramSocket interfaceSocket = sockets.constructed().getFirst();
            verify(interfaceSocket).setBroadcast(true);
            verify(interfaceSocket).send(packet);
            verify(interfaceSocket).close();
            verify(server.socket, times(port == 5001 ? 1 : 0)).send(packet);
            verify(server.socket, never()).close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"192.168.0.56", "192.168.50.56", "10.8.0.56"})
    void explicitTargetsKeepExistingUnicastPath(String targetIp) throws Exception {
        DatagramPacket packet = ping(InetAddress.getByName(targetIp));
        try (var sockets = mockConstruction(DatagramSocket.class)) {
            server.sendDiscoveryPing(networkAddress, packet);
            verify(sockets.constructed().getFirst()).send(packet);
            verify(server.socket, never()).send(any());
        }
    }

    @Test
    void interfaceWithoutBroadcastDoesNotUseCompatibilityPath() throws Exception {
        when(networkAddress.getBroadcast()).thenReturn(null);
        DatagramPacket packet = ping(InetAddress.getByName("10.8.0.56"));
        try (var sockets = mockConstruction(DatagramSocket.class)) {
            server.sendDiscoveryPing(networkAddress, packet);
            verify(sockets.constructed().getFirst()).send(packet);
            verify(server.socket, never()).send(any());
        }
    }

    @Test
    void compatibilityFailureDoesNotEscapeAfterSuccessfulInterfaceSend() throws Exception {
        doThrow(new IOException("blocked compatibility broadcast")).when(server.socket).send(any());
        DatagramPacket packet = ping(broadcastAddress);
        try (var sockets = mockConstruction(DatagramSocket.class)) {
            assertDoesNotThrow(() -> server.sendDiscoveryPing(networkAddress, packet));
            verify(sockets.constructed().getFirst()).send(packet);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {5002, 5003})
    void relayRetainsExplicitSourceOnEachInterface(int targetPort) throws Exception {
        InetAddress otherLocal = InetAddress.getByName("192.168.50.10");
        InetAddress otherBroadcast = InetAddress.getByName("192.168.50.255");
        InterfaceAddress other = mock(InterfaceAddress.class);
        when(other.getAddress()).thenReturn(otherLocal);
        when(other.getBroadcast()).thenReturn(otherBroadcast);
        server.eligibleInterfaceAddresses = List.of(networkAddress, other);
        byte[] payload = "device-status".getBytes(StandardCharsets.UTF_8);
        try (var singleton = mockStatic(MainSingleton.class);
             var sockets = mockConstruction(DatagramSocket.class, (socket, context) ->
                assertEquals(new InetSocketAddress(context.getCount() == 1 ? localAddress : otherLocal, 0), context.arguments().getFirst()))) {
            singleton.when(MainSingleton::getInstance).thenReturn(configuredMain());
            server.shareBroadCastToOtherInstance(payload, targetPort);
            assertEquals(2, sockets.constructed().size());
            for (int index = 0; index < 2; index++) {
                ArgumentCaptor<DatagramPacket> packet = ArgumentCaptor.forClass(DatagramPacket.class);
                verify(sockets.constructed().get(index)).send(packet.capture());
                assertEquals(targetPort, packet.getValue().getPort());
                assertEquals(index == 0 ? broadcastAddress : otherBroadcast, packet.getValue().getAddress());
                assertArrayEquals(payload, packet.getValue().getData());
            }
            verify(server.socket, never()).send(any());
        }
    }

    /**
     * Verify that static discovery relays follow route changes and use loopback while the route is unavailable.
     *
     * @throws Exception if the test addresses or sockets cannot be set up
     */
    @Test
    void staticRelayFollowsTheCurrentRouteAcrossLossAndRecovery() throws Exception {
        MainSingleton main = configuredMain();
        main.config.setStaticGlowWormIp("192.168.0.56");
        byte[] status = "device-status".getBytes(StandardCharsets.UTF_8);
        InetAddress otherLocal = InetAddress.getByName("192.168.50.110");
        InetAddress otherBroadcast = InetAddress.getByName("192.168.50.255");
        InterfaceAddress other = mock(InterfaceAddress.class);
        when(other.getAddress()).thenReturn(otherLocal);
        when(other.getBroadcast()).thenReturn(otherBroadcast);
        NetworkInterface lan = mock(NetworkInterface.class);
        when(lan.isUp()).thenReturn(true);
        when(lan.getInterfaceAddresses()).thenReturn(List.of(networkAddress, other));
        var route = new AtomicReference<InetAddress>();
        List<InetAddress> destinations = new ArrayList<>();
        try (var singleton = mockStatic(MainSingleton.class);
             var interfaces = mockStatic(NetworkInterface.class);
             var executors = mockStatic(Executors.class);
             var sockets = mockConstruction(DatagramSocket.class, (socket, context) -> {
                 doAnswer(call -> {
                     if (route.get() == null) {
                         throw new SocketException("No route to device");
                     }
                     return null;
                 }).when(socket).connect(any(SocketAddress.class));
                 when(socket.getLocalAddress()).thenAnswer(call -> route.get());
                 doAnswer(call -> {
                     DatagramPacket packet = call.getArgument(0);
                     destinations.add(packet.getAddress());
                     return null;
                 }).when(socket).send(any());
             })) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            interfaces.when(NetworkInterface::getNetworkInterfaces).thenReturn(Collections.enumeration(List.of(lan)));
            executors.when(() -> Executors.newScheduledThreadPool(1)).thenReturn(mock(ScheduledExecutorService.class));
            server.broadcastToCorrectNetworkAdapter();
            for (InetAddress source : Arrays.asList(null, localAddress, null, otherLocal)) {
                route.set(source);
                server.shareBroadCastToOtherInstance(status, Constants.UDP_BROADCAST_PORT_2);
            }
            assertEquals(List.of(broadcastAddress, otherBroadcast), destinations);
            ArgumentCaptor<DatagramPacket> local = ArgumentCaptor.forClass(DatagramPacket.class);
            verify(server.socket, times(2)).send(local.capture());
            for (DatagramPacket packet : local.getAllValues()) {
                assertTrue(packet.getAddress().isLoopbackAddress());
                assertEquals(Constants.UDP_BROADCAST_PORT_2, packet.getPort());
                assertArrayEquals(status, packet.getData());
            }
        }
    }

    /**
     * Verify that a secondary instance receives a datagram over loopback when the selected route has no broadcast address.
     *
     * @throws Exception if the test addresses or sockets cannot be set up
     */
    @Test
    void staticRelayReachesLocalListenerOnRouteWithoutBroadcast() throws Exception {
        MainSingleton main = configuredMain();
        main.config.setStaticGlowWormIp("127.0.0.1");
        InterfaceAddress unicastOnly = mock(InterfaceAddress.class);
        when(unicastOnly.getAddress()).thenReturn(InetAddress.getByName("127.0.0.1"));
        server.eligibleInterfaceAddresses = List.of(unicastOnly);
        try (var singleton = mockStatic(MainSingleton.class);
             DatagramSocket sender = new DatagramSocket();
             DatagramSocket receiver = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            server.socket = sender;
            byte[] status = "device-status".getBytes(StandardCharsets.UTF_8);
            server.shareBroadCastToOtherInstance(status, receiver.getLocalPort());

            receiver.setSoTimeout(2000);
            DatagramPacket packet = new DatagramPacket(new byte[64], 64);
            receiver.receive(packet);
            assertTrue(packet.getAddress().isLoopbackAddress());
            assertEquals("device-status", payload(packet));
        }
    }

    /**
     * Verify that a failed relay on one interface does not prevent delivery on the next interface.
     *
     * @throws Exception if the test addresses or sockets cannot be set up
     */
    @Test
    void failedBroadcastRelayOnFirstAdapterStillSendsOnSecond() throws Exception {
        InetAddress secondBroadcast = InetAddress.getByName("192.168.50.255");
        InterfaceAddress second = mock(InterfaceAddress.class);
        InetAddress secondLocal = InetAddress.getByName("192.168.50.110");
        when(second.getAddress()).thenReturn(secondLocal);
        when(second.getBroadcast()).thenReturn(secondBroadcast);
        server.eligibleInterfaceAddresses = List.of(networkAddress, second);
        try (var singleton = mockStatic(MainSingleton.class);
             var sockets = mockConstruction(DatagramSocket.class, (socket, context) -> {
                 if (context.getCount() == 1) {
                     doThrow(new SocketException("Interface went down")).when(socket).send(any());
                 }
             })) {
            singleton.when(MainSingleton::getInstance).thenReturn(configuredMain());
            server.shareBroadCastToOtherInstance(new byte[]{1}, Constants.UDP_BROADCAST_PORT_3);
            ArgumentCaptor<DatagramPacket> sent = ArgumentCaptor.forClass(DatagramPacket.class);
            verify(sockets.constructed().get(1)).send(sent.capture());
            assertEquals(secondBroadcast, sent.getValue().getAddress());
            assertEquals(Constants.UDP_BROADCAST_PORT_3, sent.getValue().getPort());
            verify(server.socket, never()).send(any());
        }
    }

    /**
     * Verify that the delayed HTTP fallback advertises the source address only while its route is current.
     *
     * @throws Exception if the test addresses or sockets cannot be set up
     */
    @Test
    void delayedHttpFallbackOnlyAdvertisesTheAddressStillOnTheRoute() throws Exception {
        DatagramPacket packet = ping(InetAddress.getByName("192.168.0.56"));
        InetAddress otherLocal = InetAddress.getByName("192.168.50.110");
        ArgumentCaptor<Runnable> delayed = ArgumentCaptor.forClass(Runnable.class);
        var route = new AtomicReference<>(localAddress);
        try (var gui = mockStatic(GuiSingleton.class);
             var delays = mockStatic(CommonUtility.class);
             var http = mockStatic(TcpClient.class);
             var sockets = mockConstruction(DatagramSocket.class, (socket, context) ->
                     when(socket.getLocalAddress()).thenAnswer(call -> route.get()))) {
            gui.when(GuiSingleton::getInstance).thenReturn(new GuiSingleton());
            http.when(() -> TcpClient.httpGet(anyString(), anyString(), anyString())).thenReturn(new TcpResponse());
            server.sendTcpPing(networkAddress, packet);
            delays.verify(() -> CommonUtility.delaySeconds(delayed.capture(), eq(10L)));
            route.set(otherLocal);
            delayed.getValue().run();
            http.verifyNoInteractions();

            route.set(localAddress);
            delayed.getValue().run();
            http.verify(() -> TcpClient.httpGet(localAddress.getHostAddress(), Constants.HTTP_SET_IP, "192.168.0.56"));
        }
    }

    @Test
    void scheduledPingStillSendsSatellitePingWhenCompatibilityBroadcastFails() throws Exception {
        MainSingleton main = configuredMain();
        main.config.getSatellites().put("satellite", new Satellite("", "", "", "192.168.50.56", "satellite", ""));
        doThrow(new IOException("blocked compatibility broadcast")).when(server.socket).send(any());
        try (var sockets = mockConstruction(DatagramSocket.class, (socket, context) ->
                when(socket.getLocalAddress()).thenReturn(localAddress))) {
            runScheduledTask("pingTask", main);
            // Existing flow: bound main send, satellite route probe, bound satellite send.
            assertEquals(3, sockets.constructed().size());
            ArgumentCaptor<DatagramPacket> sent = ArgumentCaptor.forClass(DatagramPacket.class);
            verify(sockets.constructed().get(2)).send(sent.capture());
            assertEquals(InetAddress.getByName("192.168.50.56"), sent.getValue().getAddress());
            assertEquals(Constants.UDP_BROADCAST_PORT, sent.getValue().getPort());
            assertEquals("PING192.168.0.110", payload(sent.getValue()));
        }
    }

    /**
     * Checks GlowStream and text discovery routes when a VPN adapter is enumerated first.
     *
     * @throws Exception if the test addresses or sockets cannot be set up
     */
    @Test
    void streamAndStaticDiscoveryUseEachDevicesRouteWhenVpnIsEnumeratedFirst() throws Exception {
        MainSingleton main = configuredMain();
        String mainIp = "192.168.0.56";
        String satelliteIp = "192.168.50.56";
        main.config.setStaticGlowWormIp(mainIp);
        main.config.getSatellites().put("satellite", new Satellite("", "", "", satelliteIp, "satellite", ""));
        InetAddress satelliteLocal = InetAddress.getByName("192.168.50.110");
        Map<String, InetAddress> routes = Map.of(mainIp, localAddress, satelliteIp, satelliteLocal);
        List<NetworkInterface> adapters = List.of(adapter("26.90.176.251"), adapter(localAddress.getHostAddress()),
                adapter(satelliteLocal.getHostAddress()));
        List<String> sent = new ArrayList<>();
        ScheduledExecutorService executor = mock(ScheduledExecutorService.class);
        doNothing().when(server).sendTcpPing(any(), any());

        try (var singleton = mockStatic(MainSingleton.class);
             var interfaces = mockStatic(NetworkInterface.class);
             var executors = mockStatic(Executors.class);
             var sockets = mockConstruction(DatagramSocket.class, (socket, context) ->
                     simulateRouting(socket, context.arguments(), routes, sent))) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            interfaces.when(NetworkInterface::getNetworkInterfaces).thenAnswer(call -> Collections.enumeration(adapters));
            executors.when(() -> Executors.newScheduledThreadPool(1)).thenReturn(executor);
            for (String targetIp : routes.keySet()) {
                try (UdpClient client = new UdpClient(targetIp)) {
                    assertTrue(client.manageStream(new Color[]{Color.BLUE}, 255));
                }
            }
            server.broadcastToCorrectNetworkAdapter();
            ArgumentCaptor<Runnable> tasks = ArgumentCaptor.forClass(Runnable.class);
            verify(executor, atLeastOnce()).scheduleAtFixedRate(tasks.capture(), eq(0L), anyLong(), eq(TimeUnit.SECONDS));
            tasks.getAllValues().forEach(Runnable::run);

            String mainPath = localAddress.getHostAddress() + ">" + mainIp + " ";
            String satPath = satelliteLocal.getHostAddress() + ">" + satelliteIp + " ";
            List<String> expected = List.of(mainPath + Constants.UDP_PING + localAddress.getHostAddress(),
                    mainPath + Constants.UDP_DEVICE_NAME_STATIC + main.config.getOutputDevice(),
                    satPath + Constants.UDP_PING + satelliteLocal.getHostAddress(),
                    satPath + Constants.UDP_DEVICE_NAME_STATIC + satelliteIp, mainPath + "frame", satPath + "frame");
            assertEquals(expected.stream().sorted().toList(), sent.stream().sorted().toList());
        }
    }

    /**
     * Simulates route selection and checks binary stream packets separately from text discovery.
     * An explicit bind pins the source address. Wildcard sockets use the route to the destination.
     *
     * @param socket    mock socket whose routing behavior is configured
     * @param arguments arguments passed to the socket constructor
     * @param routes    mapping from destination IP to the source address chosen by the operating system
     * @param sent      records of sent datagrams, including their source, destination, and payload
     * @throws Exception if the mock socket cannot be configured
     */
    private void simulateRouting(DatagramSocket socket, List<?> arguments, Map<String, InetAddress> routes,
                                 List<String> sent) throws Exception {
        InetSocketAddress bound = arguments.isEmpty() ? null : (InetSocketAddress) arguments.getFirst();
        AtomicReference<InetAddress> local = new AtomicReference<>(bound == null ? null : bound.getAddress());
        doAnswer(call -> {
            InetSocketAddress source = call.getArgument(0);
            local.set(source.getAddress());
            return null;
        }).when(socket).bind(any(SocketAddress.class));
        doAnswer(call -> {
            InetSocketAddress target = call.getArgument(0);
            local.compareAndSet(null, routes.get(target.getAddress().getHostAddress()));
            return null;
        }).when(socket).connect(any(SocketAddress.class));
        when(socket.getLocalAddress()).thenAnswer(call -> local.get());
        doAnswer(call -> {
            DatagramPacket packet = call.getArgument(0);
            String targetIp = packet.getAddress().getHostAddress();
            InetAddress source = local.get() == null ? routes.get(targetIp) : local.get();
            String data;
            if (packet.getPort() == Constants.UDP_PORT) {
                assertArrayEquals(HexFormat.of().parseHex("4450530101ff000101000000ff"),
                        Arrays.copyOfRange(packet.getData(), packet.getOffset(), packet.getOffset() + packet.getLength()));
                data = "frame";
            } else {
                assertEquals(Constants.UDP_BROADCAST_PORT, packet.getPort());
                data = payload(packet);
            }
            sent.add(source.getHostAddress() + ">" + targetIp + " " + data);
            return null;
        }).when(socket).send(any());
    }

    /**
     * Create an active mock adapter with one IPv4 address and no broadcast address.
     *
     * @param ip local IPv4 address assigned to the adapter
     * @return adapter with the specified local address
     * @throws Exception if the test address cannot be resolved
     */
    private NetworkInterface adapter(String ip) throws Exception {
        InterfaceAddress address = mock(InterfaceAddress.class);
        InetAddress local = InetAddress.getByName(ip);
        when(address.getAddress()).thenReturn(local);
        NetworkInterface adapter = mock(NetworkInterface.class);
        when(adapter.isUp()).thenReturn(true);
        when(adapter.getInterfaceAddresses()).thenReturn(List.of(address));
        return adapter;
    }

    /**
     * Verify that broadcast discovery still sends unicast discovery to satellites on interfaces without a broadcast address.
     *
     * @throws Exception if the test addresses or sockets cannot be set up
     */
    @Test
    void satelliteOnInterfaceWithoutBroadcastStillReceivesUnicastDiscovery() throws Exception {
        MainSingleton main = configuredMain();
        String satelliteIp = "10.8.0.56";
        main.config.getSatellites().put("satellite", new Satellite("", "", "", satelliteIp, "satellite", ""));
        NetworkInterface nic = adapter(localAddress.getHostAddress());
        List<String> sent = new ArrayList<>();
        ScheduledExecutorService executor = mock(ScheduledExecutorService.class);
        try (var singleton = mockStatic(MainSingleton.class);
             var interfaces = mockStatic(NetworkInterface.class);
             var executors = mockStatic(Executors.class);
             var sockets = mockConstruction(DatagramSocket.class, (socket, context) ->
                     simulateRouting(socket, context.arguments(), Map.of(satelliteIp, localAddress), sent))) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            interfaces.when(NetworkInterface::getNetworkInterfaces).thenReturn(Collections.enumeration(List.of(nic)));
            executors.when(() -> Executors.newScheduledThreadPool(1)).thenReturn(executor);
            server.broadcastToCorrectNetworkAdapter();
            ArgumentCaptor<Runnable> tasks = ArgumentCaptor.forClass(Runnable.class);
            verify(executor, atLeastOnce()).scheduleAtFixedRate(tasks.capture(), eq(0L), anyLong(), eq(TimeUnit.SECONDS));
            tasks.getAllValues().forEach(Runnable::run);

            String path = localAddress.getHostAddress() + ">" + satelliteIp + " ";
            assertEquals(List.of(path + Constants.UDP_PING + localAddress.getHostAddress(),
                    path + Constants.UDP_DEVICE_NAME_STATIC + satelliteIp), sent);
            verify(server.socket, never()).send(any());
        }
    }

    @Test
    void deviceNameTaskKeepsBoundSourceAndDoesNotUseListeningSocket() throws Exception {
        try (var sockets = mockConstruction(DatagramSocket.class)) {
            runScheduledTask("setIpTask", configuredMain());
            assertEquals(1, sockets.constructed().size());
            ArgumentCaptor<DatagramPacket> sent = ArgumentCaptor.forClass(DatagramPacket.class);
            verify(sockets.constructed().getFirst()).send(sent.capture());
            assertEquals(broadcastAddress, sent.getValue().getAddress());
            assertEquals(Constants.UDP_DEVICE_NAME + "GW_ESP32_S3_2230", payload(sent.getValue()));
            verify(server.socket, never()).send(any());
        }
    }

    @Test
    void receivesFullDeviceStatusAfterShortDiscoveryPacket() throws Exception {
        InetAddress loopback = InetAddress.getLoopbackAddress();
        try (DatagramSocket receiver = new DatagramSocket(0, loopback);
             DatagramSocket sender = new DatagramSocket()) {
            receiver.setSoTimeout(2000);
            DatagramPacket incoming = UdpServer.newDiscoveryPacket();
            String shortPing = "PING192.168.1.255";
            String deviceStatus = """
                    {"state":"ON","color":{"r":255,"g":190,"b":140,"colorMode":1,"colorOrder":1},"color_mode":"rgb",\
                    "brightness":255,"effect":"solid","deviceName":"GLOW_WORM_ESP32_S3_2230","IP":"192.168.100.201",\
                    "dhcp":true,"wifi":100,"MAC":"AA:BB:CC:DD:EE:FF","ver":"6.0.0","framerate":59.94,"ldr":100,\
                    "relayPin":12,"relayInv":false,"sbPin":26,"ldrPin":34,"ledBuiltin":22,"baudrate":7,"board":"ESP32_S3",\
                    "matter":true,"lednum":"1024","gpio":18,"gpioClock":19,\
                    "mqttopic":"glowwormluciferin/ground-floor/living-room/display-backlight","whitetemp":100}""";
            assertTrue(deviceStatus.getBytes(StandardCharsets.UTF_8).length > 512);

            send(sender, receiver, shortPing);
            send(sender, receiver, deviceStatus);

            assertEquals(shortPing, UdpServer.receiveDatagram(receiver, incoming));
            assertEquals(deviceStatus, UdpServer.receiveDatagram(receiver, incoming));
        }
    }

    private void send(DatagramSocket sender, DatagramSocket receiver, String payload) throws IOException {
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        sender.send(new DatagramPacket(bytes, bytes.length, receiver.getLocalAddress(), receiver.getLocalPort()));
    }

    private MainSingleton configuredMain() {
        MainSingleton main = new MainSingleton();
        main.config = new Configuration();
        main.config.setStaticGlowWormIp("AUTO");
        main.config.setOutputDevice("GW_ESP32_S3_2230");
        return main;
    }

    private void runScheduledTask(String name, MainSingleton main) throws Exception {
        ScheduledExecutorService executor = mock(ScheduledExecutorService.class);
        try (var singleton = mockStatic(MainSingleton.class);
             var executors = mockStatic(Executors.class)) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            executors.when(() -> Executors.newScheduledThreadPool(1)).thenReturn(executor);
            Method method = UdpServer.class.getDeclaredMethod(name, InterfaceAddress.class);
            method.setAccessible(true);
            method.invoke(server, networkAddress);
            ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
            verify(executor).scheduleAtFixedRate(task.capture(), eq(0L), anyLong(), eq(TimeUnit.SECONDS));
            task.getValue().run();
        }
    }

    private DatagramPacket ping(InetAddress target) {
        byte[] bytes = (Constants.UDP_PING + broadcastAddress.getHostAddress()).getBytes(StandardCharsets.UTF_8);
        return new DatagramPacket(bytes, bytes.length, target, Constants.UDP_BROADCAST_PORT);
    }

    private String payload(DatagramPacket packet) {
        return new String(packet.getData(), packet.getOffset(), packet.getLength(), StandardCharsets.UTF_8);
    }
}
