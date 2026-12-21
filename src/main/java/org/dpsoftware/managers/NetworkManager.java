/*
  NetworkManager.java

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

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import javafx.application.Platform;
import lombok.extern.slf4j.Slf4j;
import org.dpsoftware.FireflyLuciferin;
import org.dpsoftware.LEDCoordinate;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.NativeExecutor;
import org.dpsoftware.config.Configuration;
import org.dpsoftware.config.Constants;
import org.dpsoftware.config.Enums;
import org.dpsoftware.config.LocalizedEnum;
import org.dpsoftware.grabber.ColorFloat;
import org.dpsoftware.grabber.ImageProcessor;
import org.dpsoftware.gui.GuiSingleton;
import org.dpsoftware.gui.LabelKey;
import org.dpsoftware.gui.controllers.NetworkTabController;
import org.dpsoftware.gui.elements.GlowWormDevice;
import org.dpsoftware.gui.elements.Satellite;
import org.dpsoftware.lut.CubeLutToneMap;
import org.dpsoftware.managers.dto.TcpResponse;
import org.dpsoftware.network.tcpUdp.TcpClient;
import org.dpsoftware.network.tcpUdp.UdpClient;
import org.dpsoftware.utilities.CommonUtility;
import org.eclipse.paho.client.mqttv3.*;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;

import java.awt.*;
import java.io.IOException;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;


/**
 * This class controls the MQTT traffic
 */
@Slf4j
public class NetworkManager implements MqttCallback {

    private static final String MQTT_NIGHT_BRIGHTNESS = "fireflyNightBrightness";

    public boolean connected = false;
    String mqttDeviceName;
    Date lastActivity;
    private boolean isRestartingMqtt = false;
    private ScheduledFuture<?> scheduledMqttFuture;

    /**
     * Constructor
     *
     * @param showErrorIfAny error notification after 3 attemps
     * @param retryCounter   number of attemps while trying to connect
     */
    public NetworkManager(boolean showErrorIfAny, AtomicInteger retryCounter) {
        try {
            lastActivity = new Date();
            attemptReconnect();
        } catch (MqttException | RuntimeException e) {
            connected = false;
            ManagerSingleton.getInstance().mqttConnectionError = true;
            if (showErrorIfAny && retryCounter.get() == 3
                    && !MainSingleton.getInstance().isHeadlessMode() && MainSingleton.getInstance().guiManager != null) {
                Platform.runLater(() -> MainSingleton.getInstance().guiManager.showLocalizedNotification(LabelKey.MQTT_ERROR_TITLE,
                        LabelKey.MQTT_ERROR_CONTEXT, LabelKey.MQTT_ERROR_TITLE, TrayIcon.MessageType.ERROR));
            }
            log.error("Can't connect to the MQTT Server");
        }
    }

    /**
     * Publish to a topic
     *
     * @param topic where to publish the message
     * @param msg   msg for the queue
     * @return TCP response if it's converted in an HTTP request
     */
    public static TcpResponse publishToTopic(String topic, String msg) {
        return publishToTopic(topic, msg, false);
    }

    /**
     * Publishes a command over MQTT or HTTP. MQTT brightness commands sent during night mode
     * carry a marker so an echo cannot replace the configured brightness.
     *
     * @param topic            where to publish the message
     * @param msg              msg for the queue
     * @param forceHttpRequest force HTTP request even if MQTT is enabled
     * @param retainMsg        set if the msg must be retained by the MQTT broker
     * @param qos              quality of service, 0 and 1 are supported, 2 is not supported. 0 is default.
     * @return TCP response if it's converted in an HTTP request
     */
    public static TcpResponse publishToTopic(String topic, String msg, boolean forceHttpRequest, boolean retainMsg, int qos) {
        boolean deviceCommand = topic.equals(getTopic(Constants.TOPIC_DEFAULT_MQTT));
        if (deviceCommand) FirmwareStateSync.invalidate();
        if (CommonUtility.isSingleDeviceMainInstance() || !CommonUtility.isSingleDeviceMultiScreen()) {
            if (MainSingleton.getInstance().config.isMqttEnable() && !forceHttpRequest && ManagerSingleton.getInstance().client != null) {
                String mqttMsg = deviceCommand && MainSingleton.getInstance().nightMode ? markNightBrightness(msg) : msg;
                publishMqttMsq(topic, mqttMsg, retainMsg, qos);
                if (MainSingleton.getInstance().config.getSatellites() != null) {
                    for (Map.Entry<String, Satellite> sat : MainSingleton.getInstance().config.getSatellites().entrySet()) {
                        if (!Constants.HTTP_TOPIC_TO_SKIP_FOR_SATELLITES.contains(topic)) {
                            publishMqttMsq(topic, swapMac(mqttMsg, sat.getValue()), retainMsg, qos);
                        }
                    }
                }
            } else {
                if (!topic.contains(Constants.MQTT_FIREFLY_BASE_TOPIC)) {
                    return TcpClient.httpGet(msg, topic);
                }
            }
        }
        return null;
    }

    /**
     * Marks a device command whose brightness already includes Firefly's night mode reduction.
     *
     * @param message outgoing MQTT payload
     * @return payload with the marker if it contains a brightness value
     */
    private static String markNightBrightness(String message) {
        try {
            if (CommonUtility.JSON_MAPPER.readTree(message) instanceof ObjectNode command
                    && command.hasNonNull(Constants.MQTT_BRIGHTNESS)) {
                return command.put(MQTT_NIGHT_BRIGHTNESS, true).toString();
            }
        } catch (JsonProcessingException e) {
            log.debug("Unable to mark the night mode brightness command", e);
        }
        return message;
    }

    /**
     * If targeting a satellite, swap MAC address
     *
     * @param msg to send to the device
     * @param sat satellite
     * @return original message with MAC swapped
     */
    public static String swapMac(String msg, Satellite sat) {
        if (sat == null) {
            return msg;
        } else {
            try {
                JsonNode jsonMsg = CommonUtility.JSON_MAPPER.readTree(msg.getBytes());
                if (jsonMsg.get(Constants.MAC) != null) {
                    ObjectNode object = (ObjectNode) jsonMsg;
                    String satMac = GuiSingleton.getInstance().deviceTableData.stream()
                            .filter(device -> sat.getDeviceIp().equals(device.getDeviceIP()))
                            .findFirst()
                            .map(GlowWormDevice::getMac)
                            .orElse(null);
                    object.put(Constants.MAC, satMac);
                    return CommonUtility.JSON_MAPPER.writeValueAsString(object);
                } else {
                    return msg;
                }
            } catch (IOException e) {
                return msg;
            }
        }
    }

    /**
     * Simple MQTT msg sender
     *
     * @param topic     to use
     * @param msg       to send
     * @param retainMsg retained
     * @param qos       quality of service
     */
    private static void publishMqttMsq(String topic, String msg, boolean retainMsg, int qos) {
        MqttMessage message = new MqttMessage();
        message.setPayload(msg.getBytes());
        message.setRetained(retainMsg);
        message.setQos(qos);
        log.trace("Published on topic={}\n{}", topic, msg);
        try {
            ManagerSingleton.getInstance().client.publish(topic, message);
        } catch (MqttException e) {
            log.error(Constants.MQTT_CANT_SEND);
        }
    }

    /**
     * Publish to a topic
     *
     * @param topic            where to publish the message
     * @param msg              msg for the queue
     * @param forceHttpRequest force HTTP request even if MQTT is enabled
     * @return TCP response if it's converted in an HTTP request
     */
    public static TcpResponse publishToTopic(String topic, String msg, boolean forceHttpRequest) {
        return publishToTopic(topic, msg, forceHttpRequest, false, 0);
    }

    /**
     * Stream messages to the stream topic
     *
     * @param msg msg for the queue
     */
    public static void stream(String msg) {
        try {
            // If multi display change stream topic
            if (MainSingleton.getInstance().config.getMultiMonitor() > 1 && !CommonUtility.isSingleDeviceMultiScreen()) {
                ManagerSingleton.getInstance().client.publish(getTopic(Constants.TOPIC_DEFAULT_MQTT) + Constants.MQTT_STREAM_TOPIC + MainSingleton.getInstance().whoAmI, msg.getBytes(), 0, false);
            } else {
                ManagerSingleton.getInstance().client.publish(getTopic(Constants.TOPIC_DEFAULT_MQTT) + Constants.MQTT_STREAM_TOPIC, msg.getBytes(), 0, false);
            }
        } catch (MqttException e) {
            log.error(Constants.MQTT_CANT_SEND);
        }
    }

    /**
     * Sends the corrected GlowStream frame to the primary strip and each configured satellite.
     * Only successful primary frames update the visible overlay. Satellite failures
     * do not affect the primary stream's FPS counter.
     *
     * @param leds       primary strip colors in physical order
     * @param brightness brightness shared by the primary strip and its satellites
     * @return true if the complete primary frame was sent
     * @throws IllegalArgumentException if a frame exceeds the GlowStream wire limits
     */
    public static boolean streamUdp(Color[] leds, int brightness) {
        return streamUdp(leds, brightness, null);
    }

    /**
     * Sends the primary output and resamples each dithered satellite from the same
     * full-precision capture before applying that strip's output corrections.
     *
     * @param leds            corrected primary colors in physical order
     * @param brightness      brightness shared by the primary strip and its satellites
     * @param satelliteSource floating-point colors in capture order, or null for 8-bit sources
     * @return true if the complete primary frame was sent
     * @throws IllegalArgumentException if a frame exceeds the GlowStream wire limits
     */
    public static boolean streamUdp(Color[] leds, int brightness, ColorFloat[] satelliteSource) {
        GlowWormDevice device = CommonUtility.getDeviceToUse();
        boolean sent = device != null && sendUdpFrame(device.getDeviceIP(), leds, brightness);
        GuiSingleton gui = GuiSingleton.getInstance();
        if (sent && gui.rleVisualMapVisible) {
            gui.udpOverlayColors = leds.clone();
        } else if (!gui.rleVisualMapVisible && gui.udpOverlayColors != null) {
            gui.udpOverlayColors = null;
        }
        Configuration config = MainSingleton.getInstance().config;
        Map<String, Satellite> satellites = config.getSatellites();
        if (satellites != null && !satellites.isEmpty()) {
            for (Satellite satellite : satellites.values()) {
                if (satelliteSource == null) {
                    sendColorToSatellites(leds, satellite, brightness);
                } else {
                    Color[] colors = ditherSatellite(satelliteSource, satellite);
                    sendUdpFrame(satellite.getDeviceIp(), FireflyLuciferin.correctOutputColors(colors, config, brightness), brightness);
                }
            }
        }
        return sent;
    }

    /**
     * Reuses the destination's UDP client, replacing a closed socket on the next frame.
     *
     * @param ip         target device address
     * @param leds       physical colors for this device
     * @param brightness brightness sent in each chunk
     * @return true if all chunks were sent, false for a missing destination, empty frame or socket error
     * @throws IllegalArgumentException if the frame exceeds the GlowStream wire limits
     */
    private static boolean sendUdpFrame(String ip, Color[] leds, int brightness) {
        if (ip == null || ip.isBlank()) return false;
        ManagerSingleton manager = ManagerSingleton.getInstance();
        if (manager.udpClient == null) manager.udpClient = new LinkedHashMap<>();
        UdpClient client = manager.udpClient.get(ip);
        if (client == null || client.socket.isClosed()) {
            try {
                client = new UdpClient(ip);
                manager.udpClient.put(ip, client);
            } catch (SocketException | UnknownHostException e) {
                log.error("Cannot open UDP stream to {}: {}", ip, e.getMessage());
                return false;
            }
        }
        return client.manageStream(leds, brightness);
    }

    /**
     * Resamples in capture order and rounds once using each physical satellite LED's
     * index. A split bottom row uses one continuous sequence across both halves.
     *
     * @param source    unquantized samples after smoothing and color temperature correction
     * @param satellite destination zone, algorithm, orientation and LED count
     * @return the dithered satellite frame in transmission order
     */
    static Color[] ditherSatellite(ColorFloat[] source, Satellite satellite) {
        int count = Integer.parseInt(satellite.getLedNum());
        ColorFloat[] samples = new ColorFloat[count];
        boolean uniform = Enums.Algo.AVG_ALL_COLOR.getBaseI18n().equals(satellite.getAlgo());
        String zone = satellite.getZone();
        if (Enums.PossibleZones.BOTTOM.getBaseI18n().equals(zone)
                && CommonUtility.isSplitBottomRow(MainSingleton.getInstance().config.getSplitBottomMargin())) {
            int left = count / 2;
            ImageProcessor.resampleZone(source, Enums.PossibleZones.BOTTOM_LEFT.getBaseI18n(), samples, 0, left, uniform);
            ImageProcessor.resampleZone(source, Enums.PossibleZones.BOTTOM_RIGHT.getBaseI18n(), samples, left, count - left, uniform);
        } else {
            ImageProcessor.resampleZone(source, zone, samples, 0, count, uniform);
        }
        boolean reverse = Enums.Direction.NORMAL.getBaseI18n().equalsIgnoreCase(satellite.getOrientation());
        Color[] colors = new Color[count];
        for (int i = 0; i < count; i++) {
            colors[i] = samples[reverse ? count - 1 - i : i].toDitheredColor(i);
        }
        return colors;
    }

    /**
     * Resamples the selected zones and sends one GlowStream frame in satellite strip order.
     *
     * @param leds       primary strip colors
     * @param sat        satellite configuration
     * @param brightness brightness of the corresponding primary frame
     * @throws IllegalArgumentException if the satellite frame exceeds the GlowStream wire limits
     */
    private static void sendColorToSatellites(Color[] leds, Satellite sat, int brightness) {
        Color[] ledMatrix = leds.clone();
        if (Enums.Orientation.CLOCKWISE.equals((LocalizedEnum.fromBaseStr(Enums.Orientation.class, MainSingleton.getInstance().config.getOrientation())))) {
            Collections.reverse(Arrays.asList(ledMatrix));
        }
        java.util.List<Color> clonedLedsPrimary = new LinkedList<>();
        java.util.List<Color> clonedLedsSecondary = new LinkedList<>();
        java.util.List<Color> clonedLeds = new LinkedList<>();
        if (CommonUtility.isSplitBottomRow(MainSingleton.getInstance().config.getSplitBottomMargin()) && sat.getZone().equals(Enums.PossibleZones.BOTTOM.getBaseI18n())) {
            int tempSatNum = (int) Math.floor((double) Integer.parseInt(sat.getLedNum()) / 2);
            int satNum = Integer.parseInt(sat.getLedNum());
            sat.setLedNum(String.valueOf(tempSatNum));
            sat.setZone(Enums.PossibleZones.BOTTOM_LEFT.getBaseI18n());
            clonedLedsPrimary = getColorsForSat(sat, clonedLedsPrimary, ledMatrix);
            clonedLeds.addAll(clonedLedsPrimary);
            sat.setZone(Enums.PossibleZones.BOTTOM_RIGHT.getBaseI18n());
            clonedLedsSecondary = getColorsForSat(sat, clonedLedsSecondary, ledMatrix);
            clonedLeds.addAll(clonedLedsSecondary);
            sat.setLedNum(String.valueOf(satNum));
            sat.setZone(Enums.PossibleZones.BOTTOM.getBaseI18n());
        } else {
            clonedLeds.addAll(getColorsForSat(sat, clonedLedsPrimary, ledMatrix));
        }
        Color[] cToSend = clonedLeds.toArray(Color[]::new);
        if (Enums.Direction.NORMAL.equals((LocalizedEnum.fromBaseStr(Enums.Direction.class, sat.getOrientation())))) {
            Collections.reverse(Arrays.asList(cToSend));
        }
        sendUdpFrame(sat.getDeviceIp(), cToSend, brightness);
    }

    /**
     * Calculate colors to send to the satellite
     *
     * @param sat        satellite in use
     * @param clonedLeds temp array with colors
     * @param ledMatrix  original led matrix
     * @return colors to send to the satellite
     */
    private static List<Color> getColorsForSat(Satellite sat, List<Color> clonedLeds, Color[] ledMatrix) {
        LEDCoordinate.getStartEndLeds zoneDetail = LEDCoordinate.getGetStartEndLeds(sat);
        int zoneStart = zoneDetail.start() - 1;
        int zoneNumLed = (zoneDetail.end() - zoneDetail.start()) + 1;
        int zoneEnd = zoneDetail.end() - 1;
        int satNumLed = Integer.parseInt(sat.getLedNum());
        if (Enums.Algo.AVG_COLOR.getBaseI18n().equals(sat.getAlgo())) {
            if (satNumLed <= zoneNumLed) {
                clonedLeds = ImageProcessor.reduceColors(ledMatrix, sat, zoneDetail);
            } else {
                clonedLeds = ImageProcessor.padColors(ledMatrix, sat, zoneDetail);
            }
        } else {
            Color avgColor = ImageProcessor.getAverageForAllZones(ledMatrix, zoneStart, zoneEnd);
            for (int i = 0; i < satNumLed; i++) {
                clonedLeds.add(new Color(avgColor.getRed(), avgColor.getGreen(), avgColor.getBlue()));
            }
        }
        return clonedLeds;
    }

    /**
     * Manage default MQTT topic
     *
     * @param message mqtt message
     * @throws JsonProcessingException something went wrong during JSON processing
     */
    private static void manageDefaultTopic(MqttMessage message) throws IOException {
        JsonNode mqttmsg = CommonUtility.JSON_MAPPER.readTree(message.getPayload());
        if (mqttmsg.get(Constants.STATE) != null && mqttmsg.get(Constants.MQTT_TOPIC) != null) {
            if (mqttmsg.get(Constants.MQTT_TOPIC) != null) {
                if (mqttmsg.get(Constants.STATE).asText().equals(Constants.ON) && mqttmsg.get(Constants.EFFECT).asText().equals(Constants.SOLID)) {
                    MainSingleton.getInstance().config.setToggleLed(true);
                    String brightnessToSet;
                    if (mqttmsg.get(Constants.COLOR) != null) {
                        if (MainSingleton.getInstance().nightMode) {
                            brightnessToSet = String.valueOf(MainSingleton.getInstance().config.getBrightness());
                        } else {
                            brightnessToSet = String.valueOf(mqttmsg.get(Constants.MQTT_BRIGHTNESS));
                        }
                        MainSingleton.getInstance().config.setColorChooser(mqttmsg.get(Constants.COLOR).get("r") + "," + mqttmsg.get(Constants.COLOR).get("g") + ","
                                + mqttmsg.get(Constants.COLOR).get("b") + "," + brightnessToSet);
                    }
                } else if (mqttmsg.get(Constants.STATE).asText().equals(Constants.OFF) && mqttmsg.get(Constants.EFFECT).asText().equals(Constants.SOLID)) {
                    if (MainSingleton.getInstance().isInitialized() && !MainSingleton.getInstance().waitingWaylandToken) {
                        MainSingleton.getInstance().config.setToggleLed(false);
                    }
                }
                CommonUtility.updateFpsWithDeviceTopic(mqttmsg);
            }
        } else if (mqttmsg.get(Constants.START_STOP_INSTANCES) != null && mqttmsg.get(Constants.START_STOP_INSTANCES).asText().equals(Enums.PlayerStatus.STOP.name())) {
            MainSingleton.getInstance().guiManager.stopCapturingThreads(false);
        } else if (mqttmsg.get(Constants.START_STOP_INSTANCES) != null && mqttmsg.get(Constants.START_STOP_INSTANCES).asText().equals(Enums.PlayerStatus.PLAY.name())) {
            MainSingleton.getInstance().guiManager.startCapturingThreads();
        } else if (mqttmsg.get(Constants.STATE) != null) {
            manageFpsTopic(message);
        }
        // Skip retained message, we want fresh data here
        if (!message.isRetained()) {
            if (mqttmsg.get(Constants.MQTT_DEVICE_NAME) != null) {
                CommonUtility.updateDeviceTable(mqttmsg);
            }
        }
    }

    /**
     * Applies MQTT set commands while preserving the configured brightness when night mode output is echoed.
     *
     * @param message MQTT command
     * @throws IOException if the command cannot be decoded
     */
    private static void manageMqttSetTopic(MqttMessage message) throws IOException {
        JsonNode mqttmsg = CommonUtility.JSON_MAPPER.readTree(message.getPayload());
        if (message.toString().contains(Constants.MQTT_START)) {
            MainSingleton.getInstance().guiManager.startCapturingThreads();
        } else if (message.toString().contains(Constants.MQTT_STOP)) {
            if (mqttmsg.get(Constants.MAC) != null) {
                String mac = mqttmsg.get(Constants.MAC).asText();
                if (CommonUtility.getDeviceToUse() != null && CommonUtility.getDeviceToUse().getMac().equals(mac)) {
                    MainSingleton.getInstance().guiManager.pipelineManager.stopCapturePipeline();
                }
            }
        } else if (message.toString().contains(Constants.STATE)) {
            if (mqttmsg.get(Constants.STATE).asText().equals(Constants.OFF)) {
                MainSingleton.getInstance().guiManager.pipelineManager.stopCapturePipeline();
            }
            if (message.toString().contains(Constants.WHITE_TEMP)) {
                MainSingleton.getInstance().config.setWhiteTemperature(mqttmsg.get(Constants.WHITE_TEMP).asInt());
            }
        }
        if (mqttmsg.hasNonNull(Constants.MQTT_BRIGHTNESS) && !mqttmsg.path(MQTT_NIGHT_BRIGHTNESS).asBoolean()) {
            MainSingleton.getInstance().config.setBrightness(mqttmsg.get(Constants.MQTT_BRIGHTNESS).asInt());
        }
    }

    /**
     * Manage FPS topic
     *
     * @param message mqtt message
     * @throws JsonProcessingException something went wrong during JSON processing
     */
    private static void manageFpsTopic(MqttMessage message) throws IOException {
        JsonNode mqttmsg = CommonUtility.JSON_MAPPER.readTree(message.getPayload());
        CommonUtility.updateFpsWithFpsTopic(mqttmsg);
    }

    /**
     * Return an MQTT topic using the configuration file, this is used to construct HTTP url too.
     *
     * @param command MQTT command
     * @return MQTT topic
     */
    public static String getTopic(String command) {
        String topic = null;
        String gwBaseTopic = Constants.MQTT_BASE_TOPIC;
        String fireflyBaseTopic = Constants.MQTT_FIREFLY_BASE_TOPIC;
        String defaultTopic = MainSingleton.getInstance().config.getMqttTopic();
        if (!MainSingleton.getInstance().config.isMqttEnable()) {
            defaultTopic = Constants.MQTT_BASE_TOPIC;
        }
        String defaultFireflyTopic = fireflyBaseTopic + "_" + MainSingleton.getInstance().config.getMqttTopic();
        if (Constants.TOPIC_DEFAULT_MQTT.equals(MainSingleton.getInstance().config.getMqttTopic())
                || gwBaseTopic.equals(MainSingleton.getInstance().config.getMqttTopic())) {
            defaultTopic = gwBaseTopic;
            defaultFireflyTopic = fireflyBaseTopic;
        }
        switch (command) {
            case Constants.TOPIC_DEFAULT_MQTT ->
                    topic = Constants.TOPIC_DEFAULT_MQTT.replace(gwBaseTopic, defaultTopic);
            case Constants.TOPIC_DEFAULT_MQTT_STATE ->
                    topic = Constants.TOPIC_DEFAULT_MQTT_STATE.replace(gwBaseTopic, defaultTopic);
            case Constants.TOPIC_UPDATE_MQTT -> topic = Constants.TOPIC_UPDATE_MQTT.replace(gwBaseTopic, defaultTopic);
            case Constants.TOPIC_UPDATE_RESULT_MQTT ->
                    topic = Constants.TOPIC_UPDATE_RESULT_MQTT.replace(gwBaseTopic, defaultTopic);
            case Constants.TOPIC_FIREFLY_LUCIFERIN_FRAMERATE ->
                    topic = Constants.TOPIC_FIREFLY_LUCIFERIN_FRAMERATE.replace(fireflyBaseTopic, defaultFireflyTopic);
            case Constants.TOPIC_FIREFLY_LUCIFERIN_GAMMA ->
                    topic = Constants.TOPIC_FIREFLY_LUCIFERIN_GAMMA.replace(fireflyBaseTopic, defaultFireflyTopic);
            case Constants.TOPIC_ASPECT_RATIO ->
                    topic = Constants.TOPIC_ASPECT_RATIO.replace(fireflyBaseTopic, defaultFireflyTopic);
            case Constants.TOPIC_SET_ASPECT_RATIO ->
                    topic = Constants.TOPIC_SET_ASPECT_RATIO.replace(fireflyBaseTopic, defaultFireflyTopic);
            case Constants.TOPIC_SET_EMA ->
                    topic = Constants.TOPIC_SET_EMA.replace(fireflyBaseTopic, defaultFireflyTopic);
            case Constants.TOPIC_SET_FG ->
                    topic = Constants.TOPIC_SET_FG.replace(fireflyBaseTopic, defaultFireflyTopic);
            case Constants.TOPIC_FIREFLY_LUCIFERIN_EFFECT ->
                    topic = Constants.TOPIC_FIREFLY_LUCIFERIN_EFFECT.replace(gwBaseTopic, defaultTopic);
            case Constants.TOPIC_GLOW_WORM_FIRM_CONFIG -> topic = Constants.TOPIC_GLOW_WORM_FIRM_CONFIG;
            case Constants.TOPIC_UNSUBSCRIBE_STREAM ->
                    topic = Constants.TOPIC_UNSUBSCRIBE_STREAM.replace(gwBaseTopic, defaultTopic);
            case Constants.HTTP_SET_LDR -> topic = Constants.HTTP_SET_LDR.replace(gwBaseTopic, defaultTopic);
            case Constants.TOPIC_FIREFLY_LUCIFERIN_PROFILE_SET ->
                    topic = Constants.TOPIC_FIREFLY_LUCIFERIN_PROFILE_SET.replace(fireflyBaseTopic, defaultFireflyTopic);
            case Constants.TOPIC_FIREFLY_LUCIFERIN_CUBE_LUT_SET ->
                    topic = Constants.TOPIC_FIREFLY_LUCIFERIN_CUBE_LUT_SET.replace(fireflyBaseTopic, defaultFireflyTopic);
        }
        return topic;
    }

    /**
     * Check if current topic differs from main topic, this is needed when upgrading instances that uses different topics
     *
     * @return true if current topic is different from main topic
     */
    public static boolean currentTopicDiffersFromMainTopic() {
        if (MainSingleton.getInstance().whoAmI != 1 && MainSingleton.getInstance().config.isMqttEnable()) {
            StorageManager sm = new StorageManager();
            Configuration mainConfig = sm.readMainConfig();
            return !MainSingleton.getInstance().config.getMqttTopic().equals(mainConfig.getMqttTopic());
        }
        return false;
    }

    /**
     * Get MQTT connection Options
     *
     * @return MQTT connection Options
     */
    private static MqttConnectOptions getMqttConnectOptions() {
        MqttConnectOptions connOpts = new MqttConnectOptions();
        connOpts.setAutomaticReconnect(true);
        connOpts.setCleanSession(true);
        connOpts.setConnectionTimeout(Constants.MQTT_CONN_TIMEOUT);
        connOpts.setKeepAliveInterval(Constants.MQTT_KEEP_ALIVE_SECONDS);
        connOpts.setMaxInflight(Constants.MAX_INFLIGHT);
        // The broker resets FPS even if the OS terminates the JVM before its shutdown hook runs.
        // Secondary instances sharing one device must not reset the main instance's sensors.
        if (CommonUtility.isSingleDeviceMainInstance() || !CommonUtility.isSingleDeviceMultiScreen()) {
            connOpts.setWill(getTopic(Constants.TOPIC_FIREFLY_LUCIFERIN_FRAMERATE),
                    Constants.MQTT_FIREFLY_0_FPS.getBytes(StandardCharsets.UTF_8), 1, false);
        }
        if (MainSingleton.getInstance().config.getMqttUsername() != null && !MainSingleton.getInstance().config.getMqttUsername().isEmpty()) {
            connOpts.setUserName(MainSingleton.getInstance().config.getMqttUsername());
        }
        if (MainSingleton.getInstance().config.getMqttPwd() != null && !MainSingleton.getInstance().config.getMqttPwd().isEmpty()) {
            connOpts.setPassword(MainSingleton.getInstance().config.getMqttPwd().toCharArray());
        }
        return connOpts;
    }

    /**
     * Check is a String is a valid IPv4 address
     *
     * @param ip address as String
     * @return true if the string is an IPv4 address
     */
    public static boolean isValidIp(String ip) {
        try {
            if (ip == null || ip.isEmpty()) {
                return false;
            }
            String[] parts = ip.split("\\.");
            if (parts.length != 4) {
                return false;
            }
            for (String s : parts) {
                int i = Integer.parseInt(s);
                if ((i < 0) || (i > 255)) {
                    return false;
                }
            }
            return !ip.endsWith(".");
        } catch (NumberFormatException nfe) {
            return false;
        }
    }

    /**
     * Set effect
     */
    public static void setEffect(String message) {
        FirmwareStateSync.invalidate();
        String previousEffect = MainSingleton.getInstance().config.getEffect();
        MainSingleton.getInstance().config.setEffect(message);
        CommonUtility.sleepMilliseconds(200);
        if ((Enums.Effect.BIAS_LIGHT.getBaseI18n().equals(message)
                || Enums.Effect.MUSIC_MODE_VU_METER.getBaseI18n().equals(message)
                || Enums.Effect.MUSIC_MODE_VU_METER_DUAL.getBaseI18n().equals(message)
                || Enums.Effect.MUSIC_MODE_BRIGHT.getBaseI18n().equals(message)
                || Enums.Effect.MUSIC_MODE_RAINBOW.getBaseI18n().equals(message))) {
            if (!previousEffect.equals(message)) {
                PipelineManager.restartCapture(() -> log.info("Restarting capture upon effect change."));
            }
        } else {
            if (MainSingleton.getInstance().RUNNING) {
                MainSingleton.getInstance().guiManager.stopCapturingThreads(true);
            }
            MainSingleton.getInstance().config.setEffect(message);
            MainSingleton.getInstance().config.setToggleLed(!message.contains(Constants.OFF));
            CommonUtility.turnOnLEDs();
        }
    }

    /**
     * Manage aspect ratio topic
     *
     * @param message mqtt message
     */
    private void manageAspectRatio(MqttMessage message) {
        MainSingleton.getInstance().guiManager.trayIconManager.manageAspectRatioListener(message.toString(), false);
    }

    /**
     * Manage ema topic
     *
     * @param message mqtt message
     */
    private void manageEma(MqttMessage message) {
        float alpha = LocalizedEnum.fromBaseStr(Enums.Ema.class, message.toString()).getEmaAlpha();
        int target = MainSingleton.getInstance().config.getFrameInsertionTarget();
        MainSingleton.getInstance().config.setSmoothingType(Enums.Smoothing.findByFramerateAndAlpha(target, alpha).getBaseI18n());
        PipelineManager.restartCapture(() -> MainSingleton.getInstance().config.setEmaAlpha(alpha));
    }

    /**
     * Manage FG topic
     *
     * @param message mqtt message
     */
    private void manageFg(MqttMessage message) {
        float alpha = MainSingleton.getInstance().config.getEmaAlpha();
        int target = LocalizedEnum.fromBaseStr(Enums.FrameGeneration.class, message.toString()).getFrameGenerationTarget();
        MainSingleton.getInstance().config.setSmoothingType(Enums.Smoothing.findByFramerateAndAlpha(target, alpha).getBaseI18n());
        PipelineManager.restartCapture(() -> MainSingleton.getInstance().config.setFrameInsertionTarget(target));
    }

    /**
     * Manage effect topic
     *
     * @param message message
     */
    private void manageEffect(String message) {
        if (MainSingleton.getInstance().config != null) {
            log.info("Synchronizing mode from firmware via MQTT - {}", message);
            FirmwareStateSync.effectChanged(message);
        }
    }

    /**
     * Manage profile topic
     *
     * @param message message
     */
    private void manageProfile(String message) {
        if (MainSingleton.getInstance().config != null) {
            CommonUtility.delayMilliseconds(() -> {
                if (message.equals(CommonUtility.getWord(LabelKey.DEFAULT))) {
                    NativeExecutor.restartNativeInstance(LabelKey.DEFAULT);
                } else {
                    NativeExecutor.restartNativeInstance(message);
                }
            }, 200);
        }
    }

    /**
     * Manage cube LUT topic. The payload is the LUT filename (or JSON with a
     * {@code cublut} field). The LUT is reloaded at runtime via
     * {@link CubeLutToneMap#refresh()} so the change applies without a restart.
     *
     * @param message mqtt message
     */
    private void manageCubeLut(String message) {
        if (MainSingleton.getInstance().config != null) {
            String lutName = message;
            try {
                JsonNode node = CommonUtility.JSON_MAPPER.readTree(message);
                if (node.isObject() && node.get(Constants.MQTT_CUBE_LUT) != null) {
                    lutName = node.get(Constants.MQTT_CUBE_LUT).asText();
                }
            } catch (IOException ignored) {
                // Plain-text payload (the LUT filename itself).
            }
            final String lut = (lutName == null || lutName.isBlank()) ? Constants.DEFAULT_CUBE_LUT : lutName;
            CommonUtility.delayMilliseconds(() -> {
                MainSingleton.getInstance().config.setCubeLut(lut);
                CubeLutToneMap.refresh();
            }, 200);
        }
    }

    /**
     * Manage firmware config topic
     * No swap because that topic needs MAC, no need to swap topic. Some topics are HTTP only via IP.
     *
     * @param message message
     */
    private void manageFirmwareConfig(String message) throws JsonProcessingException {
        if (MainSingleton.getInstance().config != null) {
            if (CommonUtility.getDeviceToUse() != null && CommonUtility.getDeviceToUse().getMac() != null) {
                JsonNode mqttmsg = CommonUtility.JSON_MAPPER.readTree(message);
                if (CommonUtility.getDeviceToUse().getMac().equals(mqttmsg.get(Constants.MAC).asText())) {
                    MainSingleton.getInstance().config.setColorMode(mqttmsg.get(Constants.COLOR_MODE).asInt());
                }
            }
            log.debug(message);
        }
    }

    /**
     * Manage gamma
     *
     * @param message mqtt message
     * @throws JsonProcessingException something went wrong during JSON processing
     */
    private void manageGamma(MqttMessage message) throws IOException {
        JsonNode gammaObj = CommonUtility.JSON_MAPPER.readTree(message.getPayload());
        if (gammaObj.get(Constants.MQTT_GAMMA) != null) {
            MainSingleton.getInstance().config.setGamma(Double.parseDouble(gammaObj.get(Constants.MQTT_GAMMA).asText()));
        }
    }

    /**
     * Restart MQTT instance once mqtt upgrade msg has been received
     *
     * @param message mqtt message
     */
    private void restartMqttInstance(MqttMessage message) {
        if (ManagerSingleton.getInstance().deviceNameForSerialDevice.equals(message.toString())
                || ManagerSingleton.getInstance().deviceNameForSerialDevice.equals(message + Constants.CDC_DEVICE)) {
            log.info("Update successfull MQTT msg received={}", message);
            CommonUtility.delaySeconds(MainSingleton.getInstance().guiManager::startCapturingThreads, 60);
        }
    }

    /**
     * Reconnect on connection lost
     *
     * @param cause MQTT connection lost cause
     */
    @Override
    public void connectionLost(Throwable cause) {
        log.error("Connection Lost");
        connected = false;
        ManagerSingleton.getInstance().mqttConnectionError = true;
        ScheduledExecutorService scheduledExecutorService = Executors.newScheduledThreadPool(1);
        if (scheduledMqttFuture == null || scheduledMqttFuture.isDone()) {
            scheduledMqttFuture = scheduledExecutorService.scheduleAtFixedRate(() -> {
                if (!connected && !isRestartingMqtt) {
                    try {
                        isRestartingMqtt = true;
                        // if long disconnection, reconfigure microcontroller
                        long duration = new Date().getTime() - lastActivity.getTime();
                        lastActivity = new Date();
                        if (TimeUnit.MILLISECONDS.toSeconds(duration) > 60) {
                            log.info("Long disconnection occurred");
                            NativeExecutor.restartNativeInstance();
                        }
                        ManagerSingleton.getInstance().client.setCallback(this);
                        subscribeToTopics();
                        connected = true;
                        ManagerSingleton.getInstance().mqttConnectionError = false;
                        log.info(Constants.MQTT_RECONNECTED);
                        PipelineManager.restartCapture(() -> log.info("Restarting upon disconnection."));
                        scheduledExecutorService.shutdown();
                    } catch (MqttException e) {
                        log.error(Constants.MQTT_DISCONNECTED);
                    } finally {
                        isRestartingMqtt = false;
                    }
                }
            }, 0, 10, TimeUnit.SECONDS);
        }
    }

    /**
     * Subscribe to topics
     *
     * @throws MqttException can't subscribe
     */
    void subscribeToTopics() throws MqttException {
        ManagerSingleton.getInstance().client.subscribe(getTopic(Constants.TOPIC_DEFAULT_MQTT));
        ManagerSingleton.getInstance().client.subscribe(getTopic(Constants.TOPIC_DEFAULT_MQTT_STATE));
        ManagerSingleton.getInstance().client.subscribe(getTopic(Constants.TOPIC_UPDATE_RESULT_MQTT));
        ManagerSingleton.getInstance().client.subscribe(getTopic(Constants.TOPIC_FIREFLY_LUCIFERIN_GAMMA));
        ManagerSingleton.getInstance().client.subscribe(getTopic(Constants.TOPIC_SET_EMA));
        ManagerSingleton.getInstance().client.subscribe(getTopic(Constants.TOPIC_SET_FG));
        ManagerSingleton.getInstance().client.subscribe(getTopic(Constants.TOPIC_SET_ASPECT_RATIO));
        ManagerSingleton.getInstance().client.subscribe(getTopic(Constants.TOPIC_FIREFLY_LUCIFERIN_EFFECT));
        ManagerSingleton.getInstance().client.subscribe(getTopic(Constants.TOPIC_FIREFLY_LUCIFERIN_PROFILE_SET));
        ManagerSingleton.getInstance().client.subscribe(getTopic(Constants.TOPIC_FIREFLY_LUCIFERIN_CUBE_LUT_SET));
        ManagerSingleton.getInstance().client.subscribe(Constants.TOPIC_GLOW_WORM_FIRM_CONFIG);
    }

    /**
     * Subscribe to the topic to START/STOP screen grabbing
     *
     * @param topic   MQTT topic where to publish/subscribe
     * @param message MQTT message to read
     */
    @Override
    @SuppressWarnings("Duplicates")
    public void messageArrived(String topic, MqttMessage message) throws IOException {
        log.trace("Received on topic={}\n{}", topic, message.toString());
        lastActivity = new Date();
        if (topic.equals(getTopic(Constants.TOPIC_DEFAULT_MQTT_STATE))) {
            manageDefaultTopic(message);
        } else if (topic.equals(getTopic(Constants.TOPIC_UPDATE_RESULT_MQTT))) {
            restartMqttInstance(message);
        } else if (topic.equals(getTopic(Constants.TOPIC_DEFAULT_MQTT))) {
            manageMqttSetTopic(message);
        } else if (topic.equals(getTopic(Constants.TOPIC_FIREFLY_LUCIFERIN_GAMMA))) {
            manageGamma(message);
        } else if (topic.equals(getTopic(Constants.TOPIC_SET_ASPECT_RATIO))) {
            manageAspectRatio(message);
        } else if (topic.equals(getTopic(Constants.TOPIC_SET_EMA))) {
            manageEma(message);
        } else if (topic.equals(getTopic(Constants.TOPIC_SET_FG))) {
            manageFg(message);
        } else if (topic.equals(getTopic(Constants.TOPIC_FIREFLY_LUCIFERIN_EFFECT))) {
            manageEffect(message.toString());
        } else if (topic.equals(getTopic(Constants.TOPIC_FIREFLY_LUCIFERIN_PROFILE_SET))) {
            manageProfile(message.toString());
        } else if (topic.equals(getTopic(Constants.TOPIC_FIREFLY_LUCIFERIN_CUBE_LUT_SET))) {
            manageCubeLut(message.toString());
        } else if (topic.equals(Constants.TOPIC_GLOW_WORM_FIRM_CONFIG)) {
            manageFirmwareConfig(message.toString());
        }
    }

    /**
     * Callback for MQTT message sent
     *
     * @param token mqtt token
     */
    @Override
    public void deliveryComplete(IMqttDeliveryToken token) {
        //log.info("delivered");
    }

    /**
     * Reconnect to MQTT Broker
     *
     * @throws MqttException can't handle MQTT connection
     */
    void attemptReconnect() throws MqttException {
        boolean firstConnection = mqttDeviceName == null;
        if (NativeExecutor.isWindows()) {
            mqttDeviceName = Constants.MQTT_DEVICE_NAME_WIN;
        } else if (NativeExecutor.isLinux()) {
            mqttDeviceName = Constants.MQTT_DEVICE_NAME_LIN;
        } else {
            mqttDeviceName = Constants.MQTT_DEVICE_NAME_MAC;
        }
        mqttDeviceName += "_" + ThreadLocalRandom.current().nextInt();
        MemoryPersistence persistence = new MemoryPersistence();
        ManagerSingleton.getInstance().client = new MqttClient(MainSingleton.getInstance().config.getMqttServer(), mqttDeviceName, persistence);
        MqttConnectOptions connOpts = getMqttConnectOptions();
        ManagerSingleton.getInstance().client.connect(connOpts);
        ManagerSingleton.getInstance().client.setCallback(this);
        if (firstConnection) {
            // Wait that the device is engaged before updating MQTT discovery entities.
            ScheduledExecutorService es = Executors.newScheduledThreadPool(1);
            es.scheduleAtFixedRate(() -> {
                if (!MainSingleton.getInstance().isInitialized() && CommonUtility.getDeviceToUse() != null && CommonUtility.getDeviceToUse().getMac() != null && !CommonUtility.getDeviceToUse().getMac().isEmpty()) {
                    CommonUtility.turnOnLEDs();
                    if (ManagerSingleton.getInstance().updateMqttDiscovery) {
                        NetworkTabController.publishDiscoveryTopics(false);
                        NetworkTabController.publishDiscoveryTopics(true);
                        log.debug("MQTT discovery: entities has been updated");
                        es.shutdownNow();
                    }
                    MainSingleton.getInstance().setInitialized(true);
                }
            }, 0, 2, TimeUnit.SECONDS);
        }
        subscribeToTopics();
        log.info(Constants.MQTT_CONNECTED);
        connected = true;
        ManagerSingleton.getInstance().mqttConnectionError = false;
    }

}
