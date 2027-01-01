/*
  UpgradeManager.java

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

import com.fasterxml.jackson.databind.JsonNode;
import javafx.concurrent.Task;
import javafx.geometry.Pos;
import javafx.scene.Group;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.HBox;
import javafx.stage.Stage;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.NativeExecutor;
import org.dpsoftware.config.Constants;
import org.dpsoftware.config.Enums;
import org.dpsoftware.config.InstanceConfigurer;
import org.dpsoftware.gui.GuiManager;
import org.dpsoftware.gui.GuiSingleton;
import org.dpsoftware.gui.LabelKey;
import org.dpsoftware.gui.elements.GlowWormDevice;
import org.dpsoftware.managers.dto.WebServerStarterDto;
import org.dpsoftware.network.tcpUdp.TcpClient;
import org.dpsoftware.utilities.CommonUtility;
import org.dpsoftware.utilities.PropertiesLoader;

import java.awt.*;
import java.io.*;
import java.net.*;
import java.nio.channels.Channels;
import java.nio.channels.ReadableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.List;
import java.util.stream.Collectors;

/**
 * An utility class for Firefly Luciferin PC software upgrade
 * and for its companion Glow Worm Luciferin firmware upgrade
 */
@Slf4j
@Getter
@NoArgsConstructor
public class UpgradeManager {

    private static final String GZIP_EXTENSION = ".gz";
    private static final String OTA_SIGNATURE_HEADER = "X-Luciferin-OTA-Signed";

    String latestReleaseStr = "";
    private Runnable onCheckComplete = () -> {
    };
    private boolean downloadStarted;

    /**
     * Transform release version to a comparable number with other releases
     * it handle up to 1000 Major, minor, hotfix numbers
     *
     * @param latestReleaseStr Release version
     * @return comparable number with other releases
     */
    public static long versionNumberToNumber(String latestReleaseStr) {
        String[] majorMinorHotfix = latestReleaseStr.split("\\.");
        return Long.parseLong((majorMinorHotfix[0]) + 1_000_000)
                + Long.parseLong((majorMinorHotfix[1] + 1_000))
                + Long.parseLong((majorMinorHotfix[2]));
    }

    /**
     * Get buffered reader for the url connection
     *
     * @param useAlphaFirmware params that specify if we must use an alpha firm
     * @return buffered reader
     * @throws URISyntaxException invalid url
     * @throws IOException        can't open connecton
     */
    private static BufferedReader getBufferedReader(boolean useAlphaFirmware) throws URISyntaxException, IOException {
        URL url;
        if (useAlphaFirmware) {
            if (MainSingleton.getInstance().config != null && MainSingleton.getInstance().config.isFullFirmware()) {
                url = new URI(Constants.GITHUB_GLOW_WORM_URL_FULL_BETA).toURL();
            } else {
                url = new URI(Constants.GITHUB_GLOW_WORM_URL_LIGHT_BETA).toURL();
            }
        } else {
            if (MainSingleton.getInstance().config != null && MainSingleton.getInstance().config.isFullFirmware()) {
                url = new URI(Constants.GITHUB_GLOW_WORM_URL_FULL).toURL();
            } else {
                url = new URI(Constants.GITHUB_GLOW_WORM_URL_LIGHT).toURL();
            }
        }
        URLConnection urlConnection = url.openConnection();
        return new BufferedReader(new InputStreamReader(urlConnection.getInputStream()));
    }

    /**
     * Check if the device passed as input matches the minimum firmware version
     *
     * @param glowWormDeviceInUse device to check
     * @return true or false if it matches, null if there is no device connected with that IP
     */
    public static Boolean checkFirmwareVersion(GlowWormDevice glowWormDeviceInUse) {
        PropertiesLoader propertiesLoader = new PropertiesLoader();
        if (glowWormDeviceInUse != null && glowWormDeviceInUse.getMac() != null && !Constants.DASH.equals(glowWormDeviceInUse.getDeviceVersion())
                && !glowWormDeviceInUse.getDeviceVersion().isEmpty() && !Constants.LIGHT_FIRMWARE_DUMMY_VERSION.equals(glowWormDeviceInUse.getDeviceVersion())) {
            String minimumFirmwareVersionProp = propertiesLoader.retrieveProperties(Constants.PROP_MINIMUM_FIRMWARE_VERSION);
            long minimumFirmwareVersion = versionNumberToNumber(minimumFirmwareVersionProp);
            long deviceVersion = versionNumberToNumber(glowWormDeviceInUse.getDeviceVersion());
            return (deviceVersion >= minimumFirmwareVersion);
        } else {
            return null;
        }
    }

    /**
     * Show upgrade alert/notification result
     *
     * @param glowWormDevice device that has been programmed
     * @param responseCode   from the device
     */
    private static void showUpgradeResult(GlowWormDevice glowWormDevice, int responseCode) {
        String notificationContext = glowWormDevice.getDeviceName() + " ";
        if (HttpURLConnection.HTTP_OK == responseCode) {
            log.info(CommonUtility.getWord(LabelKey.FIRMWARE_UPGRADE_RES), glowWormDevice.getDeviceName(), Constants.OK);
            GuiSingleton.getInstance().completeGlowWormUpdate(glowWormDevice);
            if (Enums.SupportedDevice.ESP32_S3_CDC.name().equals(glowWormDevice.getDeviceBoard()) && !MainSingleton.getInstance().config.isWirelessStream()) {
                notificationContext += CommonUtility.getWord(LabelKey.DEVICEUPGRADE_SUCCESS_CDC);
            } else {
                notificationContext += CommonUtility.getWord(LabelKey.DEVICEUPGRADE_SUCCESS);
            }
            if (!MainSingleton.getInstance().isHeadlessMode()) {
                MainSingleton.getInstance().guiManager.showNotification(CommonUtility.getWord(LabelKey.UPGRADE_SUCCESS), notificationContext, Constants.FIREFLY_LUCIFERIN, TrayIcon.MessageType.INFO);
            }
        } else {
            log.error(CommonUtility.getWord(LabelKey.FIRMWARE_UPGRADE_RES), glowWormDevice.getDeviceName(), Constants.KO);
            notificationContext += CommonUtility.getWord(LabelKey.DEVICEUPGRADE_ERROR);
            if (!MainSingleton.getInstance().isHeadlessMode()) {
                MainSingleton.getInstance().guiManager.showLocalizedNotification(CommonUtility.getWord(LabelKey.UPGRADE_ERROR), notificationContext, Constants.FIREFLY_LUCIFERIN, TrayIcon.MessageType.ERROR);
            }
        }
    }

    /**
     * Check for Firefly Luciferin update on GitHub
     *
     * @param currentVersion current version
     * @return true if there is a new release
     */
    public boolean checkRemoteUpdateFF(String currentVersion) {
        try {
            if (currentVersion != null && !currentVersion.equals(Constants.LIGHT_FIRMWARE_DUMMY_VERSION) && !currentVersion.equals(Constants.DASH)) {
                long numericVerion = versionNumberToNumber(currentVersion);
                URL url = new URI(Constants.GITHUB_POM_URL).toURL();
                URLConnection urlConnection = url.openConnection();
                try (BufferedReader in = new BufferedReader(new InputStreamReader(urlConnection.getInputStream()))) {
                    String inputLine;
                    while ((inputLine = in.readLine()) != null) {
                        if (inputLine.contains(Constants.POM_PRJ_VERSION)) {
                            latestReleaseStr = inputLine.replace(Constants.POM_PRJ_VERSION, "")
                                    .replace(Constants.POM_PRJ_VERSION_CLOSE, "").trim();
                            long latestRelease = versionNumberToNumber(latestReleaseStr);
                            if (numericVerion < latestRelease) {
                                return true;
                            }
                        }
                    }
                }
            } else {
                return false;
            }
        } catch (IOException | URISyntaxException e) {
            log.error(e.getMessage());
            return false;
        }
        return false;
    }

    /**
     * Check for Glow Worm Luciferin update on GitHub
     *
     * @param useAlphaFirmware use alpha or beta firmware
     * @param currentVersion   current version
     * @return true if there is a new release
     */
    public boolean checkRemoteUpdateGW(boolean useAlphaFirmware, String currentVersion) {
        try {
            if (currentVersion != null && !currentVersion.equals(Constants.LIGHT_FIRMWARE_DUMMY_VERSION) && !currentVersion.equals(Constants.DASH)) {
                long numericVerion = versionNumberToNumber(currentVersion);
                StringBuilder jsonStr = new StringBuilder();
                try (BufferedReader in = getBufferedReader(useAlphaFirmware)) {
                    String inputLine;
                    while ((inputLine = in.readLine()) != null) {
                        jsonStr.append(inputLine);
                    }
                }
                JsonNode jsonObj = CommonUtility.JSON_MAPPER.readTree(jsonStr.toString());
                if (jsonObj.get(Constants.PROP_VERSION) != null) {
                    long latestRelease = versionNumberToNumber(jsonObj.get(Constants.PROP_VERSION).asText());
                    if (numericVerion < latestRelease) {
                        return true;
                    }
                }
            } else {
                return false;
            }
        } catch (IOException | URISyntaxException e) {
            log.error(e.getMessage());
            return false;
        }
        return false;
    }

    /**
     * Surf to the GitHub release page of the project
     */
    public void downloadNewVersion() {
        Stage stage = new Stage();
        stage.setAlwaysOnTop(true);
        stage.setWidth(450);
        stage.setHeight(100);
        Group root = new Group();
        Scene scene = new Scene(root);
        stage.setScene(scene);
        stage.setTitle(CommonUtility.getWord(LabelKey.DOWNLOADING) + " " + Constants.FIREFLY_LUCIFERIN + " v" + latestReleaseStr);
        GuiManager.setStageIcon(stage);

        Label label = new Label("");
        final ProgressBar progressBar = new ProgressBar(0);
        progressBar.setPrefWidth(280);

        Task<Boolean> copyWorker = createWorker();
        copyWorker.setOnSucceeded(_ -> onCheckComplete.run());
        copyWorker.setOnFailed(_ -> onCheckComplete.run());
        copyWorker.setOnCancelled(_ -> onCheckComplete.run());
        progressBar.progressProperty().unbind();
        progressBar.progressProperty().bind(copyWorker.progressProperty());
        copyWorker.messageProperty().addListener((_, _, newValue) -> label.setText(newValue));

        final HBox hb = new HBox();
        hb.setSpacing(5);
        hb.setAlignment(Pos.CENTER);
        hb.getChildren().addAll(label, progressBar);
        scene.setRoot(hb);
        stage.show();

        downloadStarted = true;
        new Thread(copyWorker).start();
    }

    /**
     * Download worker
     *
     * @return downloader task
     */
    private Task<Boolean> createWorker() {
        return new Task<>() {
            @Override
            protected Boolean call() throws Exception {
                try {
                    String filename;
                    if (NativeExecutor.isWindows()) {
                        filename = Constants.SETUP_FILENAME_WINDOWS;
                    } else if (NativeExecutor.isMac()) {
                        filename = Constants.SETUP_FILENAME_MAC;
                    } else {
                        List<String> commandOutput = NativeExecutor.runNative(Constants.DPKG_CHECK_CMD.split(" "), Constants.CMD_WAIT_DELAY);
                        if (!commandOutput.isEmpty()) {
                            filename = Constants.SETUP_FILENAME_LINUX_DEB;
                        } else {
                            filename = Constants.SETUP_FILENAME_LINUX_RPM;
                        }
                    }
                    URL website = new URI(Constants.GITHUB_RELEASES + latestReleaseStr + "/" + filename).toURL();
                    URLConnection connection = website.openConnection();
                    long expectedSize = connection.getContentLength();
                    log.info("{}{}", CommonUtility.getWord(LabelKey.EXPECTED_SIZE), expectedSize);
                    String downloadPath = InstanceConfigurer.getConfigPath() + File.separator + filename;
                    try (InputStream is = connection.getInputStream();
                         FileOutputStream fos = new FileOutputStream(downloadPath)) {
                        ReadableByteChannel rbc = Channels.newChannel(is);
                        long transferedSize = 0L;
                        long percentage;
                        while (transferedSize < expectedSize) {
                            transferedSize += fos.getChannel().transferFrom(rbc, transferedSize, 1 << 8);
                            percentage = ((transferedSize * 100) / expectedSize);
                            updateMessage(CommonUtility.getWord(LabelKey.DOWNLOAD_PROGRESS_BAR) + percentage + Constants.PERCENT);
                            updateProgress(percentage, 100);
                        }
                        log.info("{}{}", transferedSize, CommonUtility.getWord(LabelKey.DOWNLOAD_COMPLETE));
                    }
                    Thread.sleep(1000);
                    if (NativeExecutor.isWindows()) {
                        List<String> execCommand = new ArrayList<>();
                        execCommand.add(Constants.POWERSHELL);
                        execCommand.add(Constants.POWERSHELL_COMMAND);
                        execCommand.add(Constants.POWERSHELL_START_PROCESS);
                        execCommand.add(Constants.POWERSHELL_FILE_PATH);
                        execCommand.add("\"" + downloadPath + "\"");
                        execCommand.add(Constants.POWERSHELL_ARGUMENT_LIST);
                        execCommand.add("'" + Constants.INSTALL_PASSIVE + "'");
                        execCommand.add(Constants.POWERSHELL_VERB);
                        execCommand.add(Constants.POWERSHELL_RUN_AS);
                        execCommand.add(Constants.POWERSHELL_WAIT);
                        NativeExecutor.runNative(execCommand.toArray(String[]::new), 0);
                    }
                    NativeExecutor.exit();
                } catch (IOException e) {
                    log.error(e.getMessage());
                }
                return true;
            }
        };
    }

    /**
     * Check Firefly Luciferin updates
     *
     * @param showChangelog show changelog
     * @return GlowWorm Luciferin check is done if Firefly Luciferin is up to date
     */
    public boolean checkFireflyUpdates(boolean showChangelog) {
        boolean fireflyUpdate = false;
        if (MainSingleton.getInstance().config.isCheckForUpdates()) {
            log.info("Checking for Firefly Luciferin Update");
            fireflyUpdate = checkRemoteUpdateFF(MainSingleton.getInstance().version);
            if (fireflyUpdate) {
                GuiSingleton.getInstance().setUpgrade(true);
                MainSingleton.getInstance().guiManager.trayIconManager.updateTray();
                if (showChangelog) {
                    String updateCommand = null;
                    if (NativeExecutor.isFlatpak()) {
                        updateCommand = "flatpak update org.dpsoftware.FireflyLuciferin";
                    } else if (NativeExecutor.isSnap()) {
                        updateCommand = "sudo snap refresh fireflyluciferin";
                    }
                    boolean packageManaged = updateCommand != null;
                    String upgradeContext;
                    if (packageManaged) {
                        upgradeContext = CommonUtility.getWord(LabelKey.UPGRADE_AVAILABLE_SANDBOX).replace("{0}", updateCommand);
                    } else if (NativeExecutor.isWindows()) {
                        upgradeContext = CommonUtility.getWord(LabelKey.CLICK_OK_DOWNLOAD);
                    } else {
                        upgradeContext = CommonUtility.getWord(LabelKey.CLICK_OK_DOWNLOAD_LINUX) + CommonUtility.getWord(LabelKey.ONCE_DOWNLOAD_FINISHED);
                    }
                    Optional<ButtonType> result = MainSingleton.getInstance().guiManager.showWebAlert(Constants.FIREFLY_LUCIFERIN,
                            CommonUtility.getWord(LabelKey.NEW_VERSION_AVAILABLE) + " " + upgradeContext,
                            Constants.GITHUB_CHANGELOG, packageManaged ? Alert.AlertType.INFORMATION : Alert.AlertType.CONFIRMATION);
                    if (!packageManaged && result.orElse(ButtonType.OK) == ButtonType.OK) {
                        downloadNewVersion();
                    }
                } else {
                    MainSingleton.getInstance().guiManager.showNotification(CommonUtility.getWord(LabelKey.NEW_VERSION_AVAILABLE), CommonUtility.getWord(LabelKey.INSTALL_UPDATES), Constants.FIREFLY_LUCIFERIN, TrayIcon.MessageType.INFO);
                }
            }
        }
        return fireflyUpdate;
    }

    /**
     * Sends {@code GET /update} to detect whether the firmware currently running
     * on the device verifies OTA signatures. It must reply with HTTP 200 and
     * the header {@code X-Luciferin-OTA-Signed: 1} to advertise this capability.
     * Other HTTP responses select the legacy upload format. A connection error
     * stops the update.
     *
     * @param deviceIp address of the device whose OTA capability is being checked
     * @return {@code true} if HTTP 200 includes the expected header and value
     * @throws IOException        if the device request fails
     * @throws URISyntaxException if the device address does not form a valid URL
     */
    private static boolean requiresSignedOta(String deviceIp) throws IOException, URISyntaxException {
        String url = Constants.UPGRADE_URL.replace("{0}", deviceIp);
        HttpURLConnection connection = (HttpURLConnection) new URI(url).toURL().openConnection();
        connection.setConnectTimeout(Constants.HTTP_UPGRADE_TIMEOUT);
        connection.setReadTimeout(Constants.HTTP_UPGRADE_READ_TIMEOUT);
        try {
            return connection.getResponseCode() == HttpURLConnection.HTTP_OK
                    && "1".equals(connection.getHeaderField(OTA_SIGNATURE_HEADER));
        } finally {
            connection.disconnect();
        }
    }

    /**
     * Execute the firmware upgrade on the microcontroller
     *
     * @param glowWormDevice       device info
     * @param downloadFirmwareOnly if true download the firmware but does not execeute the update (LIGHT firmware)
     */
    void executeUpdate(GlowWormDevice glowWormDevice, boolean downloadFirmwareOnly) {
        try {
            // Firmware previous than v4.0.3 does not support auto update
            if (versionNumberToNumber(glowWormDevice.getDeviceVersion()) > versionNumberToNumber(Constants.MINIMUM_FIRM_FOR_AUTO_UPGRADE)) {
                CommonUtility.sleepSeconds(4);
                String filename;
                if (MainSingleton.getInstance().config.isFullFirmware()) {
                    filename = glowWormDevice.isMatterSupported() ? Constants.UPDATE_FILENAME_MATTER : Constants.UPDATE_FILENAME;
                } else {
                    filename = Constants.UPDATE_FILENAME_LIGHT;
                }
                Enums.SupportedDevice deviceName = Enums.SupportedDevice.valueOf(glowWormDevice.getDeviceBoard());
                filename = filename.replace(Constants.DEVICE_BOARD, deviceName.name());
                if (Enums.SupportedDevice.ESP32_S3_CDC.name().equals(glowWormDevice.getDeviceBoard())) {
                    filename = filename.replace(Constants.CDC_DEVICE, "");
                }
                boolean esp8266Ota = !downloadFirmwareOnly && deviceName == Enums.SupportedDevice.ESP8266;
                Path target = downloadFirmwareImage(filename, esp8266Ota, glowWormDevice.getDeviceIP());
                if (!downloadFirmwareOnly) {
                    postDataToMicrocontroller(glowWormDevice, target);
                }
            } else {
                if (MainSingleton.getInstance().isHeadlessMode()) {
                    log.warn("Firmware on {} is too old for automatic update", glowWormDevice.getDeviceName());
                } else {
                    MainSingleton.getInstance().guiManager.showLocalizedNotification(LabelKey.CANT_UPGRADE_TOO_OLD, LabelKey.MANUAL_UPGRADE, Constants.FIREFLY_LUCIFERIN, TrayIcon.MessageType.INFO);
                }
            }
        } catch (IOException | URISyntaxException e) {
            log.error(e.getMessage());
        }
    }

    /**
     * Downloads the firmware image for the selected device and update method.
     * For ESP8266 OTA, {@link #requiresSignedOta(String)} checks the firmware
     * currently running on the device. If it advertises signature verification,
     * download the published {@code .bin.gz} and keep it byte for byte because
     * the signature covers the compressed payload. For a legacy receiver,
     * download the {@code .bin} and compress it locally so its bootloader
     * receives the standard gzip footer.
     *
     * @param filename   name of the published firmware asset before adding {@code .gz}
     * @param esp8266Ota whether the firmware will be installed via ESP8266 OTA
     * @param deviceIp   address of the device receiving the update
     * @return local path of the downloaded or locally compressed firmware image
     * @throws IOException        if querying the device or downloading the firmware fails
     * @throws URISyntaxException if the device or firmware download URL is invalid
     */
    private Path downloadFirmwareImage(String filename, boolean esp8266Ota, String deviceIp) throws IOException, URISyntaxException {
        Path configDirectory = Paths.get(InstanceConfigurer.getConfigPath());
        Path raw = configDirectory.resolve(filename);
        if (!esp8266Ota) {
            downloadFile(filename);
            return raw;
        }

        String compressedFilename = filename + GZIP_EXTENSION;
        Path compressed = configDirectory.resolve(compressedFilename);
        if (requiresSignedOta(deviceIp)) {
            downloadFile(compressedFilename);
            return compressed;
        }

        downloadFile(filename);
        try {
            StorageManager.compressGzip(raw, compressed);
            return compressed;
        } catch (IOException compressionError) {
            log.error(compressionError.getMessage());
            return raw;
        }
    }

    /**
     * Opens an HTTP connection and sends a multipart POST request containing the firmware binary.
     *
     * @param output   the multipart body to send, including boundary delimiters and firmware bytes
     * @param url      the target URL of the ESP32 OTA update endpoint
     * @param boundary the multipart boundary string used to delimit the body parts
     * @return the opened {@link HttpURLConnection} after writing the request body
     * @throws IOException        if an I/O error occurs while opening the connection or writing the body
     * @throws URISyntaxException if the provided URL string is not a valid URI
     */
    private static HttpURLConnection getHttpURLConnection(ByteArrayOutputStream output, String url, String boundary) throws IOException, URISyntaxException {
        byte[] body = output.toByteArray();
        // Open connection to the device OTA endpoint
        HttpURLConnection http = (HttpURLConnection) new URI(url).toURL().openConnection();
        http.setDoOutput(true);
        http.setRequestMethod(Constants.POST);
        http.setRequestProperty(Constants.UPGRADE_CONTENT_TYPE, Constants.UPGRADE_MULTIPART + boundary);
        // Set Content-Length upfront to avoid buffering and ensure that the device knows how many bytes to expect
        http.setFixedLengthStreamingMode(body.length);
        http.setConnectTimeout(Constants.HTTP_UPGRADE_TIMEOUT);
        http.setReadTimeout(Constants.HTTP_UPGRADE_READ_TIMEOUT);
        // Write the multipart body containing the firmware binary
        try (OutputStream os = http.getOutputStream()) {
            os.write(body);
            os.flush();
        }
        log.trace("Body as string:\n{}", output.toString(StandardCharsets.UTF_8));
        return http;
    }

    /**
     * MimeMultipartData for ESP microcontrollers, standard POST with Java 11 does not work as expected
     * Java 16 broke it again
     *
     * @param glowWormDevice deviceToUpgrade
     * @param path           firmware path to file
     * @throws IOException something bad happened in the connection
     */
    private void postDataToMicrocontroller(GlowWormDevice glowWormDevice, Path path) throws IOException, URISyntaxException {
        String boundary = Long.toHexString(new Random().nextLong()) + Long.toHexString(new Random().nextLong());
        String url = Constants.UPGRADE_URL.replace("{0}", glowWormDevice.getDeviceIP());
        // Multipart
        byte[] input1 = Constants.MULTIPART_1.replace("{0}", boundary).getBytes(StandardCharsets.UTF_8);
        byte[] input2 = Constants.MULTIPART_2.replace("{0}", path.getFileName().toString()).getBytes(StandardCharsets.UTF_8);
        byte[] input3 = Files.readAllBytes(path);
        byte[] input4 = Constants.MULTIPART_4.getBytes(StandardCharsets.UTF_8);
        byte[] input5 = Constants.MULTIPART_5.replace("{0}", boundary).getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.write(input1);
        output.write(input2);
        output.write(input3);
        output.write(input4);
        output.write(input5);
        HttpURLConnection http = getHttpURLConnection(output, url, boundary);
        int responseCode;
        String responseBody = "";
        try {
            responseCode = http.getResponseCode();
            try (InputStream is = http.getInputStream()) {
                responseBody = new String(is.readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            responseCode = http.getResponseCode();
            try (InputStream errorStream = http.getErrorStream()) {
                if (errorStream != null) {
                    responseBody = new String(errorStream.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
            log.warn("HTTP error during OTA upload: code={}, body={}", responseCode, responseBody, e);
        }
        log.info("HTTP response code={}, body={}", responseCode, responseBody);
        showUpgradeResult(glowWormDevice, responseCode);
    }

    /**
     * Download Glow Worm Luciferin firmware
     *
     * @param filename file to download
     * @throws IOException error during download
     */
    void downloadFile(String filename) throws IOException, URISyntaxException {
        PropertiesLoader propertiesLoader = new PropertiesLoader();
        boolean useAlphaFirmware = Boolean.parseBoolean(propertiesLoader.retrieveProperties(Constants.GW_ALPHA_DOWNLOAD));
        String downloadUrl = useAlphaFirmware ? Constants.GITHUB_RELEASES_FIRMWARE_BETA : Constants.GITHUB_RELEASES_FIRMWARE;
        downloadUrl += ("/" + filename);
        URL website = new URI(downloadUrl).toURL();
        URLConnection connection = website.openConnection();
        long expectedSize = connection.getContentLength();
        log.info("{}{}", CommonUtility.getWord(LabelKey.EXPECTED_SIZE), expectedSize);
        String downloadPath = InstanceConfigurer.getConfigPath() + File.separator + filename;
        try (InputStream is = connection.getInputStream();
             FileOutputStream fos = new FileOutputStream(downloadPath)) {
            ReadableByteChannel rbc = Channels.newChannel(is);
            long transferedSize = 0L;
            while (transferedSize < expectedSize) {
                transferedSize += fos.getChannel().transferFrom(rbc, transferedSize, 1 << 8);
            }
            log.info("{} {}", transferedSize, CommonUtility.getWord(LabelKey.DOWNLOAD_COMPLETE));
        }
    }

    /**
     * Check for Firefly and Glow Worm updates and report when the check or update finishes.
     *
     * @param showChangelog whether to show update details and confirmation dialogs
     * @param onCheckComplete action to run after the check or update finishes
     */
    public void checkForUpdates(boolean showChangelog, Runnable onCheckComplete) {
        this.onCheckComplete = onCheckComplete;
        try {
            // Check Firefly updates
            boolean fireflyUpdate = false;
            if (MainSingleton.getInstance().whoAmI == 1) {
                if (MainSingleton.getInstance().isHeadlessMode()) {
                    fireflyUpdate = MainSingleton.getInstance().config.isCheckForUpdates()
                            && checkRemoteUpdateFF(MainSingleton.getInstance().version);
                    if (fireflyUpdate) {
                        GuiSingleton.getInstance().setUpgrade(true);
                        log.info("Firefly Luciferin update available");
                    }
                } else {
                    fireflyUpdate = checkFireflyUpdates(showChangelog);
                }
            }
            // If Firefly Luciferin is up to date, check for the Glow Worm Luciferin firmware
            if (fireflyUpdate) {
                if (!downloadStarted) {
                    onCheckComplete.run();
                }
            } else {
                checkGlowWormUpdates(false, showChangelog);
            }
        } catch (RuntimeException | Error e) {
            onCheckComplete.run();
            throw e;
        }
    }

    /**
     * Check for Glow Worm Luciferin updates
     *
     * @param fireflyUpdate check is done if Firefly Luciferin is up to date
     * @param showChangelog is false when the check is triggered on startup, true otherwise
     */
    public void checkGlowWormUpdates(boolean fireflyUpdate, boolean showChangelog) {
        if (MainSingleton.getInstance().config.isCheckForUpdates() && !MainSingleton.getInstance().communicationError && !fireflyUpdate) {
            if (showChangelog) {
                checkAndExecuteGwUpdate(true);
            } else {
                if (CommonUtility.delaySeconds(() -> checkAndExecuteGwUpdate(false), 20) == null) {
                    onCheckComplete.run();
                }
            }
        } else {
            onCheckComplete.run();
        }
    }

    /**
     * Check and execute Glow Worm Update
     *
     * @param showChangelog is false when the check is triggered on startup, true otherwise
     */
    private void checkAndExecuteGwUpdate(boolean showChangelog) {
        boolean handedOffToUi = false;
        try {
            PropertiesLoader propertiesLoader = new PropertiesLoader();
            boolean useAlphaFirmware = Boolean.parseBoolean(propertiesLoader.retrieveProperties(Constants.GW_ALPHA_DOWNLOAD));
            log.info("Checking for Glow Worm Luciferin Update{}", useAlphaFirmware ? " using Alpha channel." : "");
            if (!GuiSingleton.getInstance().deviceTableData.isEmpty()) {
                ArrayList<GlowWormDevice> devicesToUpdate = findGlowWormDevicesToUpdate(useAlphaFirmware);
                devicesToUpdate.forEach(GuiSingleton.getInstance()::registerGlowWormUpdate);
                if (MainSingleton.getInstance().isHeadlessMode()) {
                    updateGlowWormHeadless(devicesToUpdate);
                } else if (!devicesToUpdate.isEmpty()) {
                    javafx.application.Platform.runLater(() -> {
                        try {
                            showGlowWormUpdateDialog(devicesToUpdate);
                        } finally {
                            onCheckComplete.run();
                        }
                    });
                    handedOffToUi = true;
                } else if (showChangelog) {
                    MainSingleton.getInstance().guiManager.showNotification(CommonUtility.getWord(LabelKey.LATEST_VERSION), CommonUtility.getWord(LabelKey.NO_UPDATES), Constants.FIREFLY_LUCIFERIN, TrayIcon.MessageType.INFO);
                }
            }
        } finally {
            if (!handedOffToUi) {
                onCheckComplete.run();
            }
        }
    }

    /**
     * Find devices eligible for a Glow Worm firmware update.
     */
    private ArrayList<GlowWormDevice> findGlowWormDevicesToUpdate(boolean useAlphaFirmware) {
        ArrayList<GlowWormDevice> devicesToUpdate = new ArrayList<>();
        // Updating MQTT devices for FULL firmware or Serial devices for LIGHT firmware
        GuiSingleton.getInstance().deviceTableData.forEach(glowWormDevice -> {
            try {
                if (!MainSingleton.getInstance().config.isFullFirmware() || !glowWormDevice.getDeviceName().equals(Constants.USB_DEVICE)) {
                    // USB Serial device prior to 4.3.8 and there is no version information, needs the update so fake the version
                    if (glowWormDevice.getDeviceVersion().equals(Constants.DASH)) {
                        glowWormDevice.setDeviceVersion(Constants.LIGHT_FIRMWARE_DUMMY_VERSION);
                    }
                    if (checkRemoteUpdateGW(useAlphaFirmware, glowWormDevice.getDeviceVersion())) {
                        // If MQTT is enabled only first instance manage the update, if MQTT is disabled every instance, manage its notification
                        if (!MainSingleton.getInstance().config.isFullFirmware() || MainSingleton.getInstance().whoAmI == 1 || NetworkManager.currentTopicDiffersFromMainTopic()) {
                            devicesToUpdate.add(glowWormDevice);
                        }
                    }
                }
            } catch (RuntimeException e) {
                if (!MainSingleton.getInstance().isHeadlessMode()) {
                    throw e;
                }
                log.warn("Skipping firmware check for {}: invalid device information", glowWormDevice.getDeviceName(), e);
            }
        });
        return devicesToUpdate;
    }

    /**
     * Ask for confirmation and update the selected Glow Worm devices on the JavaFX thread.
     */
    private void showGlowWormUpdateDialog(ArrayList<GlowWormDevice> devicesToUpdate) {
        String deviceToUpdateStr = devicesToUpdate
                .stream()
                .map(s -> Constants.DASH + " " + "(" + s.getDeviceIP() + ") " + s.getDeviceName() + "\n")
                .collect(Collectors.joining());
        String deviceContent;
        if (devicesToUpdate.size() == 1) {
            deviceContent = MainSingleton.getInstance().config.isFullFirmware() ? CommonUtility.getWord(LabelKey.DEVICE_UPDATED) : CommonUtility.getWord(LabelKey.DEVICE_UPDATED_LIGHT);
        } else {
            deviceContent = CommonUtility.getWord(LabelKey.DEVICES_UPDATED);
        }
        String upgradeMessage;
        if (NativeExecutor.isLinux()) {
            upgradeMessage = CommonUtility.getWord(LabelKey.UPDATE_NEEDED_LINUX);
        } else {
            upgradeMessage = CommonUtility.getWord(LabelKey.UPDATE_NEEDED);
        }
        boolean isAutomaticUpdateCapable = isAutomaticUpdateCapable(devicesToUpdate);
        Optional<ButtonType> result = MainSingleton.getInstance().guiManager.showAlert(Constants.FIREFLY_LUCIFERIN,
                CommonUtility.getWord(LabelKey.NEW_FIRMWARE_AVAILABLE), deviceContent + deviceToUpdateStr
                        + (isAutomaticUpdateCapable ? CommonUtility.getWord(LabelKey.UPDATE_BACKGROUND) : upgradeMessage)
                        + "\n", Alert.AlertType.CONFIRMATION);
        ButtonType button = result.orElse(ButtonType.OK);
        if (isAutomaticUpdateCapable) {
            if (button == ButtonType.OK) {
                GuiSingleton.getInstance().setGlowWormUpdateInProgress(true);
                try {
                    if (MainSingleton.getInstance().RUNNING) {
                        MainSingleton.getInstance().guiManager.stopCapturingThreads(true);
                        CommonUtility.sleepSeconds(15);
                    }
                    if (MainSingleton.getInstance().config.isMqttEnable()) {
                        log.info("Starting web server");
                        NetworkManager.publishToTopic(NetworkManager.getTopic(Constants.TOPIC_UPDATE_MQTT),
                                CommonUtility.toJsonString(new WebServerStarterDto(true)));
                        devicesToUpdate.forEach(glowWormDevice -> executeUpdate(glowWormDevice, false));
                    } else {
                        devicesToUpdate.forEach(glowWormDevice -> {
                            log.info("Starting web server: {}", glowWormDevice.getDeviceIP());
                            TcpClient.httpGet(CommonUtility.toJsonString(new WebServerStarterDto(true)),
                                    NetworkManager.getTopic(Constants.TOPIC_UPDATE_MQTT), glowWormDevice.getDeviceIP());
                            log.info("Updating: {}", glowWormDevice.getDeviceIP());
                            CommonUtility.sleepSeconds(5);
                            executeUpdate(glowWormDevice, false);
                        });
                        CommonUtility.delaySeconds(() -> MainSingleton.getInstance().guiManager.startCapturingThreads(), 60);
                    }
                } finally {
                    GuiSingleton.getInstance().setGlowWormUpdateInProgress(false);
                }
            }
        } else {
            if (button == ButtonType.OK) {
                if (NativeExecutor.isLinux()) {
                    devicesToUpdate.forEach(glowWormDevice -> executeUpdate(glowWormDevice, true));
                } else {
                    MainSingleton.getInstance().guiManager.surfToURL(Constants.WEB_INSTALLER_URL);
                }
            }
        }
    }

    /**
     * Update each compatible Glow Worm device without showing a confirmation dialog.
     *
     * @param devicesToUpdate devices with an available firmware update
     */
    private void updateGlowWormHeadless(List<GlowWormDevice> devicesToUpdate) {
        List<GlowWormDevice> eligibleDevices = new ArrayList<>();
        for (GlowWormDevice device : devicesToUpdate) {
            try {
                ArrayList<GlowWormDevice> singleDevice = new ArrayList<>(List.of(device));
                if (versionNumberToNumber(device.getDeviceVersion()) > versionNumberToNumber(Constants.MINIMUM_FIRM_FOR_AUTO_UPGRADE)
                        && isAutomaticUpdateCapable(singleDevice)) {
                    eligibleDevices.add(device);
                } else {
                    log.warn("Skipping automatic firmware update for {}: manual update required", device.getDeviceName());
                }
            } catch (RuntimeException e) {
                log.warn("Skipping automatic firmware update for {}: invalid device information", device.getDeviceName(), e);
            }
        }
        if (eligibleDevices.isEmpty()) {
            return;
        }
        GuiSingleton.getInstance().setGlowWormUpdateInProgress(true);
        try {
            if (MainSingleton.getInstance().RUNNING) {
                MainSingleton.getInstance().guiManager.stopCapturingThreads(true);
                CommonUtility.sleepSeconds(15);
            }
            if (MainSingleton.getInstance().config.isMqttEnable()) {
                log.info("Starting web server");
                NetworkManager.publishToTopic(NetworkManager.getTopic(Constants.TOPIC_UPDATE_MQTT),
                        CommonUtility.toJsonString(new WebServerStarterDto(true)));
                for (GlowWormDevice device : eligibleDevices) {
                    try {
                        executeUpdate(device, false);
                    } catch (RuntimeException e) {
                        log.error("Firmware update failed for {}", device.getDeviceName(), e);
                    }
                }
            } else {
                try {
                    for (GlowWormDevice device : eligibleDevices) {
                        try {
                            log.info("Starting web server: {}", device.getDeviceIP());
                            TcpClient.httpGet(CommonUtility.toJsonString(new WebServerStarterDto(true)),
                                    NetworkManager.getTopic(Constants.TOPIC_UPDATE_MQTT), device.getDeviceIP());
                            log.info("Updating: {}", device.getDeviceIP());
                            CommonUtility.sleepSeconds(5);
                            executeUpdate(device, false);
                        } catch (RuntimeException e) {
                            log.error("Firmware update failed for {}", device.getDeviceName(), e);
                        }
                    }
                } finally {
                    CommonUtility.delaySeconds(() -> MainSingleton.getInstance().guiManager.startCapturingThreads(), 60);
                }
            }
        } finally {
            GuiSingleton.getInstance().setGlowWormUpdateInProgress(false);
        }
    }

    /**
     * Logic about devices that can't be auto upgraded anymore
     *
     * @param devicesToUpdate devices that can be upgraded but needs a check for compatibility
     * @return true if the devices can be updated
     */
    boolean isAutomaticUpdateCapable(ArrayList<GlowWormDevice> devicesToUpdate) {
        if (!MainSingleton.getInstance().config.isFullFirmware()) {
            return false;
        }
        for (GlowWormDevice gw : devicesToUpdate) {
            if (Enums.SupportedDevice.ESP8266.name().equals(gw.getDeviceBoard())
                    && versionNumberToNumber(gw.getDeviceVersion()) <= versionNumberToNumber(Constants.MINIMUM_FIRM_FOR_AUTO_UPGRADE_ESP8266_1M)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Check if the connected device match the minimum firmware version requirements for this Firefly Luciferin version
     * Returns true if the connected device have a compatible firmware version, if satellites are configured, check for
     * satellites too
     *
     * @return true or false, null if there is no device or if not all satellites has been engaged
     */
    public Boolean firmwareMatchMinimumRequirements() {
        List<GlowWormDevice> devices = CommonUtility.getDeviceToUseWithSatellites();
        List<Boolean> results = new ArrayList<>();
        // if all satellites are engaged along with the main instance
        if (!devices.isEmpty() && devices.size() == MainSingleton.getInstance().config.getSatellites().size() + 1) {
            for (GlowWormDevice gwd : devices) {
                results.add(checkFirmwareVersion(gwd));
            }
            boolean isThereNull = results.stream().anyMatch(Objects::isNull);
            boolean isThereFalse = results.stream().anyMatch(res -> (res != null && !res));
            if (isThereNull) return null;
            else return !isThereFalse;
        } else {
            return null;
        }
    }

}
