/*
  PipelineManager.java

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

import javafx.scene.control.Alert;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.dpsoftware.FireflyLuciferin;
import org.dpsoftware.LEDCoordinate;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.NativeExecutor;
import org.dpsoftware.audio.*;
import org.dpsoftware.config.*;
import org.dpsoftware.grabber.DbusScreenCast;
import org.dpsoftware.grabber.GStreamerGrabber;
import org.dpsoftware.grabber.GrabberSingleton;
import org.dpsoftware.grabber.ImageProcessor;
import org.dpsoftware.gui.GuiManager;
import org.dpsoftware.gui.GuiSingleton;
import org.dpsoftware.gui.LabelKey;
import org.dpsoftware.gui.elements.DisplayInfo;
import org.dpsoftware.gui.elements.GlowWormDevice;
import org.dpsoftware.gui.elements.Satellite;
import org.dpsoftware.managers.dto.AudioDevice;
import org.dpsoftware.managers.dto.ColorDto;
import org.dpsoftware.managers.dto.StateDto;
import org.dpsoftware.managers.dto.UnsubscribeInstanceDto;
import org.dpsoftware.network.MessageClient;
import org.dpsoftware.network.NetworkSingleton;
import org.dpsoftware.utilities.CommonUtility;
import org.freedesktop.dbus.DBusPath;
import org.freedesktop.dbus.FileDescriptor;
import org.freedesktop.dbus.connections.impl.DBusConnection;
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder;
import org.freedesktop.dbus.exceptions.DBusException;
import org.freedesktop.dbus.matchrules.DBusMatchRule;
import org.freedesktop.dbus.matchrules.DBusMatchRuleBuilder;
import org.freedesktop.dbus.messages.constants.MessageTypes;
import org.freedesktop.dbus.types.UInt32;
import org.freedesktop.dbus.types.Variant;
import org.freedesktop.gstreamer.ElementFactory;
import org.freedesktop.gstreamer.Plugin;

import java.awt.*;
import java.io.IOException;
import java.util.*;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Manage high performance pipeline for screen grabbing
 */
@Slf4j
public class PipelineManager {

    public ScheduledExecutorService scheduledExecutorService;
    UpgradeManager upgradeManager = new UpgradeManager();

    /**
     * Uses D-BUS to get the XDG ScreenCast stream ID & pipewire filedescriptor
     *
     * @return XDG ScreenCast stream details containing the ID from org.freedesktop.portal.ScreenCast:Start and
     * FileDescriptor from org.freedesktop.portal.ScreenCast:OpenPipeWireRemote.
     * Note: Restore tokens become invalid if the display enters standby mode or the user logs out.
     * To resume screen capture, the application must be restarted — this process is handled automatically by Luciferin.
     * @throws RuntimeException on any concurrency or D-BUS issues
     */
    @SuppressWarnings("all")
    public static XdgStreamDetails getXdgStreamDetails() {
        try {
            log.debug("Waiting for Wayland token...");
            MainSingleton.getInstance().waitingWaylandToken = true;
            AtomicBoolean restoreTokenMatch = new AtomicBoolean(false);
            AtomicBoolean alertShown = new AtomicBoolean(false);
            CompletableFuture<Void> sourcesSelectedMaybe = new CompletableFuture<>();
            CompletableFuture<String> sessionHandleMaybe = new CompletableFuture<>();
            CompletableFuture<Integer> streamIdMaybe = new CompletableFuture<>();
            DBusConnection dBusConnection = DBusConnectionBuilder.forSessionBus().build(); // cannot free/close this for the duration of the capture
            DbusScreenCast screenCastIface = dBusConnection.getRemoteObject("org.freedesktop.portal.Desktop", "/org/freedesktop/portal/desktop", DbusScreenCast.class);
            String handleToken = (Constants.FIREFLY_LUCIFERIN + MainSingleton.getInstance().whoAmI).replaceAll("-", "").replaceAll(" ", "");
            DBusMatchRule matchRule = DBusMatchRuleBuilder.create()
                    .withType(MessageTypes.SIGNAL)
                    .withInterface("org.freedesktop.portal.Request")
                    .withMember("Response")
                    .build();
            dBusConnection.addGenericSigHandler(matchRule, signal -> {
                try {
                    if (signal.getParameters().length == 2 // verify amount of arguments
                            && signal.getParameters()[0] instanceof UInt32 // verify argument types
                            && signal.getParameters()[1] instanceof LinkedHashMap
                            && ((UInt32) signal.getParameters()[0]).intValue() == 0 // verify success-code
                    ) {
                        var parameters = (LinkedHashMap<?, ?>) signal.getParameters()[1];

                        // parse signal & set appropriate Future as the result
                        if (parameters.isEmpty()) {
                            sourcesSelectedMaybe.complete(null);
                        } else if (parameters.containsKey("session_handle")) {
                            var sessionHandle = (Variant<?>) parameters.get("session_handle");
                            sessionHandleMaybe.complete((String) sessionHandle.getValue());
                        } else if (parameters.containsKey("streams")) {
                            var restoreTokenVariant = (Variant<?>) parameters.get("restore_token");

                            if (restoreTokenVariant != null) {
                                restoreTokenMatch.set(true);
                                String restoreToken = (String) restoreTokenVariant.getValue();

                                try {
                                    if (!restoreToken.equals(MainSingleton.getInstance().config.getScreenCastRestoreToken())) {
                                        MainSingleton.getInstance().config.setScreenCastRestoreToken(restoreToken);
                                        StorageManager storageManager = new StorageManager();
                                        storageManager.writeConfig(MainSingleton.getInstance().config, null);
                                    }
                                } catch (IOException e) {
                                    log.error("Can't write config file.", e);
                                }
                            }

                            // Extract stream ID
                            var streamsVariant = (Variant<?>) parameters.get("streams");
                            var streams = (List<?>) streamsVariant.getValue();
                            var streamData = (Object[]) streams.get(0);
                            var streamId = (UInt32) streamData[0];
                            streamIdMaybe.complete(streamId.intValue());
                            MainSingleton.getInstance().waitingWaylandToken = false;
                            log.debug("Token received: {}", restoreTokenMatch.get());
                        }
                    }
                } catch (DBusException e) {
                    throw new RuntimeException(e); // couldn't parse, fail early
                }
            });
            screenCastIface.CreateSession(Map.of("session_handle_token", new Variant<>(handleToken)));
            DBusPath receivedSessionHandle = new DBusPath(sessionHandleMaybe.get());
            String restoreToken = MainSingleton.getInstance().config.getScreenCastRestoreToken();
            Map<String, Variant<?>> selectSourcesMap = new HashMap<>() {{
                put("multiple", new Variant<>(false));
                put("types", new Variant<>(new UInt32(1 | 2))); // bitmask, 1 - screens, 2 - windows
                put("persist_mode", new Variant<>(new UInt32(2)));
            }};
            if (restoreToken != null && !restoreToken.isEmpty()) {
                selectSourcesMap.put("restore_token", new Variant<>(restoreToken));
            }

            screenCastIface.SelectSources(receivedSessionHandle, selectSourcesMap);
            sourcesSelectedMaybe.get(); // Wait until source selection is ready

            if (NativeExecutor.isWayland() && (MainSingleton.getInstance().config.getScreenCastRestoreToken() == null || MainSingleton.getInstance().config.getScreenCastRestoreToken().isEmpty())) {
                showChooseDisplayAlert();
                alertShown.set(true);
            }

            screenCastIface.Start(receivedSessionHandle, "", Collections.emptyMap());

            // Do not call the synchronous D-Bus method on the signal receiver thread.
            int streamId = streamIdMaybe.get();
            FileDescriptor fileDescriptor = screenCastIface.OpenPipeWireRemote(receivedSessionHandle, Collections.emptyMap());
            return new XdgStreamDetails(streamId, fileDescriptor);
        } catch (Exception e) {
            log.error(e.getMessage(), e);
        }
        return null;
    }

    /**
     * Show an alert that inform the user to select the appropriate screen for recording
     */
    private static void showChooseDisplayAlert() {
        DisplayManager displayManager = new DisplayManager();
        if (displayManager.displayNumber() > 1) {
            String displayName = displayManager.getDisplayName(MainSingleton.getInstance().whoAmI - 1);
            MainSingleton.getInstance().guiManager.showAlert(Constants.FIREFLY_LUCIFERIN, CommonUtility.getWord(LabelKey.WAYLAND_SCREEN_REC_PERMISSION).replace("{0}", displayName),
                    CommonUtility.getWord(LabelKey.WAYLAND_SCREEN_REC_PERMISSION_CONTEXT).replace("{0}", displayName), Alert.AlertType.INFORMATION);
        }
    }

    /**
     * Calculate correct Pipeline for Linux
     *
     * @return params for Linux Pipeline
     */
    public static String getLinuxPipelineParams(java.util.function.Supplier<XdgStreamDetails> streamDetails) {
        MainSingleton main = MainSingleton.getInstance();
        Configuration.CaptureMethod method = Configuration.CaptureMethod.valueOf(main.getConfig().getCaptureMethod());
        String pipeline = getPipeline(switch (method) {
            case PIPEWIREXDG -> Constants.GSTREAMER_PIPELINE_PIPEWIREXDG;
            case PIPEWIREXDG_NVIDIA -> Constants.GSTREAMER_PIPELINE_PIPEWIREXDG_CUDA;
            case PIPEWIREXDG_AMD_HIP -> Constants.GSTREAMER_PIPELINE_PIPEWIREXDG_AMD_HIP;
            case PIPEWIREXDG_AMD_INTEL -> Constants.GSTREAMER_PIPELINE_PIPEWIREXDG_AMD_INTEL;
            case PIPEWIREXDG_OPENGL -> Constants.GSTREAMER_PIPELINE_PIPEWIREXDG_OPENGL;
            case USB_VIDEO -> Constants.GSTREAMER_PIPELINE_V4L2_ETX_SRC;
            case USB_VIDEO_NVIDIA -> Constants.GSTREAMER_PIPELINE_V4L2_ETX_SRC_CUDA;
            case USB_VIDEO_AMD_HIP -> Constants.GSTREAMER_PIPELINE_V4L2_ETX_SRC_AMD_HIP;
            case USB_VIDEO_AMD_INTEL -> Constants.GSTREAMER_PIPELINE_V4L2_AMD_INTEL;
            case USB_VIDEO_OPENGL -> Constants.GSTREAMER_PIPELINE_V4L2_OPENGL;
            case XIMAGESRC_NVIDIA -> Constants.GSTREAMER_PIPELINE_XIMAGESRC_CUDA;
            case XIMAGESRC -> Constants.GSTREAMER_PIPELINE_XIMAGESRC;
            default -> throw new IllegalArgumentException("Unsupported Linux capture method: " + method);
        });
        if (method.isUsb()) {
            // Expanding MJPEG can add jpegdec, which must also pass preflight.
            pipeline = setUsbVideoPipelineParams(pipeline);
        }
        if (EnvConstants.CUSTOM_GSTREAMER_PIPELINE == null) {
            if (Configuration.CaptureMethod.isNvidia(method.name())) {
                // A registry scanned without CUDA can omit factories available to this process.
                try (Plugin nvcodec = Plugin.loadByName("nvcodec")) {
                    if (nvcodec == null) {
                        throw new MissingCaptureElementException("nvcodec", null);
                    }
                }
            }
            requireCaptureElements(pipeline);
        }
        if (method.isPipewire()) {
            XdgStreamDetails details = streamDetails.get();
            if (details == null) {
                throw new IllegalStateException("Cannot acquire the Wayland capture stream");
            }
            pipeline = pipeline.replace("{1}", String.valueOf(details.fileDescriptor.getIntFileDescriptor()))
                    .replace("{2}", details.streamId.toString());
        } else if (!method.isUsb()) {
            pipeline = replaceWithMonitorInfo(main, pipeline);
        }
        log.debug("Pipeline: {}", pipeline);
        return pipeline;
    }

    /**
     * Exception carrying the unavailable element name for concise capture logs.
     */
    @Getter
    public static final class MissingCaptureElementException extends IllegalStateException {
        private final String element;
        public MissingCaptureElementException(String element, Throwable cause) {
            super("Missing GStreamer element: " + element, cause);
            this.element = element;
        }
    }

    /**
     * Rejects unavailable factories before parsing a built-in capture pipeline.
     * Instantiates CUDA elements to verify that cached factory registrations can still be used.
     *
     * @param pipeline built-in capture pipeline description
     * @throws MissingCaptureElementException if a required factory is missing or a CUDA element cannot be created
     */
    public static void requireCaptureElements(String pipeline) {
        for (String element : captureElements(pipeline)) {
            try {
                if (element.startsWith("cuda")) {
                    // A cached CUDA factory can exist even when nvcodec cannot create the filter.
                    ElementFactory.make(element, null).dispose();
                } else {
                    ElementFactory.find(element).dispose();
                }
            } catch (IllegalArgumentException failure) {
                throw new MissingCaptureElementException(element, failure);
            }
        }
    }

    /**
     * Built-in pipelines are linear; caps and placeholders are not element factories.
     */
    static List<String> captureElements(String pipeline) {
        List<String> elements = new ArrayList<>();
        for (String segment : pipeline.split("!")) {
            String trimmed = segment.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String element = trimmed.split("\\s+", 2)[0];
            if (!element.contains("/") && !element.startsWith("{") && !element.endsWith(".")) {
                elements.add(element);
            }
        }
        return elements;
    }

    /**
     * Configures the USB video pipeline parameters by replacing specific placeholders in the provided GStreamer
     * pipeline string with appropriate values based on the application configuration.
     *
     * @param gstreamerPipeline the GStreamer pipeline string containing placeholders
     * @return a string representing the updated GStreamer pipeline with the placeholders
     */
    public static String setUsbVideoPipelineParams(String gstreamerPipeline) {
        MainSingleton main = MainSingleton.getInstance();
        gstreamerPipeline = gstreamerPipeline
                .replace("{1}", (Enums.VideoDeviceFormat.MJPG == main.getConfig().getCaptureDevice().getBestFormat()) ? Constants.VIDEO_MJPG : Constants.VIDEO_RAW)
                .replace("{2}", String.valueOf(main.getConfig().getCaptureDevice().getSuggestedWidth()))
                .replace("{3}", String.valueOf(main.getConfig().getCaptureDevice().getSuggestedHeight()))
                .replace("{4}", String.valueOf(main.getConfig().getCaptureDevice().getMaxFps()));
        gstreamerPipeline = GStreamerGrabber.setScaling(gstreamerPipeline, main);
        return gstreamerPipeline;
    }

    /**
     * Replaces placeholders in the provided pipeline string with monitor-specific information
     * based on the display configuration of the system.
     *
     * @param main     an instance of MainSingleton containing the application configuration,
     *                 including the monitor number to retrieve display info.
     * @param pipeline the GStreamer pipeline string containing placeholders ({0}, {1}, {2}, {3})
     *                 to be replaced with the respective monitor's dimensions and position.
     * @return a string representing the pipeline with the monitor-specific details substituted into it.
     */
    private static String replaceWithMonitorInfo(MainSingleton main, String pipeline) {
        String gstreamerPipeline;
        DisplayManager displayManager = new DisplayManager();
        List<DisplayInfo> displayList = displayManager.getDisplayList();
        DisplayInfo monitorInfo = displayList.get(main.getConfig().getMonitorNumber());
        gstreamerPipeline = pipeline.replace("{0}", String.valueOf((int) (monitorInfo.getMinX() + 1)))
                .replace("{1}", String.valueOf((int) (monitorInfo.getMinX() + monitorInfo.getWidth() - 1)))
                .replace("{2}", String.valueOf((int) (monitorInfo.getMinY())))
                .replace("{3}", String.valueOf((int) (monitorInfo.getMinY() + monitorInfo.getHeight() - 1)));
        return gstreamerPipeline;
    }

    /**
     * Message offered to the queue is sent to the LED strip, if multi screen single instance, is sent via TCP Socket to the main instance
     * EMA and white balance run on full-precision values, converting to 8-bit only before serialization or offering to the queue.
     *
     * @param ledsFloat color floats [0..255] to be sent to the LED strip
     */
    public static void offerToTheQueue(org.dpsoftware.grabber.ColorFloat[] ledsFloat) {
        ImageProcessor.exponentialMovingAverage(ledsFloat);
        ImageProcessor.adjustStripWhiteBalance(ledsFloat);
        boolean dithering = MainSingleton.getInstance().config.isDithering();
        // Convert to 8-bit only here, final quantization point
        Color[] leds = new Color[ledsFloat.length];
        for (int i = 0; i < ledsFloat.length; i++) {
            leds[i] = dithering ? ledsFloat[i].toDitheredColor(i) : ledsFloat[i].toColor();
        }
        if (CommonUtility.isSingleDeviceMultiScreen()) {
            if (NetworkSingleton.getInstance().msgClient == null) {
                NetworkSingleton.getInstance().msgClient = new MessageClient();
            }
            if (!NetworkSingleton.getInstance().msgClient.startConnection(Constants.MSG_SERVER_HOST, Constants.MSG_SERVER_PORT)) {
                return;
            }
            StringBuilder sb = new StringBuilder();
            sb.append(MainSingleton.getInstance().whoAmI).append(",");
            for (Color color : leds) {
                sb.append(color.getRGB()).append(",");
            }
            NetworkSingleton.getInstance().msgClient.sendMessage(sb.toString());
        } else {
            MainSingleton.getInstance().offerLatestFrame(leds);
        }
    }

    /**
     * Search if all the configured satellites are engaged
     *
     * @return boolean if all satellites are engaged
     */
    public static boolean isSatellitesEngaged() {
        boolean result = true;
        for (Map.Entry<String, Satellite> sat : MainSingleton.getInstance().config.getSatellites().entrySet()) {
            result = GuiSingleton.getInstance().deviceTableData.stream().anyMatch(e -> e.getDeviceIP().equals(sat.getKey()));
            if (!result) break;
        }
        return result;
    }

    /**
     * Queue a capture restart with an optional action before capture stops.
     *
     * @param commandBefore action to run before stopping capture, or {@code null}
     */
    public static void restartCapture(Runnable commandBefore) {
        restartCapture(commandBefore, null, false);
    }

    /**
     * Queue a capture restart with optional actions before stopping and resuming capture.
     *
     * @param commandBefore action to run before stopping capture, or {@code null}
     * @param commandAfter  action to run after the delay and before refreshing the LED state, or {@code null}
     */
    public static void restartCapture(Runnable commandBefore, Runnable commandAfter) {
        restartCapture(commandBefore, commandAfter, false);
    }

    /**
     * Queue the stop operation on the JavaFX thread or the headless worker.
     * After the restart delay, refresh the LED state and resume capture.
     *
     * @param commandBefore action to run before stopping capture, or {@code null}
     * @param commandAfter  action to run after the delay and before refreshing the LED state, or {@code null}
     * @param pipelineOnly  whether to stop only the pipeline and omit the firmware STOP command
     */
    public static void restartCapture(Runnable commandBefore, Runnable commandAfter, boolean pipelineOnly) {
        GuiManager.runLater(() -> {
            if (commandBefore != null) commandBefore.run();
            if (pipelineOnly) {
                MainSingleton.getInstance().guiManager.stopPipeline();
            } else {
                MainSingleton.getInstance().guiManager.stopCapturingThreads(MainSingleton.getInstance().RUNNING);
            }
            CommonUtility.delaySeconds(() -> {
                if (commandAfter != null) commandAfter.run();
                refreshCaptureLedState();
                MainSingleton.getInstance().guiManager.startCapturingThreads();
            }, Constants.TIME_TO_RESTART_CAPTURE);
        });
    }

    /**
     * Refresh LED-related runtime caches before the capture pipeline starts again.
     */
    public static void refreshCaptureLedState() {
        Configuration config = MainSingleton.getInstance().config;
        if (config == null || config.getLedMatrix() == null || config.getLedMatrixInUse(config.getDefaultLedMatrix()) == null) {
            return;
        }
        if (NetworkSingleton.getInstance().messageServer != null) {
            NetworkSingleton.getInstance().messageServer.initNumLed();
        }
        FireflyLuciferin.setLedNumber(config.getDefaultLedMatrix());
        LinkedHashMap<Integer, LEDCoordinate> ledMatrix = config.getLedMatrixInUse(config.getDefaultLedMatrix());
        GrabberSingleton.getInstance().ledMatrix = ledMatrix;
        GStreamerGrabber.ledMatrix = ledMatrix;
        if (MainSingleton.getInstance().sharedQueue != null) {
            MainSingleton.getInstance().sharedQueue.clear();
        }
        ImageProcessor.resetPreviousColors();
    }

    /**
     * Check for satellites orphans
     *
     * @return true if there is a satellite that is configured on a LED zone that doesn't exist in the ledmatrix
     */
    private static boolean checkForSatelliteOrphans() {
        boolean orphanSatellite = false;
        if (MainSingleton.getInstance().config != null && MainSingleton.getInstance().config.getSatellites() != null && !MainSingleton.getInstance().config.getSatellites().isEmpty()) {
            Configuration conf = MainSingleton.getInstance().config;
            for (Map.Entry<String, Satellite> sat : conf.getSatellites().entrySet()) {
                LinkedHashMap<Integer, LEDCoordinate> ledMatrix = conf.getLedMatrixInUse(conf.getDefaultLedMatrix());
                boolean found = ledMatrix.values().stream().anyMatch(led -> sat.getValue().getZone().equals(led.getZone()));
                if (!found) {
                    orphanSatellite = true;
                    for (Enums.PossibleZones zone : Enums.PossibleZones.values()) {
                        if (zone.getBaseI18n().equals(sat.getValue().getZone())) {
                            orphanSatellite = false;
                        }
                    }
                    break;
                }
            }
            return orphanSatellite;
        }
        return false;
    }

    /**
     * Start high performance pipeline, MQTT or Serial managed (FULL or LIGHT firmware)
     */
    public void startCapturePipeline() {
        GuiSingleton.getInstance().waitingForSatellites = false;
        refreshCaptureLedState();
        boolean orphanSat = checkForSatelliteOrphans();
        if (orphanSat) {
            MainSingleton.getInstance().guiManager.showLocalizedNotification(LabelKey.SAT_ZONE_ERROR_TITLE, LabelKey.SAT_ZONE_ERROR, Constants.FIREFLY_LUCIFERIN, TrayIcon.MessageType.ERROR);
            return;
        }
        ManagerSingleton.getInstance().pipelineStarting = true;
        ManagerSingleton.getInstance().pipelineStopping = false;
        if (CommonUtility.isSingleDeviceMainInstance() || !CommonUtility.isSingleDeviceMultiScreen()) {
            initAudioCapture();
        }
        if ((ManagerSingleton.getInstance().client != null) || MainSingleton.getInstance().config.isFullFirmware()) {
            startWiFiMqttManagedPipeline();
        } else {
            startSerialManagedPipeline();
        }
    }

    /**
     * Initialize audio loopback, software or native based on the OS availability
     */
    void initAudioCapture() {
        AudioUtility audioLoopback;
        audioLoopback = new AudioLoopbackNative();
        Enums.Effect effectInUse = LocalizedEnum.fromBaseStr(Enums.Effect.class, MainSingleton.getInstance().config.getEffect());
        Enums.Effect lastEffectInUseFromConfig = LocalizedEnum.fromBaseStr(Enums.Effect.class, ManagerSingleton.getInstance().lastEffectInUse);
        boolean startAudioCapture = isStartAudioCapture(effectInUse, lastEffectInUseFromConfig);
        if (startAudioCapture) {
            Map<String, AudioDevice> loopbackDevices = audioLoopback.getLoopbackDevices();
            // if there is no native audio loopback (example stereo mix), fallback to software audio loopback using WASAPI
            if (loopbackDevices != null && !loopbackDevices.isEmpty()
                    && MainSingleton.getInstance().config.getAudioDevice().equals(Enums.Audio.DEFAULT_AUDIO_OUTPUT_NATIVE.getBaseI18n())) {
                log.info("Starting native audio loopback.");
                audioLoopback.startVolumeLevelMeter();
            } else {
                audioLoopback = new AudioLoopbackSoftware();
                loopbackDevices = audioLoopback.getLoopbackDevices();
                if (loopbackDevices != null && !loopbackDevices.isEmpty()) {
                    log.info("Starting software audio loopback.");
                    audioLoopback.startVolumeLevelMeter();
                }
            }
        } else {
            audioLoopback.stopVolumeLevelMeter();
        }
    }

    /**
     * Check is audio capturing is needed
     *
     * @param effectInUse               name of the effect to use
     * @param lastEffectInUseFromConfig previous effect in use
     * @return true if audio capture is needed
     */
    private boolean isStartAudioCapture(Enums.Effect effectInUse, Enums.Effect lastEffectInUseFromConfig) {
        boolean startAudioCapture = false;
        switch (effectInUse) {
            case MUSIC_MODE_VU_METER, MUSIC_MODE_VU_METER_DUAL, MUSIC_MODE_BRIGHT, MUSIC_MODE_RAINBOW ->
                    startAudioCapture = true;
        }
        if (lastEffectInUseFromConfig != null) {
            switch (lastEffectInUseFromConfig) {
                case MUSIC_MODE_VU_METER, MUSIC_MODE_VU_METER_DUAL, MUSIC_MODE_BRIGHT, MUSIC_MODE_RAINBOW ->
                        startAudioCapture = true;
            }
        }
        return startAudioCapture;
    }

    /**
     * Start high performance Serial pipeline, LIGHT firmware required
     */
    private void startSerialManagedPipeline() {
        scheduledExecutorService = Executors.newScheduledThreadPool(1);
        Runnable framerateTask = () -> {
            // Waiting Device to Use, check if the connected device match the minimum firmware version requirements for this Firefly Luciferin version
            Boolean firmwareMatchMinRequirements = upgradeManager.firmwareMatchMinimumRequirements();
            if (CommonUtility.isSingleDeviceOtherInstance() || firmwareMatchMinRequirements != null) {
                if (CommonUtility.isSingleDeviceOtherInstance() || firmwareMatchMinRequirements) {
                    setRunning();
                    MainSingleton.getInstance().guiManager.trayIconManager.setTrayIconImage(Enums.PlayerStatus.PLAY);
                } else {
                    stopForFirmwareUpgrade();
                }
            } else {
                log.info("Waiting serial device for my instance...");
            }
        };
        scheduledExecutorService.scheduleAtFixedRate(framerateTask, 1, 1, TimeUnit.SECONDS);
    }

    /**
     * Start high performance WiFi/MQTT pipeline, FULL firmware required
     */
    public void startWiFiMqttManagedPipeline() {
        GuiSingleton.getInstance().waitingForSatellites = false;
        scheduledExecutorService = Executors.newScheduledThreadPool(1);
        ScheduledExecutorService startupExecutor = scheduledExecutorService;
        SatelliteWaitNotice satelliteWaitNotice = new SatelliteWaitNotice();
        AtomicInteger retryNumber = new AtomicInteger();
        Runnable framerateTask = () -> {
            if (startupExecutor.isShutdown()) return;
            // Waiting Device to Use
            GlowWormDevice glowWormDeviceToUse = CommonUtility.getDeviceToUse();
            // Check if the connected device match the minimum firmware version requirements for this Firefly Luciferin version
            Boolean firmwareMatchMinRequirements = (MainSingleton.getInstance().whoAmI == 1 || !CommonUtility.isSingleDeviceMultiScreen()) ? upgradeManager.firmwareMatchMinimumRequirements() : null;
            var satellites = MainSingleton.getInstance().config.getSatellites();
            boolean satellitesReady = satellites != null && GuiSingleton.getInstance().deviceTableData != null
                    && (satellites.isEmpty() || isSatellitesEngaged());
            boolean waitingForSatellites = !MainSingleton.getInstance().RUNNING
                    && satellites != null && !satellites.isEmpty() && !satellitesReady;
            satelliteWaitNotice.update(waitingForSatellites, System.nanoTime());
            if (satellitesReady
                    && (CommonUtility.isSingleDeviceOtherInstance() || firmwareMatchMinRequirements != null)) {
                if (CommonUtility.isSingleDeviceOtherInstance() || Boolean.TRUE.equals(firmwareMatchMinRequirements)) {
                    setRunning();
                    NetworkManager.publishToTopic(NetworkManager.getTopic(Constants.TOPIC_ASPECT_RATIO), MainSingleton.getInstance().config.getDefaultLedMatrix());
                    MainSingleton.getInstance().guiManager.trayIconManager.setTrayIconImage(Enums.PlayerStatus.PLAY);
                    StateDto stateDto = new StateDto();
                    stateDto.setState(Constants.ON);
                    stateDto.setBrightness(CommonUtility.getNightBrightness());
                    stateDto.setWhitetemp(MainSingleton.getInstance().config.getWhiteTemperature());
                    stateDto.setMAC(glowWormDeviceToUse.getMac());
                    turnOnLEDs(stateDto);
                    if ((MainSingleton.getInstance().config.isFullFirmware() && MainSingleton.getInstance().config.isWirelessStream())) {
                        // If multi display change stream topic
                        if (retryNumber.getAndIncrement() < 5 && MainSingleton.getInstance().config.getMultiMonitor() > 1 && !CommonUtility.isSingleDeviceMultiScreen()) {
                            NetworkManager.publishToTopic(NetworkManager.getTopic(Constants.TOPIC_UNSUBSCRIBE_STREAM),
                                    CommonUtility.toJsonString(new UnsubscribeInstanceDto(String.valueOf(MainSingleton.getInstance().whoAmI), MainSingleton.getInstance().config.getOutputDevice())));
                            CommonUtility.sleepSeconds(1);
                        } else {
                            retryNumber.set(0);
                            stateDto.setEffect(Constants.STATE_ON_GLOWWORMWIFI);
                            stateDto.setFfeffect(LocalizedEnum.fromBaseStr(Enums.Effect.class, MainSingleton.getInstance().config.getEffect()).getBaseI18n());
                            NetworkManager.publishToTopic(NetworkManager.getTopic(Constants.TOPIC_DEFAULT_MQTT), CommonUtility.toJsonString(stateDto));
                        }
                    } else {
                        stateDto.setEffect(Constants.STATE_ON_GLOWWORM);
                        NetworkManager.publishToTopic(NetworkManager.getTopic(Constants.TOPIC_DEFAULT_MQTT), CommonUtility.toJsonString(stateDto));
                    }
                    if (MainSingleton.getInstance().FPS_GW_CONSUMER > 0 || !MainSingleton.getInstance().RUNNING) {
                        scheduledExecutorService.shutdown();
                    }
                } else {
                    stopForFirmwareUpgrade();
                }
            } else {
                log.info(waitingForSatellites ? "Waiting for the configured satellites..." : "Waiting device for my instance...");
            }
        };
        scheduledExecutorService.scheduleAtFixedRate(framerateTask, 1, 1, TimeUnit.SECONDS);
    }

    /**
     * Stop capturing pipeline, firmware on the running device is too old
     */
    private void stopForFirmwareUpgrade() {
        GuiSingleton.getInstance().waitingForSatellites = false;
        ManagerSingleton.getInstance().pipelineStarting = false;
        ManagerSingleton.getInstance().pipelineStopping = false;
        GuiSingleton.getInstance().oldFirmwareDevice = true;
        for (GlowWormDevice gwd : CommonUtility.getDeviceToUseWithSatellites()) {
            if (Boolean.FALSE.equals(UpgradeManager.checkFirmwareVersion(gwd))) {
                GuiSingleton.getInstance().registerGlowWormUpdate(gwd);
                log.warn("[{}, ver={}] {}", gwd.getDeviceName(), gwd.getDeviceVersion(), CommonUtility.getWord(LabelKey.MIN_FIRMWARE_NOT_MATCH));
                MainSingleton.getInstance().guiManager.showLocalizedNotification(LabelKey.NEW_FIRMWARE_AVAILABLE, LabelKey.MIN_FIRMWARE_NOT_MATCH, Constants.FIREFLY_LUCIFERIN, TrayIcon.MessageType.WARNING);
            }
        }
        scheduledExecutorService.shutdown();
        MainSingleton.getInstance().guiManager.trayIconManager.setTrayIconImage(Enums.PlayerStatus.GREY);
    }

    /**
     * Turn ON LEDs if LEDs has been turned off by an external sources like Home Assistant
     *
     * @param stateDto status to send to the microcontroller
     */
    private void turnOnLEDs(StateDto stateDto) {
        StorageManager sm = new StorageManager();
        // This config is not modified by external sources
        Configuration currentConfig = sm.readProfileInUseConfig();
        String[] currentColor = currentConfig.getColorChooser().split(",");
        if (Integer.parseInt(currentColor[0]) == 0 && Integer.parseInt(currentColor[1]) == 0 && Integer.parseInt(currentColor[2]) == 0) {
            stateDto.setColor(new ColorDto(255, 255, 255));
        } else {
            stateDto.setColor(new ColorDto(Integer.parseInt(currentColor[0]), Integer.parseInt(currentColor[1]), Integer.parseInt(currentColor[2])));
        }
    }

    /**
     * Set running pipeline
     */
    private void setRunning() {
        MainSingleton.getInstance().RUNNING = true;
        MainSingleton.getInstance().config.setToggleLed(true);
        Enums.Effect effect = LocalizedEnum.fromBaseStr(Enums.Effect.class, ManagerSingleton.getInstance().lastEffectInUse);
        if (Enums.Effect.MUSIC_MODE_VU_METER.equals(effect)
                || Enums.Effect.MUSIC_MODE_VU_METER_DUAL.equals(effect)
                || Enums.Effect.MUSIC_MODE_BRIGHT.equals(effect)
                || Enums.Effect.MUSIC_MODE_RAINBOW.equals(effect)) {
            MainSingleton.getInstance().config.setEffect(ManagerSingleton.getInstance().lastEffectInUse);
        } else if (!ManagerSingleton.getInstance().lastEffectInUse.isEmpty()) {
            MainSingleton.getInstance().config.setEffect(Enums.Effect.BIAS_LIGHT.getBaseI18n());
        }
    }

    /**
     * Stop high performance pipeline
     */
    public void stopCapturePipeline() {
        GuiSingleton.getInstance().waitingForSatellites = false;
        ManagerSingleton.getInstance().pipelineStarting = false;
        ManagerSingleton.getInstance().pipelineStopping = true;
        if (scheduledExecutorService != null && !scheduledExecutorService.isShutdown()) {
            scheduledExecutorService.shutdown();
        }
        AudioLoopback audioLoopback = new AudioLoopback();
        audioLoopback.stopVolumeLevelMeter();
        MainSingleton.getInstance().guiManager.trayIconManager.setTrayIconImage(Enums.PlayerStatus.STOP);
        if (GrabberSingleton.getInstance().pipe != null
                && Configuration.CaptureMethod.valueOf(MainSingleton.getInstance().config.getCaptureMethod()).isGStreamer()) {
            GrabberSingleton.getInstance().pipe.stop();
        }
        if (GuiSingleton.getInstance().getGrabberManager() != null) {
            GuiSingleton.getInstance().getGrabberManager().stopFrameGeneration();
        }
        MainSingleton.getInstance().FPS_PRODUCER_COUNTER = 0;
        MainSingleton.getInstance().FPS_CONSUMER_COUNTER = 0;
        MainSingleton.getInstance().FPS_CONSUMER = 0;
        MainSingleton.getInstance().FPS_PRODUCER = 0;
        MainSingleton.getInstance().RUNNING = false;
        AudioSingleton.getInstance().RUNNING_AUDIO = false;
        Enums.Effect effectInUse = LocalizedEnum.fromBaseStr(Enums.Effect.class, MainSingleton.getInstance().config.getEffect());
        switch (effectInUse) {
            case BIAS_LIGHT, MUSIC_MODE_VU_METER, MUSIC_MODE_VU_METER_DUAL, MUSIC_MODE_BRIGHT, MUSIC_MODE_RAINBOW ->
                    ManagerSingleton.getInstance().lastEffectInUse = MainSingleton.getInstance().config.getEffect();
        }
        AudioSingleton.getInstance().AUDIO_BRIGHTNESS = 255;
        MainSingleton.getInstance().config.setEffect(Enums.Effect.SOLID.getBaseI18n());
    }

    /**
     * Tracks a continuous satellite wait within one startup attempt.
     */
    static final class SatelliteWaitNotice {
        private Long waitingSince;
        private boolean notified;

        void update(boolean waiting, long now) {
            if (!waiting) {
                waitingSince = null;
                notified = false;
                GuiSingleton.getInstance().waitingForSatellites = false;
                return;
            }
            if (waitingSince == null) waitingSince = now;
            if (!notified && now - waitingSince >= TimeUnit.SECONDS.toNanos(15)) {
                notified = true;
                GuiSingleton.getInstance().waitingForSatellites = true;
                MainSingleton.getInstance().guiManager.showLocalizedNotification(LabelKey.SAT_WAITING_TITLE,
                        LabelKey.SAT_WAITING, Constants.FIREFLY_LUCIFERIN, TrayIcon.MessageType.WARNING);
            }
        }
    }

    // Returns GSTREAMER_CUSTOM_PIPELINE env var if set, otherwise the default.
    public static String getPipeline(final String defaultPipeline) {
        return EnvConstants.CUSTOM_GSTREAMER_PIPELINE != null ? EnvConstants.CUSTOM_GSTREAMER_PIPELINE : defaultPipeline;
    }

    // Returns CUSTOM_GSTREAMER_CAPS env var if set, otherwise the default.
    public static String getCap(final String defaultCap) {
        return EnvConstants.CUSTOM_GSTREAMER_CAPS != null ? EnvConstants.CUSTOM_GSTREAMER_CAPS : defaultCap;
    }

    // Returns CUSTOM_GSTREAMER_BO env var if set, otherwise the default.
    public static String getBo(final String defaultBo) {
        return EnvConstants.CUSTOM_GSTREAMER_BO != null ? EnvConstants.CUSTOM_GSTREAMER_BO : defaultBo;
    }

    public record XdgStreamDetails(Integer streamId, FileDescriptor fileDescriptor) {
    }

}
