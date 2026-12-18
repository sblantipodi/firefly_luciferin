/*
  FireflyLuciferin.java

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
package org.dpsoftware;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.dpsoftware.audio.AudioSingleton;
import org.dpsoftware.config.*;
import org.dpsoftware.grabber.ColorFloat;
import org.dpsoftware.grabber.GrabberManager;
import org.dpsoftware.grabber.GrabberSingleton;
import org.dpsoftware.grabber.ImageProcessor;
import org.dpsoftware.gui.GuiManager;
import org.dpsoftware.gui.GuiSingleton;
import org.dpsoftware.gui.LabelKey;
import org.dpsoftware.managers.*;
import org.dpsoftware.managers.dto.StateDto;
import org.dpsoftware.network.McpServer;
import org.dpsoftware.network.MessageClient;
import org.dpsoftware.network.MessageServer;
import org.dpsoftware.network.NetworkSingleton;
import org.dpsoftware.network.tcpUdp.UdpServer;
import org.dpsoftware.network.web.ConfigServer;
import org.dpsoftware.utilities.CommonUtility;
import org.dpsoftware.utilities.PropertiesLoader;
import org.slf4j.LoggerFactory;

import java.awt.*;
import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;


/**
 * Luciferin is a generic term for the light-emitting compound found in organisms that generate bioluminescence like Fireflies and Glow Worms.
 * Firefly Luciferin is a Java Fast Screen Capture PC software designed for the Glow Worm Luciferin firmware, the combination of this
 * software creates the perfect Bias Lighting and Ambient Light system for PC.
 * Written in Java with a native flavour for Windows and Linux.
 */
@Slf4j
@Getter
public class FireflyLuciferin {

    private final ImageProcessor imageProcessor;
    private final GrabberManager grabberManager;
    private final PowerSavingManager powerSavingManager;
    // Serial output stream
    SerialManager serialManager;
    // MQTT
    NetworkManager networkManager = null;
    private final McpServer mcpServer = new McpServer();
    private final ConfigServer configServer = new ConfigServer();
    // Number of CPU Threads to use, this app is heavy multithreaded,
    // high cpu cores equals to higher framerate but big CPU usage
    // 4 Threads are enough for 24FPS on an Intel i7 5930K@4.2GHz
    // 3 thread is enough for 30FPS with GPU Hardware Acceleration and uses nearly no CPU
    private int threadPoolNumber;
    private int executorNumber;

    /**
     * Load the active profile and prepare the capture, output and power management services.
     * Desktop callers construct the application on the JavaFX thread because the first run
     * may open the settings window.
     */
    public FireflyLuciferin() {
        PropertiesLoader propertiesLoader = new PropertiesLoader();
        MainSingleton main = MainSingleton.getInstance();
        main.formatter = new SimpleDateFormat(Constants.DATE_FORMAT);
        // Extract project version computed from Continuous Integration (GitHub Actions)
        main.version = propertiesLoader.retrieveProperties(Constants.PROP_VERSION);
        Locale currentLocale = Locale.getDefault();
        main.bundle = ResourceBundle.getBundle(Constants.MSG_BUNDLE, currentLocale);
        if (main.bundle.getLocale().toString().isEmpty()) {
            main.bundle = ResourceBundle.getBundle(Constants.MSG_BUNDLE, Locale.ENGLISH);
        }
        String ledMatrixInUse = "";
        try {
            StorageManager storageManager = new StorageManager();
            MainSingleton.getInstance().config = storageManager.loadConfigurationYaml();
            storageManager.updateConfigFile(main.getConfig());
            storageManager.resolveAutomaticCapture(main.getConfig());
            ledMatrixInUse = main.getConfig().getDefaultLedMatrix();
        } catch (NullPointerException e) {
            log.error("Please configure the app.");
            NativeExecutor.exit();
        } catch (Exception e) {
            log.error("Can't open settings dialog.", e);
            NativeExecutor.exit();
        }
        manageLocale();
        // Queue is configured to hold a single frame, don't use `put` on it, but `offer` to prevent to block the writing thread.
        main.sharedQueue = new LinkedBlockingQueue<>(1);
        imageProcessor = new ImageProcessor(true);
        serialManager = new SerialManager();
        grabberManager = new GrabberManager();
        if (CommonUtility.isSingleDeviceMainInstance() || CommonUtility.isSingleDeviceOtherInstance()) {
            NetworkSingleton.getInstance().messageServer = new MessageServer();
            NetworkSingleton.getInstance().messageServer.initNumLed();
        }
        setLedNumber(ledMatrixInUse);
        // Check if I'm the main program, if yes and multi monitor, spawn other guys
        NativeExecutor.spawnNewInstances();
        initThreadPool();
        powerSavingManager = new PowerSavingManager();
        powerSavingManager.setLastFrameTime(LocalDateTime.now());
        NativeExecutor.setHighPriorityThreads(main.getConfig().getThreadPriority());
    }

    /**
     * Sends the effective brightness to full firmware when night mode changes state.
     *
     * @param tempNightMode whether night mode was active before the check
     */
    private static void setNightBrightness(boolean tempNightMode) {
        MainSingleton main = MainSingleton.getInstance();
        if (tempNightMode != main.nightMode) {
            log.info("Night Mode: {}", main.nightMode);
            if (main.getConfig() != null && main.getConfig().isFullFirmware()) {
                StateDto stateDto = new StateDto();
                stateDto.setState(Constants.ON);
                stateDto.setBrightness(CommonUtility.getNightBrightness());
                log.info(String.valueOf(stateDto.getBrightness()));
                if (CommonUtility.getDeviceToUse() != null) {
                    stateDto.setMAC(CommonUtility.getDeviceToUse().getMac());
                }
                stateDto.setWhitetemp(main.getConfig().getWhiteTemperature());
                NetworkManager.publishToTopic(NetworkManager.getTopic(Constants.TOPIC_DEFAULT_MQTT), CommonUtility.toJsonString(stateDto));
            }
        }
    }

    /**
     * Set LED number, this can be changed on the fly.
     * We are transferring byte via Serial, the maximum decimal number that can be represented with 1 byte is 255.
     * Use a multiplier to set a much bigger number using only 2 bytes.
     *
     * @param ledMatrixInUse led matrix in use
     */
    public static void setLedNumber(String ledMatrixInUse) {
        MainSingleton main = MainSingleton.getInstance();
        main.ledNumber = CommonUtility.isSingleDeviceMultiScreen() ? NetworkSingleton.getInstance().totalLedNum : main.getConfig().getLedMatrixInUse(ledMatrixInUse).size();
    }

    /**
     * Prepare the configuration directory and start Firefly. A headless instance starts
     * the shared services directly. Only the desktop launcher initializes JavaFX.
     *
     * @param args command-line arguments accepted by {@link #manageStartupArgs(MainSingleton, String[])}
     * @throws Exception if the application cannot start
     */
    public static void main(String[] args) throws Exception {
        MainSingleton main = MainSingleton.getInstance();
        manageStartupArgs(main, args);
        moveToStandardDocsFolder();
        if (!main.isHeadlessMode()) {
            NativeExecutor.createStartWMClass();
        }
        StorageManager sm = new StorageManager();
        sm.deleteTempFiles();
        sm.createSystemdService();
        if (main.isHeadlessMode()) {
            new FireflyLuciferin().start();
        } else {
            JavaFXStarter.launchDesktop(args);
        }
    }

    /**
     * Wait for any previous instance named by a restart lock, then select the instance,
     * profile and startup mode. An explicit instance number disables instance spawning.
     * A saved startup profile takes precedence over the command-line profile.
     * <p>
     * A standalone {@code -h} selects instance 1 with the default profile. Headless mode
     * also applies when {@code -h} follows the instance and profile or AWT reports no display.
     *
     * @param main application state that receives the resolved settings
     * @param args optional restart lock followed by the startup arguments, or {@code null} for defaults
     * @throws NumberFormatException if the supplied instance number is invalid
     */
    static void manageStartupArgs(MainSingleton main, String[] args) {
        if (args != null && args.length > 0 && NativeExecutor.isRestartLockArgument(args[0])) {
            NativeExecutor.waitForRestartLock(args[0]);
            args = Arrays.copyOfRange(args, 1, args.length);
        }
        if (args != null && args.length == 1 && Constants.HEADLESS_ARG.equals(args[0])) {
            args = new String[]{"1", LabelKey.DEFAULT, Constants.HEADLESS_ARG};
        }
        JavaFXStarter.startupArgs = args;
        boolean headlessRequested = args != null && args.length > 2 && Constants.HEADLESS_ARG.equals(args[2]);
        main.setHeadlessMode(headlessRequested || GraphicsEnvironment.isHeadless());
        if (main.isHeadlessMode()) {
            log.info("Running in headless mode without the JavaFX toolkit");
        }
        if (args != null && args.length > 0) {
            main.whoAmI = Integer.parseInt(args[0]);
            main.spawnInstances = false;
            CommonUtility.sleepMilliseconds(Constants.SPAWN_INSTANCE_WAIT_START_DELAY);
        }
        main.profileArg = LabelKey.DEFAULT;
        if (args != null && args.length > 1) {
            main.profileArg = args[1];
        }
        String profileFromFile = StorageManager.readStartProfileFile();
        if (profileFromFile != null) {
            log.debug("ProfileInUse file found, activating profile: {}", profileFromFile);
            main.profileArg = profileFromFile;
        }
    }

    /**
     * Move config files to a standard docs folder
     */
    static void moveToStandardDocsFolder() {
        String path = InstanceConfigurer.getConfigPath();
        String oldDocPath = InstanceConfigurer.getOldConfigPath();
        File newDirWithConfigFile = new File(path + File.separator + Constants.CONFIG_FILENAME);
        File oldDir = new File(oldDocPath);
        if (newDirWithConfigFile.exists() && oldDir.exists() && !path.equals(oldDocPath)) {
            if (oldDir.exists()) StorageManager.deleteDirectory(oldDir);
            log.info("Deleting old config file");
        }
        if (oldDir.exists() && !newDirWithConfigFile.exists() && !path.equals(oldDocPath)) {
            StorageManager.copyDir(oldDocPath, path);
            NativeExecutor.restartNativeInstance();
        }
    }

    /**
     * Evaluates the configured night mode schedule and updates the device on a state change.
     */
    public static void checkForNightMode() {
        MainSingleton main = MainSingleton.getInstance();
        Configuration config = main.getConfig();
        if (!config.isToggleLed()) {
            main.nightMode = false;
            return;
        }
        boolean previousNightMode = main.nightMode;
        main.nightMode = !Constants.PERCENTAGE_OFF.equals(config.getNightModeBrightness())
                && isWithinNightModeSchedule(LocalTime.now(),
                LocalTime.parse(config.getNightModeFrom()), LocalTime.parse(config.getNightModeTo()));
        setNightBrightness(previousNightMode);
    }

    /**
     * Checks a daily schedule with an inclusive start and an exclusive end.
     * A start after the end wraps past midnight. Matching times cover the entire day.
     *
     * @param now  local time to check
     * @param from configured start time
     * @param to   configured end time
     * @return true when the local time falls within the schedule
     */
    static boolean isWithinNightModeSchedule(LocalTime now, LocalTime from, LocalTime to) {
        boolean atOrAfterStart = !now.isBefore(from);
        boolean beforeEnd = now.isBefore(to);
        if (from.isBefore(to)) {
            return atOrAfterStart && beforeEnd;
        }
        return atOrAfterStart || beforeEnd;
    }

    /**
     * Set the root log level from the configuration, honoring the environment override.
     *
     * @param config configuration that supplies the default log level
     */
    public static void applyRuntimeLogLevel(Configuration config) {
        LoggerContext loggerContext = (LoggerContext) LoggerFactory.getILoggerFactory();
        String logLevel = System.getenv(EnvConstants.LUCIFERIN_LOG_LEVEL);
        if (logLevel == null || logLevel.isEmpty()) {
            logLevel = config.getRuntimeLogLevel();
        }
        loggerContext.getLogger(Constants.LOG_LEVEL_ROOT).setLevel(Level.toLevel(logLevel));
        log.debug("** Log level -> {} **", logLevel);
    }

    /**
     * Apply the configured log level, record the startup context, and enable optional compression logging.
     */
    private void configureStartupLogging() {
        applyRuntimeLogLevel(MainSingleton.getInstance().config);
        if (JavaFXStarter.startupArgs != null && JavaFXStarter.startupArgs.length > 0) {
            log.info("Starting instance #: {}", JavaFXStarter.startupArgs[0]);
            if (JavaFXStarter.startupArgs.length > 1) {
                log.info("Profile to use: {}", JavaFXStarter.startupArgs[1]);
            }
        } else {
            log.info("Starting default instance");
        }
        logEnvironment();
        String losslessCompressionLog = System.getenv(EnvConstants.LUCIFERIN_LOSSLESS_COMPRESSION_LOG);
        if (Constants.TRUE.equalsIgnoreCase(losslessCompressionLog))
            GrabberSingleton.getInstance().losslessCompressionLog = true;
    }

    /**
     * Start the configured network services, device connections, capture workers and scheduled tasks.
     * The primary instance always starts the web interface in headless mode.
     *
     * @throws Exception if the user interface or capture workers cannot start
     */
    void start() throws Exception {
        MainSingleton main = MainSingleton.getInstance();
        scheduleCheckForNightMode();
        configureStartupLogging();
        if (main.whoAmI == 1) {
            if (main.getConfig().isWebMcpServerEnabled()) {
                mcpServer.start();
            }
            if (main.getConfig().isWebMcpServerEnabled() || main.isHeadlessMode()) {
                configServer.start();
            }
        }
        // Manage tray icon and framerate dialog
        main.guiManager = new GuiManager(true);
        main.guiManager.trayIconManager.initTray();
        main.guiManager.showSettingsAndCheckForUpgrade(!NativeExecutor.isSystemTraySupported());
        if (CommonUtility.isSingleDeviceMainInstance() || !CommonUtility.isSingleDeviceMultiScreen()) {
            serialManager.initSerial();
        }
        if (main.getConfig().isMqttEnable()) {
            connectToMqttServer();
        } else {
            log.info(Constants.MQTT_DISABLED);
            if (main.getConfig().isFullFirmware()) {
                UdpServer udpServer = new UdpServer();
                NetworkSingleton.getInstance().udpBroadcastReceiverRunning = true;
                udpServer.receiveBroadcastUDPPacket();
            }
        }
        grabberManager.createBackgroundTasks();
        grabberManager.pingDevice();
        imageProcessor.calculateBorders();
        // If multi monitor, first instance, single device, start message server before grabbers produce frames.
        if (CommonUtility.isSingleDeviceMainInstance()) {
            NetworkSingleton.getInstance().messageServer.startMessageServer();
        }
        // If this instance spawns new instances, don't launch grabbers here.
        if (!(main.spawnInstances && main.getConfig().getMultiMonitor() > 1)) {
            launchGrabberAndConsumers();
        }
        if (CommonUtility.isSingleDeviceOtherInstance()) {
            MessageClient.getSingleInstanceMultiScreenStatus();
        }
        Enums.Effect effectInUse = LocalizedEnum.fromBaseStr(Enums.Effect.class, main.getConfig().getEffect());
        if (main.getConfig().isToggleLed()) {
            switch (effectInUse) {
                case BIAS_LIGHT, MUSIC_MODE_VU_METER, MUSIC_MODE_VU_METER_DUAL, MUSIC_MODE_BRIGHT, MUSIC_MODE_RAINBOW ->
                        manageAutoStart();
            }
        }
        if (!main.getConfig().isMqttEnable() && !main.getConfig().isFullFirmware()) {
            serialManager.manageSolidLed();
        }
        scheduleBackgroundTasks();
        // Preload main dialog that requires 1.8s to laod the FXML (more or less on a 13900K CPU)
        if (!main.isHeadlessMode() && NativeExecutor.isSystemTraySupported()) {
            main.guiManager.showSettingsDialog(true);
        }
        NativeExecutor.setSimdAvxInstructions();
    }

    /**
     * Launch grabber and consumers
     *
     * @throws AWTException GUI exception
     */
    private void launchGrabberAndConsumers() throws AWTException {
        MainSingleton main = MainSingleton.getInstance();
        ScheduledExecutorService scheduledExecutorService = Executors.newScheduledThreadPool(threadPoolNumber);
        // Desktop Duplication API producers
        if (Configuration.CaptureMethod.valueOf(main.getConfig().getCaptureMethod()).isGStreamer()) {
            grabberManager.launchAdvancedGrabber();
            GuiSingleton.getInstance().setGrabberManager(grabberManager);
        } else { // Standard Producers
            grabberManager.launchStandardGrabber(scheduledExecutorService, executorNumber);
        }
        // Run a very fast consumer
        CompletableFuture.supplyAsync(() -> {
            try {
                consume();
            } catch (InterruptedException | IOException e) {
                throw new RuntimeException(e);
            }
            return CommonUtility.getWord(LabelKey.SOMETHING_WENT_WRONG);
        }, scheduledExecutorService).thenAcceptAsync(log::info).exceptionally(_ -> {
            clean();
            scheduledExecutorService.shutdownNow();
            Thread.currentThread().interrupt();
            return null;
        });
    }

    /**
     * During the PC startup Firefly Luciferin starts, if it starts before that the network connection is established,
     * MQTT fails to connect, retry until we get a solid connection to the MQTT server.
     */
    @SuppressWarnings("all")
    private void connectToMqttServer() {
        AtomicInteger retryCounter = new AtomicInteger();
        networkManager = new NetworkManager(false, retryCounter);
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
        // The executor is intentionally not closed here: it runs a periodic MQTT retry task that self terminates
        // via shutdown() when the connection is established. Using try with resources would close it immediately.
        executor.scheduleAtFixedRate(() -> {
            if (!networkManager.connected) {
                log.info("MQTT retry");
                retryCounter.getAndIncrement();
                networkManager = new NetworkManager(true, retryCounter);
            } else {
                retryCounter.set(0);
                executor.shutdown();
            }
        }, 5, 10, TimeUnit.SECONDS);
    }

    /**
     * Applies the same white balance and peak limit to each independently quantized strip.
     *
     * @param leds quantized colors for one output
     * @param config profile containing the output corrections
     * @param brightness brightness sent to the firmware
     * @return the corrected RGB frame, retaining the original array when possible
     */
    public static Color[] correctOutputColors(Color[] leds, Configuration config, int brightness) {
        Color[] corrected = config.getWhiteBalance().apply(leds, ImageProcessor.effectiveGamma(config));
        float peak = config.getBrightnessLimiter();
        return peak < 1.0f ? capFrameBrightness(corrected, config.isEnableLDR() ? 255 : brightness, peak) : corrected;
    }

    /**
     * Delay autostart when on multi monitor, first instance must start capturing for first.
     */
    void manageAutoStart() {
        MainSingleton main = MainSingleton.getInstance();
        int timeToWait = 0;
        if ((main.getConfig().getMultiMonitor() == 2 && main.whoAmI == 2)
                || (main.getConfig().getMultiMonitor() == 3 && main.whoAmI == 3)) {
            timeToWait = 15;
        }
        CommonUtility.delaySeconds(() -> main.guiManager.startCapturingThreads(), timeToWait);
    }

    /**
     * Manage localization
     */
    private void manageLocale() {
        MainSingleton main = MainSingleton.getInstance();
        Locale currentLocale;
        currentLocale = Locale.getDefault();
        if (main.getConfig() != null && main.getConfig().getLanguage() != null) {
            currentLocale = Locale.forLanguageTag(LocalizedEnum.fromBaseStr(Enums.Language.class, main.getConfig().getLanguage()).name().toLowerCase());
        }
        Locale.setDefault(currentLocale);
        main.bundle = ResourceBundle.getBundle(Constants.MSG_BUNDLE, currentLocale);
    }

    /**
     * Check if it's time to activate the night mode
     */
    private void scheduleCheckForNightMode() {
        ScheduledExecutorService scheduledExecutorService = Executors.newScheduledThreadPool(1);
        // Create a task that runs every 1 minutes
        Runnable nightModeTask = FireflyLuciferin::checkForNightMode;
        scheduledExecutorService.scheduleAtFixedRate(nightModeTask, 10, 60, TimeUnit.SECONDS);
    }

    /**
     * Initialize how many Threads to use in the ThreadPool and how many Executor to use
     */
    private void initThreadPool() {
        MainSingleton main = MainSingleton.getInstance();
        int numberOfCPUThreads = main.getConfig().getNumberOfCPUThreads();
        threadPoolNumber = numberOfCPUThreads * 2;
        if (numberOfCPUThreads > 1) {
            if (!(main.getConfig().getCaptureMethod().equals(Configuration.CaptureMethod.CPU.name()))) {
                executorNumber = numberOfCPUThreads;
            } else {
                executorNumber = numberOfCPUThreads * 3;
            }
        } else {
            executorNumber = numberOfCPUThreads;
        }
    }

    /**
     * Limits colors whose brightest channel would exceed the peak after device brightness is applied.
     * Each clipped color keeps its RGB proportions.
     *
     * @param leds       original frame colors
     * @param brightness brightness that the firmware applies, from 0 to 255
     * @param peak       maximum output brightness as a fraction of full brightness
     * @return frame colors with the peak limit applied where needed
     */
    static Color[] capFrameBrightness(Color[] leds, int brightness, float peak) {
        float maxOutput = peak * 255;
        if (brightness <= maxOutput) {
            return leds;
        }
        int maxChannel = (int) (maxOutput * 255 / brightness);
        Color[] capped = leds.clone();
        for (int i = 0; i < capped.length; i++) {
            Color color = leds[i];
            int brightest = Math.max(color.getRed(), Math.max(color.getGreen(), color.getBlue()));
            if (brightest > maxChannel) {
                capped[i] = new Color(color.getRed() * maxChannel / brightest,
                        color.getGreen() * maxChannel / brightest, color.getBlue() * maxChannel / brightest);
            }
        }
        return capped;
    }

    /**
     * Returns the brightness sent with a frame, including an active audio override.
     *
     * @return brightness in the firmware's 0–255 range
     */
    private static int getFrameBrightness() {
        int audioBrightness = AudioSingleton.getInstance().AUDIO_BRIGHTNESS;
        return audioBrightness == 255 ? CommonUtility.getNightBrightness() : audioBrightness;
    }

    /**
     * Register the shutdown hook and schedule power saving, night light and profile checks.
     * Only desktop sessions on Wayland need the periodic keepalive frames.
     */
    @SuppressWarnings("all")
    private void scheduleBackgroundTasks() {
        MainSingleton main = MainSingleton.getInstance();
        // Wayland can stop delivering frames when the image is still.
        if (!main.isHeadlessMode() && NativeExecutor.isWayland()) {
            ScheduledExecutorService waylandScheduledExecutorService = Executors.newScheduledThreadPool(1);
            Runnable waylandTask = () -> {
                if (main.RUNNING && main.FPS_PRODUCER == 0) {
                    main.offerKeepaliveFrame();
                }
            };
            waylandScheduledExecutorService.scheduleAtFixedRate(waylandTask, 0, 200, TimeUnit.MILLISECONDS);
        }
        NativeExecutor.addShutdownHook();
        if (!main.getConfig().isMultiScreenSingleDevice() || CommonUtility.isSingleDeviceMainInstance()) {
            powerSavingManager.addPowerSavingTask();
        }
        if (main.getConfig().getNightLight() != null && main.getConfig().getNightLight().equals(Enums.NightLight.AUTO.getBaseI18n())) {
            GrabberSingleton.getInstance().getNightLightExecutor().scheduleAtFixedRate(GrabberSingleton.getInstance().getNightLightTask(), 0, 5, TimeUnit.SECONDS);
        }
        ProfileManager.getInstance().manageExecProfiles();
    }

    /**
     * Sends a frame without changing the capture order retained for Wayland replays.
     * UDP sends the full strip directly to the binary encoder. Only MQTT builds text chunks.
     * USB and UDP frames count toward consumer FPS after a successful primary write.
     *
     * @param frame primary colors and optional satellite samples in capture order
     * @throws IOException if the serial frame cannot be written
     * @throws IllegalArgumentException if a UDP frame exceeds the GlowStream wire limits
     */
    private void sendColors(MainSingleton.LedFrame frame) throws IOException {
        MainSingleton main = MainSingleton.getInstance();
        Configuration config = main.getConfig();
        Color[] leds = frame.colors();
        ColorFloat[] satelliteSource = frame.satelliteSource();
        if (!Enums.PowerSaving.DISABLED.equals(LocalizedEnum.fromBaseStr(Enums.PowerSaving.class, config.getPowerSaving()))) {
            if (powerSavingManager.isUnlockCheckLedDuplication()) {
                powerSavingManager.setUnlockCheckLedDuplication(false);
                powerSavingManager.checkForLedDuplication(leds);
            }
            if (powerSavingManager.isShutDownLedStrip() || powerSavingManager.isScreenSaverRunning()) {
                leds = new Color[leds.length];
                Arrays.fill(leds, Color.BLACK);
                if (satelliteSource != null) {
                    satelliteSource = new ColorFloat[leds.length];
                    Arrays.fill(satelliteSource, ColorFloat.BLACK);
                }
            }
        }
        boolean clockwise = Enums.Orientation.CLOCKWISE.equals(LocalizedEnum.fromBaseStr(Enums.Orientation.class, config.getOrientation()));
        if (clockwise || config.getLedStartOffset() > 0) {
            leds = leds.clone();
            var strip = Arrays.asList(leds);
            if (clockwise) Collections.reverse(strip);
            if (config.getLedStartOffset() > 0) Collections.rotate(strip, -config.getLedStartOffset());
        }
        if (leds.length > 0 && leds[0] != null) {
            boolean wireless = config.isFullFirmware() && config.isWirelessStream();
            boolean udp = wireless && Enums.StreamType.UDP.getStreamType().equals(config.getStreamType());
            float peak = config.getBrightnessLimiter();
            int brightness = udp || (peak < 1.0f && !config.isEnableLDR()) ? getFrameBrightness() : 255;
            leds = correctOutputColors(leds, config, brightness);
            if (udp) {
                if (!NetworkManager.streamUdp(leds, brightness, satelliteSource)) return;
            } else if (wireless) {
                int i = 0;
                if (main.ledNumber < Constants.FIRST_CHUNK || !Constants.JSON_STREAM) {
                    sendChunck(i, leds, 1);
                } else {
                    // First Chunk
                    i = sendChunck(i, leds, 1);
                    // Second Chunk
                    i = sendChunck(i, leds, 2);
                    // Third Chunk
                    if (i >= Constants.SECOND_CHUNK && i < Constants.THIRD_CHUNK) {
                        i = sendChunck(i, leds, 3);
                    }
                    // Fourth Chunk
                    if (i >= Constants.THIRD_CHUNK && i < main.ledNumber) {
                        sendChunck(i, leds, 4);
                    }
                }
            } else if (!serialManager.sendColorsViaUSB(leds)) {
                return;
            }
        }
        main.FPS_CONSUMER_COUNTER++;
    }

    /**
     * Formats and publishes a single text chunk to the MQTT stream topic.
     *
     * @param i           index of the first LED to send
     * @param leds        colors in strip order
     * @param chunkNumber one-based MQTT chunk number
     * @return index of the first LED after the chunk
     */
    int sendChunck(int i, Color[] leds, int chunkNumber) {
        int firstChunk = Constants.FIRST_CHUNK;
        StringBuilder ledStr = new StringBuilder();
        int ledNum = leds.length;
        if (Constants.JSON_STREAM) {
            ledStr.append("{" + Constants.LED_NUM).append(ledNum).append(",");
            ledStr.append("\"part\":").append(chunkNumber).append(",");
            ledStr.append(Constants.STREAM);
        } else {
            ledStr.append(ledNum).append(",");
            ledStr.append(getFrameBrightness()).append(",");
            firstChunk = Constants.MAX_CHUNK;
        }
        switch (chunkNumber) {
            case 1 -> {
                // First chunk equals MAX_CHUNK when in byte array
                while (i < firstChunk && i < ledNum) {
                    ledStr.append(leds[i].getRGB());
                    ledStr.append(",");
                    i++;
                }
            }
            case 2 -> {
                while (i >= Constants.FIRST_CHUNK && i < Constants.SECOND_CHUNK && i < ledNum) {
                    ledStr.append(leds[i].getRGB());
                    ledStr.append(",");
                    i++;
                }
            }
            case 3 -> {
                while (i >= Constants.SECOND_CHUNK && i < Constants.THIRD_CHUNK && i < ledNum) {
                    ledStr.append(leds[i].getRGB());
                    ledStr.append(",");
                    i++;
                }
            }
            case 4 -> {
                while (i >= Constants.THIRD_CHUNK && i < ledNum) {
                    ledStr.append(leds[i].getRGB());
                    ledStr.append(",");
                    i++;
                }
            }
        }
        if (Constants.JSON_STREAM) {
            ledStr.append(".");
            NetworkManager.stream(ledStr.toString().replace(",.", "") + "]}");
        } else {
            NetworkManager.stream(ledStr.append("0").toString());
        }
        return i;
    }

    /**
     * Sends the newest complete frame, preserving its original order for keepalives.
     *
     * @throws InterruptedException if interrupted while waiting for the next frame
     * @throws IOException if a serial write fails
     */
    @SuppressWarnings("InfiniteLoopStatement")
    void consume() throws InterruptedException, IOException {
        boolean multiMonitorLedStripOrdering = false;
        MainSingleton main = MainSingleton.getInstance();
        while (true) {
            MainSingleton.LedFrame frame = main.sharedQueue.take();
            if (main.RUNNING) {
                if (CommonUtility.isSingleDeviceMultiScreen()) {
                    if (frame.colors().length == NetworkSingleton.getInstance().totalLedNum) {
                        if (NetworkSingleton.getInstance().isLedOrderRequired()) {
                            if (!multiMonitorLedStripOrdering) {
                                multiMonitorLedStripOrdering = true;
                                log.info("Using custom ordering");
                            }
                            frame = NetworkSingleton.getInstance().orderFrame(frame);
                        } else {
                            if (multiMonitorLedStripOrdering) {
                                multiMonitorLedStripOrdering = false;
                                log.info("Using normal ordering");
                            }
                        }
                        sendColors(frame);
                    }
                } else if (frame.colors().length == main.ledNumber) {
                    sendColors(frame);
                }
            }
        }
    }

    /**
     * Clean and Close Serial Output Stream
     */
    private void clean() {
        grabberManager.shutdownCaptureScheduler();
        MainSingleton main = MainSingleton.getInstance();
        if (main.output != null) {
            try {
                main.output.close();
            } catch (IOException e) {
                log.error(e.getMessage());
            }
        }
        if (main.serial != null) {
            SerialManager sm = new SerialManager();
            sm.closeSerial();
        }
    }

    /**
     * Log the environment in use
     */
    private void logEnvironment() {
        MainSingleton main = MainSingleton.getInstance();
        if (NativeExecutor.isLinux()) {
            if (NativeExecutor.isFlatpak()) {
                log.debug("Running on Linux using Flatpak sandbox");
            } else if (NativeExecutor.isSnap()) {
                log.debug("Running on Linux using Snap sandbox");
            } else {
                log.debug("Running on Linux");
            }
        } else if (NativeExecutor.isWindows()) {
            log.debug("Running on Windows");
        }
        log.info("Traffic Class for the UDP socket: 0x{}", Integer.toHexString(main.getConfig().getUdpTrafficClass()).toUpperCase());
    }

}
