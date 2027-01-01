/*
  StorageManager.java

  Firefly Luciferin, very fast Java Screen Capture software designed
  for Glow Worm Luciferin firmware.

  Copyright © 2020 - 2027  Davide Perini  (https://github.com/sblantipodi)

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

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import lombok.extern.slf4j.Slf4j;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.NativeExecutor;
import org.dpsoftware.config.*;
import org.dpsoftware.gui.GuiManager;
import org.dpsoftware.gui.LabelKey;
import org.dpsoftware.gui.controllers.ColorCorrectionDialogController;
import org.dpsoftware.utilities.CaptureDeviceUtilities;
import org.dpsoftware.utilities.CommonUtility;

import javax.swing.*;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;


/**
 * Write and read yaml configuration file
 */
@Slf4j
public class StorageManager {

    private static final Duration STALE_RESTART_LOCK_AGE = Duration.ofMinutes(5);
    private static final Object CONFIG_WRITE_LOCK = new Object();
    private static final String SCREEN_CAST_RESTORE_TOKEN = "screenCastRestoreToken";
    private final ObjectMapper mapper;
    private final String path;

    /**
     * Constructor
     */
    public StorageManager() {
        this(InstanceConfigurer.getConfigPath());
    }

    /**
     * Set up YAML storage for the specified configuration directory.
     *
     * @param configPath directory containing the profile files
     */
    StorageManager(String configPath) {
        // Initialize yaml file writer
        mapper = new ObjectMapper(new YAMLFactory());
        mapper.findAndRegisterModules();
        mapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        // Create FireflyLuciferin in the XDG_HOME folder
        path = configPath;
    }

    /**
     * Delete folder with all the subfolders
     *
     * @param directory to delete
     */
    public static void deleteDirectory(File directory) {
        if (directory.isDirectory()) {
            File[] files = directory.listFiles();
            if (files != null) {
                for (File file : files) {
                    deleteDirectory(file);
                }
            }
        }
        if (directory.delete()) {
            log.debug("Folder correcly deleted: {}", directory.getAbsolutePath());
        } else {
            log.debug("Can't delete folder: {}", directory.getAbsolutePath());
        }
    }

    /**
     * Utility method used to copy a folder to another folder
     *
     * @param src  folder
     * @param dest folder
     */
    public static void copyDir(String src, String dest) {
        log.info("Copy src folder={} to destination folder: {}", src, dest);
        try (Stream<Path> walk = Files.walk(Paths.get(src))) {
            walk.forEach(a -> {
                Path b = Paths.get(dest, a.toString().substring(src.length()));
                try {
                    if (!a.toString().equals(src)) Files.copy(a, b, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException e) {
                    log.error(e.getMessage());
                }
            });
        } catch (IOException e) {
            log.error(e.getMessage());
        }
    }

    /**
     * Copy file (FileInputStream) to GZIPOutputStream
     *
     * @param source file
     * @param target compressed file
     * @throws IOException something went wrong
     */
    public static void compressGzip(Path source, Path target) throws IOException {
        log.info("File before compression: {}", source.toFile().length());
        try (CustomGZIPOutputStream gos = new CustomGZIPOutputStream(new FileOutputStream(target.toFile()));
             FileInputStream fis = new FileInputStream(source.toFile())) {
            byte[] buffer = new byte[1024];
            int len;
            while ((len = fis.read(buffer)) > 0) {
                gos.write(buffer, 0, len);
            }
        }
        log.info("File after compression: {}", target.toFile().length());
    }

    /**
     * Prepare a runtime startup method while keeping automatic selection persisted until the probe completes.
     *
     * @param config file
     */
    public void resolveAutomaticCapture(Configuration config) throws IOException {
        if (config.getCaptureMethod() == null || config.getCaptureMethod().isBlank()
                || Configuration.CaptureMethod.AUTO.name().equals(config.getCaptureMethod())) {
            config.setAutomaticCapturePending(true);
            config.setCaptureMethod(Configuration.CaptureMethod.defaultForSource(config.isUsbCaptureSource()).name());
            writeConfig(config, null);
            log.info("Automatic capture: using startup method {}, keeping AUTO saved until selection completes", config.getCaptureMethod());
        }
    }

    /**
     * Write params inside the configuration file
     * @param config file
     * @param forceFilename where to write the config
     * @throws IOException can't write to file
     */
    public void writeConfig(Configuration config, String forceFilename) throws IOException {
        writeConfig(config, forceFilename, false);
    }

    /**
     * Save the configuration and keep the baud rate currently on disk when the user left that field untouched.
     *
     * @param config           configuration to save
     * @param forceFilename    target file name, or {@code null} to use the active profile
     * @param preserveBaudRate whether to reuse the baud rate already saved in the target file
     * @throws IOException if the configuration cannot be written
     */
    public void writeConfig(Configuration config, String forceFilename, boolean preserveBaudRate) throws IOException {
        synchronized (CONFIG_WRITE_LOCK) {
            String filename = configFilename(forceFilename);
            Configuration currentConfig = readConfigFile(filename);
            if (preserveBaudRate && currentConfig != null) {
                config.setBaudRate(currentConfig.getBaudRate());
            }
            if (config.isAutomaticCapturePending()) {
                try {
                    config = (Configuration) config.clone();
                    // Keep AUTO across saves and restarts while waiting for a source or probing candidates.
                    config.setCaptureMethod(Configuration.CaptureMethod.AUTO.name());
                } catch (CloneNotSupportedException e) {
                    throw new IOException("Cannot preserve automatic capture selection", e);
                }
            }
            if (currentConfig != null) {
                File file = new File(path + File.separator + filename);
                if (file.delete()) {
                    log.info(CommonUtility.getWord(LabelKey.CLEANING_OLD_CONFIG));
                } else {
                    log.info(CommonUtility.getWord(LabelKey.FAILED_TO_CLEAN_CONFIG));
                }
            }
            mapper.writeValue(new File(path + File.separator + filename), config);
        }
    }

    /**
     * Updates only the persisted LUT selection, preserving other saved values and unknown fields.
     *
     * @param cubeLut LUT filename or Disabled
     * @throws IOException when the current configuration cannot be read or updated
     */
    public void writeCubeLut(String cubeLut) throws IOException {
        synchronized (CONFIG_WRITE_LOCK) {
            updateConfigFile(configFilename(null), config -> {
                config.put("cubeLut", cubeLut);
                return true;
            });
        }
    }

    /**
     * Replace only the portal token in the profile that requested the stream.
     * Preserve pending AUTO selection and unrelated settings saved during the chooser.
     *
     * @param profile profile at the start of the portal request, or null for the instance default
     * @param token replacement restore token returned by the portal
     * @throws IOException if the profile cannot be read or replaced
     */
    public void writeScreenCastRestoreToken(String profile, String token) throws IOException {
        synchronized (CONFIG_WRITE_LOCK) {
            updateConfigFile(configFilename(null, profile), config -> {
                config.put(SCREEN_CAST_RESTORE_TOKEN, token);
                return true;
            });
        }
    }

    /**
     * Updates the capture method used when the watchdog relaunches the instance.
     *
     * @param profile profile to restart, or null for the instance default
     * @param failing method used by the failing pipeline
     * @param fallback capture method compatible with the current source
     * @return true if the failing method was replaced
     * @throws IOException if the profile cannot be read or replaced
     */
    public boolean writeCaptureFallback(String profile, Configuration.CaptureMethod failing, Configuration.CaptureMethod fallback) throws IOException {
        synchronized (CONFIG_WRITE_LOCK) {
            return updateConfigFile(configFilename(null, profile), config -> {
                if (!failing.name().equals(config.path("captureMethod").asText())) return false;
                config.put("captureMethod", fallback.name());
                return true;
            });
        }
    }

    /**
     * Reconcile the active serial configuration when its profile, port, and saved rate still match the probe.
     *
     * @param profile      active profile identifier captured at the start of the probe
     * @param serialPort   system name of the port that reported the rate
     * @param previousRate configured baud rate captured at the start of the probe
     * @param detectedRate baud rate reported by the device
     * @return whether a different baud rate was saved to the profile
     * @throws IOException if the profile cannot be read or updated
     */
    boolean writeDetectedBaudRate(String profile, String serialPort, String previousRate, String detectedRate) throws IOException {
        synchronized (CONFIG_WRITE_LOCK) {
            MainSingleton main = MainSingleton.getInstance();
            Configuration running = main.config;
            if (!Objects.equals(main.profileArg, profile) || running == null || running.isWirelessStream()
                    || !SerialManager.matchesOutputDevice(running.getOutputDevice(), serialPort)
                    || !Objects.equals(running.getBaudRate(), previousRate)
                    || Objects.equals(previousRate, detectedRate)) {
                return false;
            }
            boolean updated = updateConfigFile(configFilename(null, profile), config -> {
                String storedRate = config.has("baudRate") ? config.path("baudRate").asText(null) : Constants.DEFAULT_BAUD_RATE;
                if (config.path("wirelessStream").asBoolean() || !SerialManager.matchesOutputDevice(config.path("outputDevice").asText(null), serialPort)
                        || !Objects.equals(storedRate, previousRate)) {
                    return false;
                }
                config.put("baudRate", detectedRate);
                return true;
            });
            if (updated) {
                Configuration current = main.config;
                if (current != null && Objects.equals(main.profileArg, profile) && !current.isWirelessStream()
                        && SerialManager.matchesOutputDevice(current.getOutputDevice(), serialPort)
                        && Objects.equals(current.getBaudRate(), previousRate)) {
                    current.setBaudRate(detectedRate);
                }
            }
            return updated;
        }
    }

    /**
     * Load a YAML object and replace its file only when the update reports a change.
     *
     * @param filename profile file name inside the configuration directory
     * @param update   modifies the loaded object and returns whether to save it
     * @return whether the file was replaced
     * @throws IOException if the file cannot be read, parsed as an object, or replaced
     */
    private boolean updateConfigFile(String filename, Predicate<ObjectNode> update) throws IOException {
        Path configFile = Path.of(path, filename);
        if (!(mapper.readTree(configFile.toFile()) instanceof ObjectNode config)) {
            throw new IOException("Invalid configuration file");
        }
        if (!update.test(config)) {
            return false;
        }
        Path temporary = Files.createTempFile(configFile.getParent(), ".config-", ".tmp");
        try {
            mapper.writeValue(temporary.toFile(), config);
            try {
                Files.move(temporary, configFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, configFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
        return true;
    }

    /**
     * Resolves the active profile or instance configuration used by settings writes.
     *
     * @param forceFilename explicit file name, or {@code null} to use the active profile
     * @return configuration file name
     */
    private String configFilename(String forceFilename) {
        return configFilename(forceFilename, MainSingleton.getInstance().profileArg);
    }

    /**
     * Resolve the configuration file name for an explicit file, a named profile, or the instance default.
     *
     * @param forceFilename explicit file name, or {@code null} to use the supplied profile
     * @param profile       profile identifier, or {@code null} to use the instance default
     * @return configuration file name
     */
    private String configFilename(String forceFilename, String profile) {
        if (forceFilename != null) {
            return forceFilename;
        } else if (profile != null && !profile.isEmpty() && !LabelKey.DEFAULT.equals(profile)
                && !CommonUtility.getWord(LabelKey.DEFAULT).equals(profile)) {
            return getProfileFileName(profile);
        } else {
            return switch (MainSingleton.getInstance().whoAmI) {
                case 1 -> Constants.CONFIG_FILENAME;
                case 2 -> Constants.CONFIG_FILENAME_2;
                case 3 -> Constants.CONFIG_FILENAME_3;
                default -> "";
            };
        }
    }

    /**
     * Load configuration file
     *
     * @param filename file to read
     * @return config file
     */
    public Configuration readConfigFile(String filename) {
        Configuration config = null;
        try {
            config = mapper.readValue(new File(path + File.separator + filename), Configuration.class);
        } catch (IOException e) {
            log.error(CommonUtility.getWord(LabelKey.ERROR_READING_CONFIG));
        }
        return config;
    }

    /**
     * Read profile from a given profile name, check the difference with the current config
     *
     * @param profileName profile to load
     * @param sm          storage manager instance
     * @return configuration to use
     */
    public Configuration readProfileAndCheckDifference(String profileName, StorageManager sm) {
        Configuration config = readProfileConfig(profileName);
        sm.checkProfileDifferences(config, MainSingleton.getInstance().config);
        return config;
    }

    /**
     * Read a config from a given profile name
     *
     * @param profileName profile to use
     * @return current configuration file
     */
    public Configuration readProfileConfig(String profileName) {
        return readConfig(false, profileName);
    }

    /**
     * Read config file, if a profile is set, read the profile in use
     *
     * @return current configuration file
     */
    public Configuration readProfileInUseConfig() {
        return readConfig(false, MainSingleton.getInstance().config != null ? MainSingleton.getInstance().profileArg : LabelKey.DEFAULT);
    }

    /**
     * Read main config file
     *
     * @return current configuration file
     */
    public Configuration readMainConfig() {
        return readConfig(true, null);
    }

    /**
     * Read config file
     *
     * @param readMainConfig when true read main config, when false, read the config of the running instance
     * @return current configuration file
     */
    public Configuration readConfig(boolean readMainConfig, String profileName) {
        try {
            Configuration currentConfig;
            if (!CommonUtility.getWord(LabelKey.DEFAULT).equals(profileName) && !LabelKey.DEFAULT.equals(profileName) && !readMainConfig) {
                currentConfig = readConfigFile(getProfileFileName(profileName));
            } else {
                Configuration mainConfig = readConfigFile(Constants.CONFIG_FILENAME);
                if (readMainConfig) {
                    return mainConfig;
                }
                if (MainSingleton.getInstance().whoAmI == 2) {
                    currentConfig = readConfigFile(Constants.CONFIG_FILENAME_2);
                } else if (MainSingleton.getInstance().whoAmI == 3) {
                    currentConfig = readConfigFile(Constants.CONFIG_FILENAME_3);
                } else {
                    currentConfig = mainConfig;
                }
            }
            return currentConfig;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Compare two configurations using the restart rules shared by JavaFX and the web settings.
     *
     * @param before configuration used as the baseline
     * @param after  proposed configuration
     * @return localization keys for the changes that require a process restart
     */
    public static Set<String> restartReasons(Configuration before, Configuration after) {
        Set<String> reasons = new LinkedHashSet<>();
        if (!Objects.equals(before.getLanguage(), after.getLanguage())) reasons.add(LabelKey.TOOLTIP_LANGUAGE);
        if (!Objects.equals(before.getTheme(), after.getTheme())) reasons.add(LabelKey.TOOLTIP_THEME);
        if (!Objects.equals(before.getBaudRate(), after.getBaudRate())) reasons.add(LabelKey.TOOLTIP_BAUD_RATE);
        if (!before.getCaptureDeviceFriendlyName().equals(after.getCaptureDeviceFriendlyName()))
            reasons.add(LabelKey.TOOLTIP_MONITORNUMBER);
        if (!Objects.equals(before.getCaptureMethod(), after.getCaptureMethod()))
            reasons.add(LabelKey.TOOLTIP_CAPTUREMETHOD);
        if (after.getOutputDevice() != null && (!Objects.equals(before.getOutputDevice(), after.getOutputDevice())
                || !Objects.equals(before.getStaticGlowWormIp(), after.getStaticGlowWormIp())))
            reasons.add(LabelKey.TOOLTIP_SERIALPORT);
        if (before.getNumberOfCPUThreads() != after.getNumberOfCPUThreads())
            reasons.add(LabelKey.TOOLTIP_NUMBEROFTHREADS);
        if (before.isFullFirmware() != after.isFullFirmware()) reasons.add(LabelKey.TOOLTIP_WIFIENABLE);
        if (before.isWirelessStream() != after.isWirelessStream()) reasons.add(LabelKey.TOOLTIP_MQTTSTREAM);
        if (before.isMqttEnable() != after.isMqttEnable()) reasons.add(LabelKey.TOOLTIP_MQTTENABLE);
        if (!Objects.equals(before.getStreamType(), after.getStreamType())) reasons.add(LabelKey.TOOLTIP_STREAMTYPE);
        if (!Objects.equals(before.getMqttServer(), after.getMqttServer())) reasons.add(LabelKey.TOOLTIP_MQTTHOST);
        if (!Objects.equals(before.getMqttTopic(), after.getMqttTopic())) reasons.add(LabelKey.TOOLTIP_MQTTTOPIC);
        if (!Objects.equals(before.getMqttUsername(), after.getMqttUsername())) reasons.add(LabelKey.TOOLTIP_MQTTUSER);
        if (!Objects.equals(before.getMqttPwd(), after.getMqttPwd())) reasons.add(LabelKey.TOOLTIP_MQTTPWD);
        if (before.isMultiScreenSingleDevice() != after.isMultiScreenSingleDevice())
            reasons.add(LabelKey.TOOLTIP_MONITORNUMBER);
        if (before.isWebMcpServerEnabled() != after.isWebMcpServerEnabled())
            reasons.add(LabelKey.TOOLTIP_WEB_MCP_SERVER);
        if (before.getMultiMonitor() != after.getMultiMonitor()) reasons.add(LabelKey.TOOLTIP_MULTIMONITOR);
        if (before.getSimdAvx() != after.getSimdAvx()) reasons.add(LabelKey.TOOLTIP_SIMD);
        return reasons;
    }

    /**
     * Some params should not be updated when switching profiles.
     * Some params needs a restart to take effect. Automatic restart is triggered on profile change only.
     *
     * @param defaultConfig stored config in the main file
     * @param profileConfig stored config in the profile file
     */
    public void checkProfileDifferences(Configuration defaultConfig, Configuration profileConfig) {
        if (profileConfig != null && defaultConfig != null) {
            Set<String> restartReasons = restartReasons(defaultConfig, profileConfig);
            MainSingleton.getInstance().setRestartNeeded(!restartReasons.isEmpty());
            if (!restartReasons.isEmpty()) {
                log.info(String.join("\n", restartReasons));
            }
        }
    }

    /**
     * Check if a file exist
     *
     * @param filename filename to check
     * @return current configuration file
     */
    @SuppressWarnings("BooleanMethodIsAlwaysInverted")
    public boolean checkIfFileExist(String filename) {
        File file = new File(path + File.separator + filename);
        return file.exists();
    }

    /**
     * Load the selected YAML profile. If it is unavailable, open the desktop settings
     * or create and save the default configuration in headless mode.
     *
     * @return the loaded configuration, or {@code null} if no profile is available after setup
     * @throws RuntimeException if the settings window cannot be initialized or the defaults cannot be saved
     */
    public Configuration loadConfigurationYaml() {
        Configuration config;
        if (MainSingleton.getInstance().profileArg != null && !MainSingleton.getInstance().profileArg.isEmpty()) {
            config = readProfileConfig(MainSingleton.getInstance().profileArg);
        } else {
            config = readProfileInUseConfig();
        }
        if (config == null) {
            try {
                if (!MainSingleton.getInstance().isHeadlessMode()) {
                    MainSingleton.getInstance().guiManager = new GuiManager(false);
                    MainSingleton.getInstance().guiManager.showStage(Constants.FXML_SETTINGS, false, false);
                    config = readProfileInUseConfig();
                } else {
                    config = setDefaultsForHeadlessMode();
                }
            } catch (UnsupportedLookAndFeelException | ClassNotFoundException | InstantiationException | IllegalAccessException e) {
                throw new RuntimeException(e);
            } catch (IOException e) {
                log.error("Failed to create default configuration in headless mode", e);
                throw new RuntimeException(e);
            }
        }
        return config;
    }

    /**
     * Set defaults for headless mode
     */
    private Configuration setDefaultsForHeadlessMode() throws IOException {
        Configuration config;
        log.info("No config file found in headless mode, creating default configuration");
        Configuration defaultConfig = new Configuration();
        defaultConfig.setLedMatrix(new LinkedHashMap<>());
        defaultConfig.setDefaultLedMatrix(Enums.AspectRatio.FULLSCREEN.getBaseI18n());
        defaultConfig.setTheme(Enums.Theme.CLASSIC.getBaseI18n());
        defaultConfig.setCaptureMethod(Configuration.CaptureMethod.AUTO.name());
        defaultConfig.setFullFirmware(true);
        defaultConfig.setWirelessStream(true);
        defaultConfig.setLanguage("English");
        defaultConfig.setConfigVersion(MainSingleton.getInstance().version);
        defaultConfig.setScreenResX(Constants.DEFAULT_RES_WIDTH);
        defaultConfig.setScreenResY(Constants.DEFAULT_RES_HEIGHT);
        defaultConfig.setOsScaling(100);
        defaultConfig.setNumberOfCPUThreads(1);
        defaultConfig.setTopLed(10);
        defaultConfig.setLeftLed(10);
        defaultConfig.setRightLed(10);
        defaultConfig.setBottomLeftLed(10);
        defaultConfig.setBottomRightLed(10);
        defaultConfig.setBottomRowLed(20);
        defaultConfig.setBrightness(255);
        defaultConfig.setColorChooser("255,82,0,255");
        defaultConfig.setOrientation(Enums.Orientation.CLOCKWISE.getBaseI18n());
        defaultConfig.setOutputDevice(Constants.SERIAL_PORT_AUTO);
        defaultConfig.setStaticGlowWormIp(Constants.DASH);
        defaultConfig.setMonitorNumber(0);
        defaultConfig.setPowerSaving("30 minutes");
        defaultConfig.setMqttServer(Constants.DEFAULT_MQTT_PROTOCOL + Constants.DEFAULT_MQTT_HOST + ":" + Constants.DEFAULT_MQTT_PORT);
        defaultConfig.setMqttTopic(Constants.MQTT_BASE_TOPIC);
        if (defaultConfig.isFullFirmware()) {
            defaultConfig.setBaudRate(Enums.BaudRate.BAUD_RATE_115200.getBaudRate());
        } else {
            defaultConfig.setBaudRate(Enums.BaudRate.BAUD_RATE_500000.getBaudRate());
        }
        defaultConfig.setHueMap(ColorCorrectionDialogController.initHSLMap());
        defaultConfig.regenerateLedMatrix();
        defaultConfig.setCaptureDevice(CaptureDeviceUtilities.findPixelFormat("", defaultConfig));
        defaultConfig.setCubeLut(Constants.DEFAULT_CUBE_LUT);
        writeConfig(defaultConfig, null);
        config = readProfileInUseConfig();
        return config;
    }

    /**
     * Check if the config file updated, if not, write a new one
     *
     * @param config file
     * @throws IOException can't write to config file
     */
    public void updateConfigFile(Configuration config) throws IOException {
        boolean writeToStorage = false;
        log.debug("Firefly Luciferin version: {}, version number: {}", config.getConfigVersion(), UpgradeManager.versionNumberToNumber(config.getConfigVersion()));
        if (config.getConfigVersion() != null && !config.getConfigVersion().isEmpty()) {
            String filename;
            if (MainSingleton.getInstance().whoAmI == 3) {
                filename = Constants.CONFIG_FILENAME_3;
            } else if (MainSingleton.getInstance().whoAmI == 2) {
                filename = Constants.CONFIG_FILENAME_2;
            } else {
                filename = Constants.CONFIG_FILENAME;
            }
            writeToStorage = updateConfig(config, filename);
        }
        if (writeToStorage) {
            log.info("Config file is old, writing a new one.");
            config.setConfigVersion(MainSingleton.getInstance().version);
            // Update current instance config file
            writeConfig(config, null);
            // Update profiles linked to this instance
            for (String profileFilename : listProfilesForThisInstance()) {
                Configuration profileConfig = readProfileConfig(profileFilename);
                writeToStorage = updateConfig(profileConfig, getProfileFileName(profileFilename));
                if (writeToStorage) {
                    log.info("Profile ({}) is old, writing a new one.", profileFilename);
                    profileConfig.setConfigVersion(MainSingleton.getInstance().version);
                    writeConfig(profileConfig, MainSingleton.getInstance().whoAmI + "_" + profileFilename + Constants.YAML_EXTENSION);
                }
            }
        }
    }

    /**
     * Update config object based on new requirements from newer version
     *
     * @param config   object to update
     * @param filename this filename is used to manually load the yaml file without a direct map to a Configuration object
     *                 it is useful when you need to rename a properties in the yaml file
     * @return true if the corresponding object must be written to file
     */
    @SuppressWarnings("all")
    private boolean updateConfig(Configuration config, String filename) {
        boolean writeToStorage = false;
        ConfigFileUpgrader configFileUpgrader = new ConfigFileUpgrader(mapper, path);
        writeToStorage = configFileUpgrader.updatePrevious217(config, writeToStorage); // Version <= 2.1.7
        writeToStorage = configFileUpgrader.updatePrevious247(config, writeToStorage); // Version <= 2.4.7
        writeToStorage = configFileUpgrader.updatePrevious259(config, writeToStorage); // Version <= 2.5.9
        writeToStorage = configFileUpgrader.updatePrevious273(config, writeToStorage); // Version <= 2.7.3
        writeToStorage = configFileUpgrader.updatePrevious21010(config, writeToStorage); // Version < 2.10.10
        writeToStorage = configFileUpgrader.updatePrevious2124(config, writeToStorage); // Version < 2.12.4
        writeToStorage = configFileUpgrader.updatePrevious2187(config, writeToStorage); // Version < 2.18.7
        writeToStorage = configFileUpgrader.updatePrevious2226(config, writeToStorage, filename); // Version <= 2.22.6
        writeToStorage = configFileUpgrader.updatePrevious2237(config, writeToStorage); // Version <= 2.23.7
        writeToStorage = configFileUpgrader.updatePrevious2256(config, writeToStorage); // Version <= 2.25.6
        writeToStorage = configFileUpgrader.updatePrevious2284(config, writeToStorage); // Version <= 2.28.4
        writeToStorage = configFileUpgrader.updatePrevious3000(config, writeToStorage); // Version < 3.0.0
        // TODO enable it
//        writeToStorage = configFileUpgrader.updatePrevious315(config, writeToStorage); // Version < 3.1.5
        return writeToStorage;
    }

    /**
     * Check for all the available profiles on the file system for the current instance
     *
     * @return profiles list
     */
    public Set<String> listProfilesForThisInstance() {
        return Stream.of(Objects.requireNonNull(new File(path + File.separator).listFiles()))
                .filter(file -> !file.isDirectory())
                .filter(file -> file.getName().split("_")[0].equals(String.valueOf(MainSingleton.getInstance().whoAmI)))
                .map(file -> file.getName().replace(Constants.YAML_EXTENSION, "").replace(MainSingleton.getInstance().whoAmI + "_", ""))
                .sorted()
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * Delete profile file
     *
     * @param profileName profile to delete
     * @return true on success
     */
    public boolean deleteProfile(String profileName) {
        File profile = new File(path + File.separator + getProfileFileName(profileName));
        return profile.delete();
    }

    /**
     * Get profile file name based on profile name
     *
     * @param profileName profile name
     * @return file name
     */
    public String getProfileFileName(String profileName) {
        return MainSingleton.getInstance().whoAmI + "_" + profileName + Constants.YAML_EXTENSION;
    }

    /**
     * Read the StartProfile file if it exists and return the profile name.
     * This is used by the web interface to set the profile to start on boot.
     * It doesn't use the boot args for the profile because when running headless most users will use systemctl to start
     * and sto the process and passing args is not ideal for that use case.
     *
     * @return the profile name read from the file, or null if the file doesn't exist or is empty
     */
    public static String readStartProfileFile() {
        try {
            File profileInUseFile = new File(InstanceConfigurer.getConfigPath() + File.separator + MainSingleton.getInstance().whoAmI + "_" + Constants.START_PROFILE_FILENAME);
            if (profileInUseFile.exists()) {
                String profileName = java.nio.file.Files.readString(profileInUseFile.toPath()).trim();
                if (!profileName.isEmpty()) {
                    log.debug("Using profile from StartProfile file: {}", profileName);
                    return profileName;
                }
            }
        } catch (IOException e) {
            log.warn("Failed to read StartProfile file: {}", e.getMessage());
        }
        return null;
    }

    /**
     * Write the profile name to a plain text file inside the configuration path.
     * This is used by the web interface to set the profile to start on boot.
     * It doesn't use the boot args for the profile because when running headless most users will use systemctl to start
     * and sto the process and passing args is not ideal for that use case.
     *
     * @param profileName profile name to write
     */
    public void writeStartProfileFile(String profileName) {
        if (profileName != null && !profileName.isEmpty()) profileName = profileName.replace("\"", "");
        try {
            Path file = Paths.get(path, MainSingleton.getInstance().whoAmI + "_" +Constants.START_PROFILE_FILENAME);
            if (profileName != null && !profileName.isEmpty()) {
                Files.writeString(file, profileName, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            }
        } catch (IOException e) {
            log.error("Failed to write StartProfile in use file: {}", e.getMessage());
        }
    }

    /**
     * Delete the StartProfile in use file.
     * This is used by the web interface to set the profile to start on boot.
     * It doesn't use the boot args for the profile because when running headless most users will use systemctl to start
     * and sto the process and passing args is not ideal for that use case.
     */
    public void deleteStartProfileFile() {
        try {
            Path file = Paths.get(path, MainSingleton.getInstance().whoAmI + "_" + Constants.START_PROFILE_FILENAME);
            Files.deleteIfExists(file);
        } catch (IOException e) {
            log.error("Failed to delete StartProfile in use file: {}", e.getMessage());
        }
    }

    /**
     * In the programming realm, glob is a pattern with wildcards to match filenames.
     * Using glob patterns to filter a list of filenames for our example.
     * Using the popular wildcards “*” and “?”.
     *
     * @param rootDir path where to search (includes subfolders)
     * @param pattern to search (ex: "glob: pattern")
     *                *.java	Matches all files with extension “java”
     *                *.{java,class}	Matches all files with extensions of “java” or “class”
     *                *.*	Matches all files with a “.” somewhere in its name
     *                ????	Matches all files with four characters in its name
     *                [test].docx	Matches all files with filename ‘t', ‘e', ‘s', or ‘t' and “docx” extension
     *                [0-4].csv	Matches all files with filename ‘0', ‘1', ‘2', ‘3', or ‘4' with “csv” extension
     *                C:\\temp\\*	Matches all files in the “C:\temp” directory on Windows systems
     *                src/test/*	Matches all files in the “src/test/” directory on Unix-based systems
     * @return list of filename
     * @throws IOException io
     */
    @SuppressWarnings("all")
    List<String> searchFilesWithWc(Path rootDir, String pattern) throws IOException {
        List<String> matchesList = new ArrayList<>();
        FileVisitor<Path> matcherVisitor = new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attribs) {
                FileSystem fs = FileSystems.getDefault();
                PathMatcher matcher = fs.getPathMatcher(pattern);
                Path name = file.getFileName();
                if (matcher.matches(name)) {
                    matchesList.add(name.toString());
                }
                return FileVisitResult.CONTINUE;
            }
        };
        Files.walkFileTree(rootDir, matcherVisitor);
        return matchesList;
    }

    /**
     * Create the Linux user service if missing, without preventing startup on failure.
     */
    public void createSystemdService() {
        if (!NativeExecutor.isLinux()) {
            return;
        }
        try {
            String serviceFilename = EnvConstants.LUCIFERIN_SERVICE_FILENAME;
            String serviceContent = EnvConstants.LUCIFERIN_SERVICE;
            Path configHome = Path.of(System.getProperty(Constants.HOME_PATH), Constants.LINUX_CONFIG_PATH);
            if (NativeExecutor.isFlatpak()) {
                serviceFilename = EnvConstants.LUCIFERIN_FLATPAK_SERVICE_FILENAME;
                serviceContent = EnvConstants.LUCIFERIN_FLATPAK_SERVICE;
                String hostConfigHome = System.getenv(EnvConstants.HOST_XDG_CONFIG_HOME);
                if (hostConfigHome != null && Path.of(hostConfigHome).isAbsolute()) {
                    configHome = Path.of(hostConfigHome);
                }
            } else if (NativeExecutor.isSnap()) {
                serviceFilename = EnvConstants.LUCIFERIN_SNAP_SERVICE_FILENAME;
                serviceContent = EnvConstants.LUCIFERIN_SNAP_SERVICE;
            }
            Path serviceDirectory = configHome.resolve("systemd/user");
            Path serviceFile = serviceDirectory.resolve(serviceFilename);
            Files.createDirectories(serviceDirectory);
            Files.writeString(serviceFile, serviceContent, StandardOpenOption.CREATE_NEW);
        } catch (FileAlreadyExistsException e) {
            // Preserve existing services, including those created by another instance.
        } catch (IOException | SecurityException | InvalidPathException e) {
            log.debug("Unable to create user systemd service: {}", e.getMessage());
        }
    }

    /**
     * Remove temporary update files, screenshots and the consumed startup profile marker.
     * The primary instance also removes stale restart locks. Only desktop Snap sessions
     * clear the JavaFX cache.
     *
     * @throws RuntimeException if an I/O error prevents cleanup
     */
    @SuppressWarnings("ResultOfMethodCallIgnored")
    public void deleteTempFiles() {
        try {
            if (NativeExecutor.isWindows()) {
                File fireflyLuciferinTmpFile = new File(path + File.separator + Constants.SETUP_FILENAME_WINDOWS);
                if (fireflyLuciferinTmpFile.isFile()) fireflyLuciferinTmpFile.delete();
            } else if (NativeExecutor.isLinux()) {
                File fireflyLuciferinDebTmpFile = new File(path + File.separator + Constants.SETUP_FILENAME_LINUX_DEB);
                if (fireflyLuciferinDebTmpFile.isFile()) fireflyLuciferinDebTmpFile.delete();
                File fireflyLuciferinRpmTmpFile = new File(path + File.separator + Constants.SETUP_FILENAME_LINUX_RPM);
                if (fireflyLuciferinRpmTmpFile.isFile()) fireflyLuciferinRpmTmpFile.delete();
                if (!MainSingleton.getInstance().isHeadlessMode() && NativeExecutor.isSnap()) {
                    File openJfxPath = new File(InstanceConfigurer.getOpenJfxCachePath());
                    deleteDirectory(openJfxPath);
                }
            }
            Path rootDir = Paths.get(path);
            if (MainSingleton.getInstance().whoAmI == 1) {
                deleteStaleRestartLocks(rootDir);
            }
            List<String> tempFiles = searchFilesWithWc(rootDir, Constants.FIRMWARE_FILENAME_PATTERN);
            tempFiles.addAll(searchFilesWithWc(rootDir, Constants.FIRMWARE_COMPRESSED_FILENAME_PATTERN));
            tempFiles.addAll(searchFilesWithWc(rootDir, Constants.SCREENSHOT_IMAGE_FILENAME_PATTERN));
            for (String tempFilename : tempFiles) {
                File fileToDelete = new File(path + File.separator + tempFilename);
                if (fileToDelete.isFile()) fileToDelete.delete();
            }
            deleteStartProfileFile();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Remove abandoned restart locks without touching an active restart.
     *
     * @param rootDir configuration directory containing the restart lock files
     */
    private void deleteStaleRestartLocks(Path rootDir) {
        if (!Files.isDirectory(rootDir)) {
            return;
        }
        Instant cutoff = Instant.now().minus(STALE_RESTART_LOCK_AGE);
        try (DirectoryStream<Path> locks = Files.newDirectoryStream(rootDir, ".restart-*.lock")) {
            for (Path lockPath : locks) {
                String name = lockPath.getFileName().toString();
                if (!name.matches("\\.restart-[0-9a-fA-F-]{36}\\.lock")) {
                    continue;
                }
                try {
                    if (Files.getLastModifiedTime(lockPath).toInstant().isAfter(cutoff)) {
                        continue;
                    }
                    boolean unlocked;
                    try (FileChannel channel = FileChannel.open(lockPath, StandardOpenOption.WRITE);
                         FileLock lock = channel.tryLock()) {
                        unlocked = lock != null;
                    }
                    if (unlocked) {
                        Files.deleteIfExists(lockPath);
                    }
                } catch (IOException | OverlappingFileLockException e) {
                    log.debug("Restart lock is still in use or cannot be removed: {}", lockPath, e);
                }
            }
        } catch (IOException e) {
            log.debug("Could not inspect restart locks", e);
        }
    }

}
