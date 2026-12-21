/*
  ConfigServer.java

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
package org.dpsoftware.network.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import lombok.extern.slf4j.Slf4j;
import org.dpsoftware.FireflyLuciferin;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.NativeExecutor;
import org.dpsoftware.config.*;
import org.dpsoftware.grabber.GStreamerGrabber;
import org.dpsoftware.grabber.GrabberSingleton;
import org.dpsoftware.grabber.ImageProcessor;
import org.dpsoftware.grabber.WebRtcStreamer;
import org.dpsoftware.gui.GuiManager;
import org.dpsoftware.gui.GuiSingleton;
import org.dpsoftware.gui.LabelKey;
import org.dpsoftware.gui.controllers.DisplayDialogController;
import org.dpsoftware.gui.controllers.options.*;
import org.dpsoftware.gui.trayicon.TrayIconState;
import org.dpsoftware.lut.CubeLutToneMap;
import org.dpsoftware.managers.*;
import org.dpsoftware.utilities.CaptureDeviceUtilities;
import org.dpsoftware.utilities.ColorUtilities;
import org.dpsoftware.utilities.CommonUtility;

import java.awt.*;
import java.io.IOException;
import java.io.InputStream;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * Minimal HTTP server exposing the saved Configuration as JSON and providing a small web page to edit it.
 * Backed by the JDK HTTP server.
 * The server owns the lifecycle (bind, contexts, CORS guard, shutdown) and the configuration endpoints;
 * the individual endpoint families are delegated to dedicated handlers:
 * WebResourceServer for the settings page static resources,
 * LivePreviewWebHandler for the live preview endpoints,
 * ProfileHandler for the profile list/activation endpoints,
 * DeviceEndpointHandler for the connected device endpoints.
 */
@Slf4j
public class ConfigServer {

    private final StorageManager storageManager = new StorageManager();
    private final Object configSaveLock = new Object();
    private final List<HttpServer> httpServers = new ArrayList<>();
    private ScheduledExecutorService startRetryExecutor;
    private boolean shutdownHookRegistered;
    private final WebMdnsAdvertiser mdnsAdvertiser = new WebMdnsAdvertiser();
    private final WebRtcStreamer webRtcStreamer = new WebRtcStreamer();
    private final WebRtcSignalingServer webRtcSignalingServer = new WebRtcSignalingServer(webRtcStreamer);
    private final WebResourceServer webResourceServer = new WebResourceServer();
    private final LivePreviewWebHandler livePreviewWebHandler = new LivePreviewWebHandler(webRtcSignalingServer);
    private final ProfileHandler profileHandler = new ProfileHandler();
    private final DeviceEndpointHandler deviceEndpointHandler = new DeviceEndpointHandler();
    private final Predicate<String> GET_METHOD = method -> method.equalsIgnoreCase("GET");
    private final Predicate<String> POST_METHOD = method -> method.equalsIgnoreCase("POST");

    /**
     * Returns loopback and active non link local IPv4 addresses.
     *
     * @return the set of addresses to bind the config server on
     */
    private static Set<InetAddress> localBindAddresses() {
        Set<InetAddress> addresses = new LinkedHashSet<>();
        try {
            addresses.add(InetAddress.getLoopbackAddress());
        } catch (Exception ignored) {
        }
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface networkInterface = interfaces.nextElement();
                if (!networkInterface.isUp() || networkInterface.isLoopback() || networkInterface.isVirtual()) {
                    continue;
                }
                Enumeration<InetAddress> addressesEnum = networkInterface.getInetAddresses();
                while (addressesEnum.hasMoreElements()) {
                    InetAddress address = addressesEnum.nextElement();
                    if (address.isLoopbackAddress()) {
                        continue;
                    }
                    String host = address.getHostAddress();
                    // Skip IPv6, non link local and multicast addresses.
                    if (host.contains(":") || host.startsWith("169.254.") || address.isMulticastAddress()) {
                        continue;
                    }
                    addresses.add(address);
                }
            }
        } catch (SocketException e) {
            log.warn("Unable to enumerate network interfaces: {}", e.getMessage());
        }
        return addresses;
    }

    /**
     * Handle GET /fps, exposing the current producing and consuming framerate.
     * Read only, the values are the live counters kept in MainSingleton.
     *
     * @param exchange the HTTP exchange containing the request and response
     * @throws IOException when the response cannot be written
     */
    private void handleGetFps(HttpExchange exchange) throws IOException {
        double adaptiveGamma = Double.longBitsToDouble(ImageProcessor.currentGammaAtomic.get());
        String unavailableSource = GrabberSingleton.getInstance().unavailableCaptureSource;
        // The pipeline may detect incompatible firmware before the update scan runs.
        HttpResponses.sendJson(exchange, new FpsDto(
                MainSingleton.getInstance().FPS_PRODUCER,
                MainSingleton.getInstance().FPS_GW_CONSUMER,
                GuiSingleton.getInstance().isUpgrade(),
                GuiSingleton.getInstance().isGlowWormUpdateAvailable(),
                GuiSingleton.getInstance().isGlowWormUpdateInProgress(),
                GuiSingleton.getInstance().isWaitingForSatellites(),
                TrayIconState.currentImage(),
                Double.isFinite(adaptiveGamma) ? adaptiveGamma : null,
                MainSingleton.getInstance().isHdrActive(),
                MainSingleton.getInstance().config.getDefaultLedMatrix(),
                SmoothingOptions.statusLabel(MainSingleton.getInstance().config),
                unavailableSource == null ? null : CommonUtility.getWord(LabelKey.CAPTURE_SOURCE_UNAVAILABLE_CONTEXT)
                        .replace("{0}", unavailableSource),
                MainSingleton.getInstance().config.isMqttEnable() && ManagerSingleton.getInstance().mqttConnectionError
                        ? CommonUtility.getWord(LabelKey.MQTT_ERROR_CONTEXT) : null,
                SerialManager.activeBaudRateAdjustment(), SerialManager.getBaudRateScanNotice()));
    }

    static String tailLog(Path logFile) throws IOException {
        Deque<String> lines = new ArrayDeque<>(1000);
        try (var reader = Files.newBufferedReader(logFile, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (lines.size() == 1000) {
                    lines.removeFirst();
                }
                lines.addLast(line);
            }
        }
        return String.join("\n", lines);
    }

    static String readLog(Path logFile, String query) throws IOException {
        boolean full = query != null && Arrays.asList(query.split("&")).contains("full=true");
        return full ? Files.readString(logFile, StandardCharsets.UTF_8) : tailLog(logFile);
    }

    /**
     * Return the last 1000 lines, or the complete active log for clipboard requests.
     */
    private void handleGetLog(HttpExchange exchange) throws IOException {
        Path logFile = Path.of(InstanceConfigurer.getConfigPath(), "logs", "FireflyLuciferin.log");
        if (!Files.isRegularFile(logFile)) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_NOT_FOUND, "Log file not found");
            return;
        }
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        HttpResponses.sendText(exchange, HttpURLConnection.HTTP_OK,
                readLog(logFile, exchange.getRequestURI().getRawQuery()));
    }

    /**
     * Handle POST /setConfig, taking a JSON payload with some configuration parameters,
     * merging it into the saved configuration (the excluded fields are preserved) and persisting it.
     *
     * @param exchange the HTTP exchange containing the request and response
     * @throws IOException when the response cannot be written
     */
    private void handleSetConfig(HttpExchange exchange) throws IOException {
        JsonNode payload;
        try (InputStream requestBody = exchange.getRequestBody()) {
            payload = CommonUtility.JSON_MAPPER.readTree(requestBody);
        } catch (IOException e) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_BAD_REQUEST, "Invalid JSON payload");
            return;
        }
        if (payload == null || payload.isNull() || !payload.isObject()) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_BAD_REQUEST, "Payload must be a JSON object");
            return;
        }
        synchronized (configSaveLock) {
            saveConfiguration(exchange, payload);
        }
    }

    /**
     * Merge and save the settings for the active profile under the configuration save lock.
     * If the request disallows a required restart, respond with HTTP 409 before saving.
     *
     * @param exchange HTTP exchange for the save request
     * @param payload  settings to merge into the saved configuration
     * @throws IOException if the HTTP response cannot be written
     */
    private void saveConfiguration(HttpExchange exchange, JsonNode payload) throws IOException {
        Configuration savedConfig = storageManager.readProfileInUseConfig();
        if (savedConfig == null) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_INTERNAL_ERROR, "Configuration not found");
            return;
        }
        Configuration updatedConfig;
        try {
            updatedConfig = ConfigurationPayload.apply(payload, savedConfig);
        } catch (IllegalArgumentException | IOException e) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_BAD_REQUEST, "Invalid configuration: " + e.getMessage());
            return;
        }
        Set<String> restartReasons = StorageManager.restartReasons(savedConfig, updatedConfig);
        boolean restartRequired = !restartReasons.isEmpty();
        boolean preserveBaudRate = !payload.has(WebFieldNames.BAUD_RATE);
        boolean baudRateChanged = !preserveBaudRate && DevicesTabOptions.baudRateChanged(savedConfig, updatedConfig);
        String query = Objects.toString(exchange.getRequestURI().getRawQuery(), "");
        if (restartRequired && Arrays.asList(query.split("&")).contains("allowRestart=false")) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_CONFLICT, "Luciferin requires a restart");
            return;
        }
        try {
            // Persist to the active or main configuration.
            updatedConfig.setEffect(LocalizedEnum.fromTextToBase(Enums.Effect.class, updatedConfig.getEffect()));
            storageManager.writeConfig(updatedConfig, null, preserveBaudRate);
        } catch (IOException e) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_INTERNAL_ERROR, "Unable to save configuration: " + e.getMessage());
            return;
        }
        log.info("Configuration updated via setConfig endpoint");
        if (NetworkTabOptions.requiresDeviceProgramming(savedConfig, updatedConfig)
                || (baudRateChanged && updatedConfig.isFullFirmware())) {
            var device = CommonUtility.getDeviceToUse();
            if (device != null && device.getDeviceName() != null
                    && (device.getDeviceName().equals(updatedConfig.getOutputDevice())
                    || Objects.equals(device.getDeviceIP(), updatedConfig.getOutputDevice())
                    || Objects.equals(device.getDeviceIP(), updatedConfig.getStaticGlowWormIp())
                    || Constants.SERIAL_PORT_AUTO.equals(updatedConfig.getOutputDevice()))) {
                var firmwareConfig = NetworkTabOptions.firmwareConfig(updatedConfig, device,
                        String.valueOf(updatedConfig.getColorMode()),
                        baudRateChanged ? updatedConfig.getBaudRate() : null);
                NetworkManager.publishToTopic(Constants.HTTP_SETTING, CommonUtility.toJsonString(firmwareConfig), true);
            }
        }
        if (baudRateChanged && !updatedConfig.isFullFirmware()) {
            String[] channels = updatedConfig.getColorChooser().split(",");
            DevicesTabOptions.programLegacyBaudRate(updatedConfig,
                    Integer.parseInt(channels[0]), Integer.parseInt(channels[1]), Integer.parseInt(channels[2]));
        }
        if (EyeCareOptions.ldrSettingsChanged(savedConfig, updatedConfig)) {
            try {
                var response = EyeCareOptions.programLdr(updatedConfig, 4);
                if (updatedConfig.isFullFirmware()
                        && (response == null || response.getErrorCode() != Constants.HTTP_SUCCESS)) {
                    log.warn("Unable to program LDR settings on the connected device");
                }
            } catch (RuntimeException e) {
                log.warn("Unable to program LDR settings: {}", e.getMessage());
            }
        }
        if (restartRequired) {
            log.info(String.join("\n", restartReasons));
            try {
                HttpResponses.sendOk(exchange);
            } finally {
                NativeExecutor.restartNativeInstanceWithCurrentProfile();
            }
        } else {
            ObjectNode persistedConfig = ConfigurationPayload.toWebConfig(updatedConfig);
            applySavedConfiguration(savedConfig, updatedConfig, preserveBaudRate);
            HttpResponses.sendJson(exchange, Map.of("status", "OK", "config", persistedConfig));
        }
    }

    /**
     * Activate saved settings in the running instance and refresh any affected capture state.
     *
     * @param savedConfig   persisted configuration before the save
     * @param updatedConfig newly persisted configuration to apply at runtime
     * @param preserveBaudRate whether the request left the baud rate untouched
     */
    private void applySavedConfiguration(Configuration savedConfig, Configuration updatedConfig, boolean preserveBaudRate) {
        MainSingleton main = MainSingleton.getInstance();
        Configuration runningConfig = main.config != null ? main.config : savedConfig;
        // Device discovery resolves AUTO and static IP selections in the running configuration.
        if (Objects.equals(savedConfig.getOutputDevice(), updatedConfig.getOutputDevice())
                && Objects.equals(savedConfig.getStaticGlowWormIp(), updatedConfig.getStaticGlowWormIp())) {
            updatedConfig.setOutputDevice(runningConfig.getOutputDevice());
        }
        if (runningConfig.isAutomaticCapturePending()) {
            updatedConfig.setCaptureMethod(runningConfig.getCaptureMethod());
            updatedConfig.setAutomaticCapturePending(true);
        }
        if (runningConfig.isAutoDetectBlackBars() && updatedConfig.isAutoDetectBlackBars()) {
            updatedConfig.setDefaultLedMatrix(runningConfig.getDefaultLedMatrix());
        }
        boolean matrixChanged = updatedConfig.ledMatrixParamsChanged(runningConfig);
        boolean satellitesChanged = !Objects.equals(CommonUtility.JSON_MAPPER.valueToTree(runningConfig.getSatellites()),
                CommonUtility.JSON_MAPPER.valueToTree(updatedConfig.getSatellites()));
        if (!matrixChanged && !satellitesChanged) {
            // Keep tile positions edited in JavaFX and the matrix referenced by the grabber.
            updatedConfig.setLedMatrix(runningConfig.getLedMatrix());
        }
        boolean captureChanged = matrixChanged
                || !Objects.equals(updatedConfig.getOrientation(), runningConfig.getOrientation())
                || updatedConfig.getLedStartOffset() != runningConfig.getLedStartOffset()
                || updatedConfig.getMonitorNumber() != runningConfig.getMonitorNumber()
                || updatedConfig.getResamplingFactor() != runningConfig.getResamplingFactor();
        var adjustment = preserveBaudRate ? SerialManager.activeBaudRateAdjustment() : null;
        if (adjustment != null && Objects.equals(updatedConfig.getBaudRate(), adjustment.previousRate())
                && SerialManager.matchesOutputDevice(updatedConfig.getOutputDevice(), adjustment.port())) {
            updatedConfig.setBaudRate(adjustment.detectedRate());
        }
        main.config = updatedConfig;
        if (!Objects.equals(runningConfig.getRuntimeLogLevel(), updatedConfig.getRuntimeLogLevel())) {
            FireflyLuciferin.applyRuntimeLogLevel(updatedConfig);
        }
        if (!Objects.equals(runningConfig.getCubeLut(), updatedConfig.getCubeLut())) {
            CubeLutToneMap.refresh();
        }
        if (captureChanged && (main.RUNNING || ManagerSingleton.getInstance().pipelineStarting)) {
            PipelineManager.restartCapture(() -> log.info("Restarting capture after saving web settings"));
        } else if (captureChanged || satellitesChanged
                || !Objects.equals(runningConfig.getDefaultLedMatrix(), updatedConfig.getDefaultLedMatrix())) {
            PipelineManager.refreshCaptureLedState();
        }
    }

    /**
     * Calibrates or resets the LDR with the current web controls, using the shared firmware command.
     *
     * @param exchange HTTP request and response
     * @throws IOException if the request or response cannot be processed
     */
    private void handleLdrAction(HttpExchange exchange) throws IOException {
        JsonNode payload;
        try (InputStream body = exchange.getRequestBody()) {
            payload = CommonUtility.JSON_MAPPER.readTree(body);
        } catch (IOException e) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_BAD_REQUEST, "Invalid JSON payload");
            return;
        }
        if (payload == null || !payload.isObject() || !payload.path("action").isIntegralNumber()
                || !payload.path("enableLDR").isBoolean() || !payload.path("ldrTurnOff").isBoolean()
                || !payload.path("ldrInterval").isIntegralNumber() || !payload.path("ldrMin").isIntegralNumber()) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_BAD_REQUEST, "Invalid LDR request");
            return;
        }
        int action = payload.path("action").asInt();
        if (action != 2 && action != 3) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_BAD_REQUEST, "Invalid LDR action");
            return;
        }
        Configuration config = storageManager.readProfileInUseConfig();
        if (config == null) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_INTERNAL_ERROR, "Configuration not found");
            return;
        }
        try {
            EyeCareOptions.applyLdrControls(config, payload.path("enableLDR").asBoolean(),
                    payload.path("ldrTurnOff").asBoolean(), payload.path("ldrInterval").asInt(),
                    payload.path("ldrMin").asInt());
            Configuration runtime = MainSingleton.getInstance().config;
            var response = EyeCareOptions.programWithCalibrationLighting(config, action,
                    () -> MiscTabOptions.applyWebChange(runtime, "toggleLed", BooleanNode.FALSE),
                    () -> MiscTabOptions.applyWebChange(runtime, "toggleLed", BooleanNode.TRUE),
                    () -> EyeCareOptions.programLdr(config, action));
            if (config.isFullFirmware() && (response == null || response.getErrorCode() != Constants.HTTP_SUCCESS)) {
                HttpResponses.sendText(exchange, HttpURLConnection.HTTP_BAD_GATEWAY, "LDR device did not respond");
                return;
            }
            HttpResponses.sendOk(exchange);
        } catch (IllegalArgumentException e) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_BAD_REQUEST, e.getMessage());
        } catch (RuntimeException e) {
            log.warn("LDR action failed: {}", e.getMessage());
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_BAD_GATEWAY, "LDR device did not respond");
        }
    }

    /**
     * Adds or removes MQTT discovery entities using the same action as the JavaFX network tab.
     *
     * @param exchange HTTP request and response
     * @throws IOException if the request or response cannot be processed
     */
    private void handleMqttDiscovery(HttpExchange exchange) throws IOException {
        JsonNode request;
        try (InputStream body = exchange.getRequestBody()) {
            request = CommonUtility.JSON_MAPPER.readTree(body);
        } catch (IOException e) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_BAD_REQUEST, "Invalid JSON payload");
            return;
        }
        String action = request == null ? "" : request.path("action").asText();
        if (!action.equals("add") && !action.equals("remove")) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_BAD_REQUEST, "Invalid discovery action");
            return;
        }
        Configuration config = storageManager.readProfileInUseConfig();
        if (config == null || !config.isMqttEnable()) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_BAD_REQUEST, "MQTT is disabled");
            return;
        }
        NetworkTabOptions.publishDiscoveryTopics(action.equals("add"));
        HttpResponses.sendOk(exchange);
    }

    /**
     * Returns currently detected Wi-Fi networks and serial ports for provisioning.
     *
     * @param exchange HTTP request and response
     * @throws IOException if the response cannot be written
     */
    private void handleProvisioningOptions(HttpExchange exchange) throws IOException {
        HttpResponses.sendJson(exchange, Map.of(
                "ssids", ImprovOptions.wifiSsids(),
                "ports", ImprovOptions.serialPorts()));
    }

    /**
     * Validates and sends the Improv provisioning command to a selected serial device.
     *
     * @param exchange HTTP request and response
     * @throws IOException if the request or response cannot be processed
     */
    private void handleProvisionDevice(HttpExchange exchange) throws IOException {
        ImprovOptions.ProvisionRequest request;
        try (InputStream body = exchange.getRequestBody()) {
            request = ImprovOptions.fromJson(CommonUtility.JSON_MAPPER.readTree(body));
        } catch (IOException | IllegalArgumentException e) {
            log.warn("Invalid provisioning request ({})", e.getClass().getSimpleName());
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_BAD_REQUEST, "Invalid provisioning request");
            return;
        }
        String errorKey = ImprovOptions.validationError(request);
        if (errorKey != null) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_BAD_REQUEST, CommonUtility.getWord(errorKey));
            return;
        }
        try {
            boolean sent = ImprovOptions.provision(request).get(12, TimeUnit.SECONDS);
            if (sent) {
                HttpResponses.sendOk(exchange);
            } else {
                HttpResponses.sendText(exchange, HttpURLConnection.HTTP_INTERNAL_ERROR,
                        CommonUtility.getWord(LabelKey.FIRMWARE_PROVISION_NOTIFY_HEADER));
            }
        } catch (IllegalStateException e) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_CONFLICT, e.getMessage());
        } catch (Exception e) {
            log.warn("Device provisioning failed: {}", e.getMessage());
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_INTERNAL_ERROR,
                    CommonUtility.getWord(LabelKey.FIRMWARE_PROVISION_NOTIFY_HEADER));
        }
    }

    /**
     * Handles GET /getConfig, returning saved settings with the live dithering state.
     *
     * @param exchange the HTTP exchange containing the request and response
     * @throws IOException when the response cannot be written
     */
    private void handleGetConfig(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        // Expose the active or main configuration.
        Configuration config = storageManager.readProfileInUseConfig();
        if (config == null) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_INTERNAL_ERROR, "Configuration not found");
            return;
        }
        sendConfiguration(exchange, config);
    }

    /**
     * Serializes the web configuration with the live dithering state and active profile.
     *
     * @param exchange the HTTP exchange to send the response on
     * @param config   the configuration to serialize
     * @throws IOException when the response cannot be written
     */
    private void sendConfiguration(HttpExchange exchange, Configuration config) throws IOException {
        ObjectNode configNode = ConfigurationPayload.toWebConfig(config);
        MainSingleton main = MainSingleton.getInstance();
        Configuration runningConfig = main.config;
        if (runningConfig != null) {
            configNode.put(WebFieldNames.DITHERING, runningConfig.isDithering());
        }
        if (config.isFullFirmware()) {
            EyeCareOptions.firmwareLdrControls().ifPresent(controls -> {
                configNode.put(WebFieldNames.ENABLE_LDR, controls.enabled());
                configNode.put(WebFieldNames.LDR_TURN_OFF, controls.turnOff());
                configNode.put(WebFieldNames.LDR_INTERVAL, controls.interval());
                configNode.put(WebFieldNames.LDR_MIN, controls.minimum());
            });
        }
        // Include the active non-default profile.
        String profileArg = main.profileArg;
        if (profileArg != null && !profileArg.isEmpty()
                && !LabelKey.DEFAULT.equals(profileArg)
                && !CommonUtility.getWord(LabelKey.DEFAULT).equals(profileArg)) {
            configNode.put("activeProfile", profileArg);
        }
        HttpResponses.sendJson(exchange, configNode);
    }

    /**
     * Cancel startup retries and stop the config endpoint on every bound interface.
     */
    public synchronized void stop() {
        cancelStartRetry();
        stopServers();
    }

    /**
     * Release bound HTTP servers, request executors, mDNS advertising and preview resources.
     * Preserve the retry task so a partially failed startup can be attempted again.
     * Must be called while holding this server's monitor.
     */
    private void stopServers() {
        mdnsAdvertiser.stop();
        httpServers.forEach(server -> {
            try {
                server.stop(0);
            } catch (Exception ignored) {
            } finally {
                if (server.getExecutor() instanceof ExecutorService executor) {
                    executor.shutdown();
                }
            }
        });
        httpServers.clear();
        livePreviewWebHandler.stopLivePreviewWatchdog();
        GStreamerGrabber.webRtcStreamer = null;
        GStreamerGrabber.imageLivePreviewFallback = false;
        webRtcStreamer.stop();
        webRtcSignalingServer.stop();
    }

    /**
     * Starts one server per loopback or active non link local IPv4 address.
     * Retries failed binds every ten seconds until startup succeeds or {@link #stop()} is called.
     */
    @SuppressWarnings("all")
    public synchronized void start() {
        if (!httpServers.isEmpty()) {
            return;
        }
        if (!shutdownHookRegistered) {
            Runtime.getRuntime().addShutdownHook(new Thread(this::stop, "firefly-config-shutdown"));
            shutdownHookRegistered = true;
        }
        try {
            for (InetAddress address : localBindAddresses()) {
                HttpServer server = HttpServer.create(new InetSocketAddress(address, Constants.CONFIG_SERVER_DEFAULT_PORT), 0);
                server.createContext(Constants.CONFIG_ENDPOINT, withGuard(this::handleGetConfig, GET_METHOD));
                server.createContext(Constants.GET_DEVICES_ENDPOINT, withGuard(deviceEndpointHandler::handleGetDevices, GET_METHOD));
                server.createContext(Constants.FIELD_OPTIONS_ENDPOINT, withGuard(this::handleGetFieldOptions, GET_METHOD));
                server.createContext(Constants.SET_CONFIG_PAGE_ENDPOINT, withGuard(webResourceServer::handleSetConfigPage, GET_METHOD));
                server.createContext(Constants.SET_CONFIG_PAGE_JS_ENDPOINT, withGuard(webResourceServer::handleSetConfigPageJs, GET_METHOD));
                server.createContext(Constants.SET_CONFIG_CORE_JS_ENDPOINT, withGuard(webResourceServer::handleSetConfigPageJs, GET_METHOD));
                server.createContext(Constants.SET_CONFIG_DEVICE_JS_ENDPOINT, withGuard(webResourceServer::handleSetConfigPageJs, GET_METHOD));
                server.createContext(Constants.SET_CONFIG_UI_JS_ENDPOINT, withGuard(webResourceServer::handleSetConfigPageJs, GET_METHOD));
                server.createContext(Constants.SET_CONFIG_CSS_ENDPOINT, withGuard(webResourceServer::handleSetConfigCss, GET_METHOD));
                server.createContext(Constants.SET_CONFIG_DARK_CSS_ENDPOINT, withGuard(webResourceServer::handleSetConfigDarkCss, GET_METHOD));
                server.createContext(Constants.WEBRTC_PREVIEW_JS_ENDPOINT, withGuard(webResourceServer::handleWebrtcPreviewJs, GET_METHOD));
                server.createContext(Constants.SET_CONFIG_ENDPOINT, withGuard(this::handleSetConfig, POST_METHOD));
                server.createContext("/uploadCubeLut", withGuard(this::handleUploadCubeLut, POST_METHOD));
                server.createContext("/removeCubeLut", withGuard(this::handleRemoveCubeLut, POST_METHOD));
                server.createContext("/mqttDiscovery", withGuard(this::handleMqttDiscovery, POST_METHOD));
                server.createContext("/ldrAction", withGuard(this::handleLdrAction, POST_METHOD));
                server.createContext("/checkForUpdates", withGuard(this::handleCheckForUpdates, POST_METHOD));
                server.createContext("/provisioningOptions", withGuard(this::handleProvisioningOptions, GET_METHOD));
                server.createContext("/provisionDevice", withGuard(this::handleProvisionDevice, POST_METHOD));
                server.createContext(Constants.DEVICE_PREFS_ENDPOINT, withGuard(deviceEndpointHandler::handleDevicePrefs, GET_METHOD));
                server.createContext("/deviceState", withGuard(deviceEndpointHandler::handleDeviceState, POST_METHOD));
                server.createContext(Constants.FPS_ENDPOINT, withGuard(this::handleGetFps, GET_METHOD));
                server.createContext(Constants.LOG_ENDPOINT, withGuard(this::handleGetLog, GET_METHOD));
                server.createContext(Constants.SCREENSHOT_ENDPOINT, withGuard(livePreviewWebHandler::handleGetScreenshot, GET_METHOD));
                server.createContext("/screenshot/leds", withGuard(livePreviewWebHandler::handleGetLedLayout, GET_METHOD));
                server.createContext(Constants.SCREENSHOT_ENABLE_ENDPOINT, withGuard(livePreviewWebHandler::handleEnableScreenshot, POST_METHOD));
                server.createContext(Constants.LIST_PROFILES_ENDPOINT, withGuard(profileHandler::handleListProfiles, GET_METHOD));
                server.createContext(Constants.ACTIVATE_PROFILE_ENDPOINT, withGuard(profileHandler::handleActivateProfile, POST_METHOD));
                server.createContext(Constants.ADD_PROFILE_ENDPOINT, withGuard(profileHandler::handleAddProfile, POST_METHOD));
                server.createContext(Constants.REMOVE_PROFILE_ENDPOINT, withGuard(profileHandler::handleRemoveProfile, POST_METHOD));
                server.createContext(Constants.COMBO_CHANGE_ENDPOINT, withGuard(this::handleComboChange, POST_METHOD));
                server.createContext(Constants.SECTION_TITLES_ENDPOINT, withGuard(this::handleGetSectionTitles, GET_METHOD));
                server.createContext("/", withGuard(webResourceServer::handleRoot, GET_METHOD));
                server.setExecutor(Executors.newCachedThreadPool(runnable -> {
                    Thread thread = new Thread(runnable, "firefly-config-server");
                    thread.setDaemon(true);
                    return thread;
                }));
                server.start();
                httpServers.add(server);
                log.info("Config server listening on http://{}:{}", address.getHostAddress(), Constants.CONFIG_SERVER_DEFAULT_PORT);
            }
            if (httpServers.isEmpty()) {
                log.warn("No local interface found, config server not started. Retrying in 10 seconds");
                scheduleStartRetry();
                return;
            }
            mdnsAdvertiser.start(httpServers.stream().map(server -> server.getAddress().getAddress()).toList());
            GStreamerGrabber.webRtcStreamer = webRtcStreamer;
            cancelStartRetry();
        } catch (IOException e) {
            stopServers();
            log.warn("Unable to start config server: {}. Retrying in 10 seconds", e.getMessage());
            scheduleStartRetry();
        }
    }

    /**
     * Schedule a single daemon task to retry startup every ten seconds.
     * Ignore callbacks belonging to a cancelled retry executor.
     * Must be called while holding this server's monitor.
     */
    private void scheduleStartRetry() {
        if (startRetryExecutor != null) {
            return;
        }
        startRetryExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "firefly-config-start-retry");
            thread.setDaemon(true);
            return thread;
        });
        ScheduledExecutorService owner = startRetryExecutor;
        owner.scheduleWithFixedDelay(() -> {
            synchronized (this) {
                if (startRetryExecutor == owner) {
                    start();
                }
            }
        }, 10, 10, TimeUnit.SECONDS);
    }

    /**
     * Shut down the retry executor and invalidate any pending startup callbacks.
     * Must be called while holding this server's monitor.
     */
    private void cancelStartRetry() {
        if (startRetryExecutor != null) {
            startRetryExecutor.shutdown();
            startRetryExecutor = null;
        }
    }

    /**
     * Serves the choices, labels, and color correction slider metadata used to build the web settings form.
     *
     * @param exchange HTTP exchange used to send the read-only settings metadata
     * @throws IOException when the response cannot be written
     */
    private void handleGetFieldOptions(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        try {
            ObjectNode response = CommonUtility.JSON_MAPPER.createObjectNode();
            response.set("options", CommonUtility.JSON_MAPPER.valueToTree(FieldOptions.getFieldOptions()));
            response.put("audioDevicesPending", MiscTabOptions.webAudioDiscoveryPending());
            response.put("headlessMode", MainSingleton.getInstance().isHeadlessMode());
            response.set("smoothingPresets", CommonUtility.JSON_MAPPER.valueToTree(SmoothingOptions.presets()));
            response.set("bottomRowLayouts", CommonUtility.JSON_MAPPER.valueToTree(LedsConfigTabOptions.bottomRowLayouts()));
            response.set(WebFieldNames.COLOR_CORRECTION, ColorCorrectionPayload.controls());
            Map<String, String> labels = FieldOptions.getFieldLabels();
            FieldOptions.applyToggleLedLabels(labels);
            response.set("labels", CommonUtility.JSON_MAPPER.valueToTree(labels));
            HttpResponses.sendJson(exchange, response);
        } catch (RuntimeException e) {
            log.error("Unable to build web field options", e);
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_INTERNAL_ERROR, "Unable to load field options");
        }
    }

    /**
     * Handle GET /sectionTitles, returning the localized titles for every section and sub-accordion.
     *
     * @param exchange the HTTP exchange containing the request and response
     * @throws IOException when the response cannot be written
     */
    private void handleGetSectionTitles(HttpExchange exchange) throws IOException {
        ObjectNode response = CommonUtility.JSON_MAPPER.valueToTree(FieldOptions.getSectionTitles());
        HttpResponses.sendJson(exchange, response);
    }

    /**
     * Handles {@code POST /checkForUpdates} and schedules the shared manual update check once Firefly is ready.
     *
     * @param exchange the JSON request and its response
     * @throws IOException if the response cannot be written
     */
    private void handleCheckForUpdates(HttpExchange exchange) throws IOException {
        // Require a JSON request so a cross-origin HTML form cannot trigger the update.
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        if (!"application/json".equalsIgnoreCase(contentType)) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_UNSUPPORTED_TYPE, "Expected application/json");
            return;
        }
        GuiManager guiManager = MainSingleton.getInstance().guiManager;
        if (guiManager == null) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_UNAVAILABLE, "Firefly is still starting");
            return;
        }
        guiManager.requestUpdateCheck();
        exchange.sendResponseHeaders(HttpURLConnection.HTTP_ACCEPTED, -1);
        exchange.close();
    }

    /**
     * Imports a raw Cube file; the query supplies its original filename, encoded as UTF-8.
     * Uploading saves and activates the new LUT without changing other stored settings.
     */
    private void handleUploadCubeLut(HttpExchange exchange) throws IOException {
        try (InputStream input = exchange.getRequestBody()) {
            String query = exchange.getRequestURI().getRawQuery();
            String filename = null;
            if (query != null && query.startsWith("filename=")) {
                filename = URLDecoder.decode(query.substring("filename=".length()), StandardCharsets.UTF_8);
            }
            String stored = CubeLutToneMap.uploadLut(filename, input);
            HttpResponses.sendJson(exchange, Map.of("filename", stored, "luts", DisplayDialogOptions.availableLuts(),
                    "userLuts", CubeLutToneMap.listUserLuts()));
        } catch (IllegalArgumentException e) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_BAD_REQUEST, e.getMessage());
        } catch (IOException e) {
            log.warn("Unable to import cube LUT: {}", e.getMessage());
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_INTERNAL_ERROR, "Unable to store LUT file");
        }
    }

    /**
     * Removes a user-provided Cube file and disables tone mapping.
     */
    private void handleRemoveCubeLut(HttpExchange exchange) throws IOException {
        try {
            String query = exchange.getRequestURI().getRawQuery();
            String filename = query != null && query.startsWith("filename=")
                    ? URLDecoder.decode(query.substring("filename=".length()), StandardCharsets.UTF_8) : null;
            CubeLutToneMap.removeLut(filename);
            DisplayDialogController.handleCubeLutCombo(Constants.DISABLED);
            HttpResponses.sendJson(exchange, Map.of("filename", Constants.DISABLED,
                    "luts", DisplayDialogOptions.availableLuts(), "userLuts", CubeLutToneMap.listUserLuts()));
        } catch (IllegalArgumentException e) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_BAD_REQUEST, e.getMessage());
        } catch (IOException e) {
            log.warn("Unable to remove cube LUT: {}", e.getMessage());
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_INTERNAL_ERROR, "Unable to remove LUT file");
        }
    }

    /**
     * Handles a live settings edit and returns color preview data for calibration requests.
     *
     * @param exchange HTTP exchange carrying the JSON edit and receiving its result
     * @throws IOException when the request cannot be closed or the response cannot be written
     */
    private void handleComboChange(HttpExchange exchange) throws IOException {
        JsonNode payload;
        try (InputStream requestBody = exchange.getRequestBody()) {
            payload = CommonUtility.JSON_MAPPER.readTree(requestBody);
        } catch (IOException e) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_BAD_REQUEST, "Invalid JSON payload");
            return;
        }
        if (payload == null || !payload.isObject()) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_BAD_REQUEST, "Expected a settings object");
            return;
        }
        String comboName = payload.has(WebFieldNames.COMBO_NAME) ? payload.get(WebFieldNames.COMBO_NAME).asText() : "";
        JsonNode valueNode = payload.has(WebFieldNames.VALUE) ? payload.get(WebFieldNames.VALUE) : null;
        try {
            if (WebFieldNames.COLOR_CORRECTION.equals(comboName)) {
                HttpResponses.sendJson(exchange, previewColorCorrection(valueNode));
            } else {
                log.info("Web combo change: {} = {}", comboName, valueNode);
                applyComboChange(comboName, valueNode);
                HttpResponses.sendOk(exchange);
            }
        } catch (IllegalArgumentException e) {
            HttpResponses.sendText(exchange, HttpURLConnection.HTTP_BAD_REQUEST, e.getMessage());
        }
    }

    /**
     * Applies live calibration edits and computes the sample with the desktop correction pipeline.
     *
     * @param request JSON settings containing the preview hue in degrees and optional slider edits
     * @return original RGB values, estimated LED channel values, swatch RGB values, and an RGBW mode flag
     * @throws IllegalArgumentException if the request is invalid or the running configuration is unavailable
     */
    private Map<String, Object> previewColorCorrection(JsonNode request) {
        if (request == null || !request.isObject()) {
            throw new IllegalArgumentException("Expected calibration settings");
        }
        Color before = ColorCorrectionPayload.referenceColor(request.get("hue"));
        synchronized (configSaveLock) {
            Configuration config = MainSingleton.getInstance().config;
            if (config == null) {
                throw new IllegalArgumentException("Configuration not found");
            }
            ColorCorrectionPayload.apply(config, request.get("edits"));
            Color adjusted = ImageProcessor.manageColors(before);
            var after = ColorUtilities.calculateRgbMode(adjusted.getRed(), adjusted.getGreen(), adjusted.getBlue());
            Color displayed = ColorUtilities.rgbPreview(after);
            int mode = config.getColorMode();
            return Map.of(
                    "before", List.of(before.getRed(), before.getGreen(), before.getBlue()),
                    "after", List.of(after.getRed(), after.getGreen(), after.getBlue(), after.getWhite()),
                    "display", List.of(displayed.getRed(), displayed.getGreen(), displayed.getBlue()),
                    "rgbw", mode >= 2 && mode <= 4);
        }
    }

    /**
     * Apply a web selection to the running configuration and schedule a capture restart
     * when the selected setting requires one.
     *
     * @param comboName name of the setting that changed
     * @param value     JSON value supplied by the web client
     * @throws IllegalArgumentException if a required value is missing or invalid
     */
    private void applyComboChange(String comboName, JsonNode value) {
        if (WebFieldNames.DITHERING.equals(comboName)) {
            if (value == null || !value.isBoolean()) {
                throw new IllegalArgumentException(WebFieldNames.DITHERING + " must be boolean");
            }
            synchronized (configSaveLock) {
                MainSingleton.getInstance().config.setDithering(value.booleanValue());
            }
            return;
        }
        if (WebFieldNames.ENABLE_AUTOMATIC_GAMMA.equals(comboName)
                || WebFieldNames.GAMMA_LEVEL.equals(comboName)) {
            if (value == null || value.isNull()) throw new IllegalArgumentException("Missing adaptive gamma value");
            Configuration config = MainSingleton.getInstance().config;
            if (WebFieldNames.ENABLE_AUTOMATIC_GAMMA.equals(comboName)) {
                if (!value.isBoolean()) throw new IllegalArgumentException("Adaptive gamma must be boolean");
                GammaOptions.apply(config, value.asBoolean(), config.getGammaLevel());
            } else {
                GammaOptions.apply(config, config.isEnableAutomaticGamma(), value.asText());
            }
            return;
        }
        if (Set.of(WebFieldNames.EMA_ALPHA, WebFieldNames.FRAME_INSERTION_TARGET,
                WebFieldNames.SMOOTHING_TARGET_FRAMERATE).contains(comboName)) {
            if (value == null || value.isNull()) throw new IllegalArgumentException("Missing smoothing value");
            Configuration config = MainSingleton.getInstance().config;
            float alpha = comboName.equals(WebFieldNames.EMA_ALPHA) ? Float.parseFloat(value.asText()) : config.getEmaAlpha();
            int frames = comboName.equals(WebFieldNames.FRAME_INSERTION_TARGET) ? Integer.parseInt(value.asText()) : config.getFrameInsertionTarget();
            int target = comboName.equals(WebFieldNames.SMOOTHING_TARGET_FRAMERATE) ? Integer.parseInt(value.asText()) : config.getSmoothingTargetFramerate();
            SmoothingOptions.applyControls(config, alpha, frames, target);
            PipelineManager.restartCapture(CommonUtility::run);
            return;
        }
        if (MiscTabOptions.applyWebChange(MainSingleton.getInstance().config, comboName, value)) {
            return;
        }
        String valueText = value != null ? value.asText() : "";
        if (valueText == null || valueText.isEmpty()) {
            return;
        }
        switch (comboName) {
            case WebFieldNames.CUBE_LUT ->
                    CommonUtility.delayMilliseconds(() -> DisplayDialogController.handleCubeLutCombo(valueText), 200);
            case WebFieldNames.RESAMPLING_FACTOR -> CommonUtility.delayMilliseconds(() -> {
                Enums.ResamplingFactor rf = Enums.ResamplingFactor.findByValue(Integer.parseInt(valueText));
                if (rf != null) {
                    PipelineManager.restartCapture(CommonUtility::run, () -> {
                        Configuration config = MainSingleton.getInstance().config;
                        config.setResamplingFactor(rf.getResamplingFactorValue());
                        if (config.hasCaptureDevice()) {
                            config.setCaptureDevice(CaptureDeviceUtilities.findPixelFormat(config.getCaptureDeviceFriendlyName(), config));
                        }
                    });
                }
            }, 200);
            case WebFieldNames.EFFECT_SELECT -> {
                // effectSelect options use the base i18n key as value (see FieldOptions.effectOptions);
                // fall back to the localized label for back-compat with older clients.
                Enums.Effect effect = LocalizedEnum.fromBaseStr(Enums.Effect.class, valueText);
                if (effect == null) {
                    effect = LocalizedEnum.fromStr(Enums.Effect.class, valueText);
                }
                if (effect != null) {
                    NetworkManager.setEffect(effect.getBaseI18n());
                }
            }
            default -> {
                // Not yet wired
            }
        }
    }

    /**
     * Human readable description of the method allowed by a guard predicate.
     *
     * @param methodAllowed the predicate deciding which method the handler accepts
     * @return the method name the guard allows
     */
    private String methodAllowedDescription(Predicate<String> methodAllowed) {
        for (String candidate : List.of("GET", "POST")) {
            if (methodAllowed.test(candidate)) {
                return candidate;
            }
        }
        return "GET";
    }

    /**
     * Wraps a handler with CORS and method validation.
     *
     * @param handler       the handler to guard
     * @param methodAllowed the predicate deciding which method the handler accepts
     * @return the guarded handler
     */
    private HttpHandler withGuard(HttpHandler handler, Predicate<String> methodAllowed) {
        return exchange -> {
            try {
                if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
                    exchange.getResponseHeaders().add("Access-Control-Allow-Origin", "http://localhost");
                    exchange.getResponseHeaders().add("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
                    exchange.getResponseHeaders().add("Access-Control-Allow-Headers", "Content-Type");
                    exchange.sendResponseHeaders(HttpURLConnection.HTTP_NO_CONTENT, -1);
                    exchange.close();
                    return;
                }
                if (!methodAllowed.test(exchange.getRequestMethod())) {
                    HttpResponses.sendText(exchange, HttpURLConnection.HTTP_BAD_METHOD,
                            "Only the " + methodAllowedDescription(methodAllowed) + " method is supported");
                    return;
                }
                handler.handle(exchange);
            } catch (IOException e) {
                log.error("Config server request failed: {}", e.getMessage());
            }
        };
    }

    /**
     * Plain data holder for the current framerate counters, JSON friendly.
     *
     * @param producing the producer framerate (frames captured per second)
     * @param consuming the consumer framerate (frames written to the LED per second)
     * @param fireflyUpdateAvailable whether a newer Firefly release has been found
     * @param glowWormUpdateAvailable whether a connected Glow Worm device needs a firmware update
     * @param glowWormUpdateInProgress whether connected Glow Worm devices are being updated
     * @param waitingForSatellites whether startup has waited at least 15 seconds for configured satellites
     * @param trayIconImage current tray image resource, used to refresh the web logo on changes
     * @param adaptiveGamma current effective gamma, also published via MQTT
     * @param hdrActive whether HDR has been detected
     * @param aspectRatio current capture aspect ratio, including automatic black bar detection
     * @param smoothing localized smoothing level, empty when smoothing is disabled
     * @param captureSourceUnavailable localized warning for the missing capture source, null when available
     * @param mqttConnectionError localized warning for a failed MQTT connection, null when connected or disabled
     * @param baudRateAdjustment automatic correction to the active serial profile, null when absent
     * @param baudRateScanNotice localized status message while testing alternative serial speeds, null when idle
     */
    public record FpsDto(float producing, float consuming, boolean fireflyUpdateAvailable,
                         boolean glowWormUpdateAvailable, boolean glowWormUpdateInProgress, boolean waitingForSatellites, String trayIconImage,
                         Double adaptiveGamma, boolean hdrActive, String aspectRatio, String smoothing,
                         String captureSourceUnavailable, String mqttConnectionError,
                         SerialManager.BaudRateAdjustment baudRateAdjustment, String baudRateScanNotice) {
    }
}
