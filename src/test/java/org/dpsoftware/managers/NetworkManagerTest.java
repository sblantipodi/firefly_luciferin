/*
  NetworkManagerTest.java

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
package org.dpsoftware.managers;

import javafx.application.Platform;
import org.dpsoftware.FireflyLuciferin;
import org.dpsoftware.LEDCoordinate;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.config.Configuration;
import org.dpsoftware.config.Constants;
import org.dpsoftware.config.Enums;
import org.dpsoftware.grabber.ColorFloat;
import org.dpsoftware.gui.GuiManager;
import org.dpsoftware.gui.elements.Satellite;
import org.dpsoftware.utilities.CommonUtility;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.awt.*;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for satellite output, MQTT connection state and IPv4 validation.
 */
class NetworkManagerTest {

    /**
     * Checks fractional source boundaries, a final non-black sample, direction and
     * the full-zone average before applying the destination LED's rounding offset.
     */
    @Test
    void resamplesFractionalZonesBeforeRoundingInStripOrder() {
        ColorFloat[] source = {new ColorFloat(0.25f, 0, 0), new ColorFloat(0, 1.5f, 0), new ColorFloat(0, 0, 3.75f)};
        Satellite satellite = new Satellite(Enums.PossibleZones.ENTIRE_SCREEN.getBaseI18n(),
                Enums.Direction.NORMAL.getBaseI18n(), "2", "", "", Enums.Algo.AVG_COLOR.getBaseI18n());
        ColorFloat left = new ColorFloat(0.25f * 2 / 3, 0.5f, 0);
        ColorFloat right = new ColorFloat(0, 0.5f, 2.5f);
        assertArrayEquals(new Color[]{right.toDitheredColor(0), left.toDitheredColor(1)},
                NetworkManager.ditherSatellite(source, satellite));
        satellite.setAlgo(Enums.Algo.AVG_ALL_COLOR.getBaseI18n());
        ColorFloat average = new ColorFloat(0.25f / 3, 0.5f, 1.25f);
        assertArrayEquals(new Color[]{average.toDitheredColor(0), average.toDitheredColor(1)},
                NetworkManager.ditherSatellite(source, satellite));
    }

    /**
     * An odd split must retain the final LED and continue the rounding sequence
     * across both halves without editing the saved satellite configuration.
     */
    @Test
    void ditheredSplitUsesOneSequenceAndKeepsOddLed() {
        MainSingleton main = new MainSingleton();
        main.config = new Configuration();
        main.config.setSplitBottomMargin("15%");
        main.config.setDefaultLedMatrix("test");
        LinkedHashMap<Integer, LEDCoordinate> matrix = new LinkedHashMap<>();
        for (var zone : new Enums.PossibleZones[]{Enums.PossibleZones.BOTTOM_RIGHT, Enums.PossibleZones.TOP,
                Enums.PossibleZones.BOTTOM_LEFT}) {
            LEDCoordinate led = new LEDCoordinate();
            led.setZone(zone.getBaseI18n());
            matrix.put(matrix.size() + 1, led);
        }
        main.config.setLedMatrix(Map.of("test", matrix));
        Satellite satellite = new Satellite(Enums.PossibleZones.BOTTOM.getBaseI18n(),
                Enums.Direction.INVERSE.getBaseI18n(), "5", "", "", Enums.Algo.AVG_COLOR.getBaseI18n());
        ColorFloat left = new ColorFloat(1.5f, 0, 0);
        ColorFloat right = new ColorFloat(0, 0, 1.5f);
        try (var singleton = mockStatic(MainSingleton.class)) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            Color[] actual = NetworkManager.ditherSatellite(new ColorFloat[]{right, ColorFloat.BLACK, left}, satellite);
            assertArrayEquals(new Color[]{left.toDitheredColor(0), left.toDitheredColor(1), right.toDitheredColor(2),
                    right.toDitheredColor(3), right.toDitheredColor(4)}, actual);
            assertEquals("5", satellite.getLedNum());
            assertEquals(Enums.PossibleZones.BOTTOM.getBaseI18n(), satellite.getZone());
        }
    }

    /**
     * Verifies that MQTT echoes preserve the normal brightness when night mode is disabled at 0%.
     *
     * @throws Exception if a command cannot be published or decoded
     */
    @Test
    void disablingNightModeRestoresBrightnessAfterMqttEcho() throws Exception {
        MainSingleton main = new MainSingleton();
        main.config = new Configuration();
        main.config.setBrightness(255);
        main.config.setFullFirmware(true);
        main.config.setWirelessStream(true);
        main.config.setMqttEnable(true);
        main.config.setNightModeFrom("11:00");
        main.config.setNightModeTo("11:00");
        main.config.setNightModeBrightness("20%");
        ManagerSingleton state = new ManagerSingleton();
        state.client = mock(MqttClient.class);
        try (var singleton = mockStatic(MainSingleton.class);
             var managers = mockStatic(ManagerSingleton.class);
             var utility = mockStatic(CommonUtility.class, CALLS_REAL_METHODS)) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            managers.when(ManagerSingleton::getInstance).thenReturn(state);
            utility.when(CommonUtility::getDeviceToUse).thenReturn(null);
            NetworkManager network = mock(NetworkManager.class, CALLS_REAL_METHODS);
            String topic = NetworkManager.getTopic(Constants.TOPIC_DEFAULT_MQTT);
            var commands = ArgumentCaptor.forClass(MqttMessage.class);

            FireflyLuciferin.checkForNightMode();
            verify(state.client).publish(eq(topic), commands.capture());
            MqttMessage reduced = commands.getValue();
            assertEquals(204, CommonUtility.JSON_MAPPER.readTree(reduced.getPayload()).path(Constants.MQTT_BRIGHTNESS).asInt());
            network.messageArrived(topic, reduced);

            main.config.setNightModeBrightness("0%");
            FireflyLuciferin.checkForNightMode();
            verify(state.client, times(2)).publish(eq(topic), commands.capture());
            MqttMessage restored = commands.getValue();
            assertEquals(255, CommonUtility.JSON_MAPPER.readTree(restored.getPayload()).path(Constants.MQTT_BRIGHTNESS).asInt());
            network.messageArrived(topic, reduced);
            assertEquals(255, main.config.getBrightness());

            network.messageArrived(topic, new MqttMessage("{\"brightness\":160}".getBytes(StandardCharsets.UTF_8)));
            assertEquals(160, main.config.getBrightness());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void mqttWarningTracksInitialFailureConnectionLossAndRecovery(boolean headless) throws Exception {
        MainSingleton main = new MainSingleton();
        main.headlessMode = headless;
        main.config = new Configuration();
        main.config.setMqttEnable(true);
        main.config.setMqttServer("tcp://localhost:1883");
        main.guiManager = mock(GuiManager.class);
        ManagerSingleton state = new ManagerSingleton();
        AtomicBoolean failConnect = new AtomicBoolean(true);
        AtomicBoolean failSubscribe = new AtomicBoolean(false);
        try (var singleton = mockStatic(MainSingleton.class);
             var managers = mockStatic(ManagerSingleton.class);
             var platform = mockStatic(Platform.class);
             var clients = mockConstruction(MqttClient.class, (client, context) -> {
                 doAnswer(invocation -> {
                     if (failConnect.get()) throw new MqttException(MqttException.REASON_CODE_SERVER_CONNECT_ERROR);
                     return null;
                 }).when(client).connect(any(MqttConnectOptions.class));
                 doAnswer(invocation -> {
                     if (failSubscribe.get()) throw new MqttException(MqttException.REASON_CODE_CLIENT_NOT_CONNECTED);
                     return null;
                 }).when(client).subscribe(anyString());
             })) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            managers.when(ManagerSingleton::getInstance).thenReturn(state);
            NetworkManager network = new NetworkManager(true, new AtomicInteger(3));
            assertFalse(network.connected);
            assertTrue(state.mqttConnectionError);
            platform.verify(() -> Platform.runLater(any(Runnable.class)), times(headless ? 0 : 1));

            failConnect.set(false);
            network.attemptReconnect();
            assertTrue(network.connected);
            assertFalse(state.mqttConnectionError);

            var scheduler = mock(ScheduledExecutorService.class);
            try (var executors = mockStatic(Executors.class);
                 var pipelines = mockStatic(PipelineManager.class)) {
                executors.when(() -> Executors.newScheduledThreadPool(1)).thenReturn(scheduler);
                network.connectionLost(new IllegalStateException("Broker offline"));
                assertFalse(network.connected);
                assertTrue(state.mqttConnectionError);
                var retry = ArgumentCaptor.forClass(Runnable.class);
                verify(scheduler).scheduleAtFixedRate(retry.capture(), eq(0L), eq(10L), eq(TimeUnit.SECONDS));

                failSubscribe.set(true);
                retry.getValue().run();
                assertTrue(state.mqttConnectionError);
                assertFalse(network.connected);
                verify(scheduler, never()).shutdown();

                failSubscribe.set(false);
                retry.getValue().run();
                assertFalse(state.mqttConnectionError);
                assertTrue(network.connected);
                verify(scheduler).shutdown();
            }
        }
    }

    @Test
    void isValidIp_validIpv4Addresses() {
        assertTrue(NetworkManager.isValidIp("192.168.1.1"));
        assertTrue(NetworkManager.isValidIp("10.0.0.1"));
        assertTrue(NetworkManager.isValidIp("172.16.0.1"));
        assertTrue(NetworkManager.isValidIp("127.0.0.1"));
        assertTrue(NetworkManager.isValidIp("255.255.255.255"));
        assertTrue(NetworkManager.isValidIp("0.0.0.0"));
    }

    @Test
    void isValidIp_nullAndEmpty() {
        assertFalse(NetworkManager.isValidIp(null));
        assertFalse(NetworkManager.isValidIp(""));
    }

    @Test
    void isValidIp_tooFewOctets() {
        assertFalse(NetworkManager.isValidIp("192.168.1"));
        assertFalse(NetworkManager.isValidIp("192.168"));
        assertFalse(NetworkManager.isValidIp("192"));
    }

    @Test
    void isValidIp_tooManyOctets() {
        assertFalse(NetworkManager.isValidIp("192.168.1.1.1"));
        assertFalse(NetworkManager.isValidIp("1.2.3.4.5.6"));
    }

    @Test
    void isValidIp_valuesOutOfRange() {
        assertFalse(NetworkManager.isValidIp("256.1.1.1"));
        assertFalse(NetworkManager.isValidIp("1.256.1.1"));
        assertFalse(NetworkManager.isValidIp("1.1.256.1"));
        assertFalse(NetworkManager.isValidIp("1.1.1.256"));
        assertFalse(NetworkManager.isValidIp("-1.0.0.0"));
    }

    @Test
    void isValidIp_nonNumericParts() {
        assertFalse(NetworkManager.isValidIp("abc.def.ghi.jkl"));
        assertFalse(NetworkManager.isValidIp("192.168.1.a"));
        assertFalse(NetworkManager.isValidIp("192.168.1."));
    }

    @Test
    void isValidIp_trailingDot() {
        assertFalse(NetworkManager.isValidIp("192.168.1.1."));
    }

    @Test
    void isValidIp_withSpaces() {
        assertFalse(NetworkManager.isValidIp(" 192.168.1.1"));
        assertFalse(NetworkManager.isValidIp("192.168.1.1 "));
        assertFalse(NetworkManager.isValidIp("192. 168.1.1"));
    }

    @Test
    void isValidIp_boundaryValues() {
        assertTrue(NetworkManager.isValidIp("0.0.0.0"));
        assertTrue(NetworkManager.isValidIp("255.255.255.255"));
    }
}
