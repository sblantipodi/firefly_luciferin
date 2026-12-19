/*
  MessageServer.java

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
package org.dpsoftware.network;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.NativeExecutor;
import org.dpsoftware.config.Configuration;
import org.dpsoftware.config.Constants;
import org.dpsoftware.config.Enums;
import org.dpsoftware.grabber.ColorFloat;
import org.dpsoftware.gui.GuiSingleton;
import org.dpsoftware.managers.StorageManager;
import org.dpsoftware.managers.dto.StateStatusDto;
import org.dpsoftware.utilities.CommonUtility;

import java.awt.*;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Message server using Java Sockets, used for single instance multi monitor
 */
@Slf4j
@Getter
@Setter
public class MessageServer {

    private Color[] leds;
    private ColorFloat[] satelliteSource;
    private boolean firstDisplayReceived = false;
    private boolean secondDisplayReceived = false;
    private boolean thirdDisplayReceived = false;
    private int firstDisplayLedNum = 0;
    private int secondDisplayLedNum = 0;
    private ServerSocket serverSocket;
    private Configuration monitorConfig1, monitorConfig2, monitorConfig3;
    private ScheduledExecutorService serverWatchdog;

    private static StateStatusDto getStateStatusDto() {
        StateStatusDto stateStatusDto = new StateStatusDto();
        stateStatusDto.setEffect(MainSingleton.getInstance().config.getEffect());
        stateStatusDto.setRunning(MainSingleton.getInstance().RUNNING);
        stateStatusDto.setDeviceTableData(GuiSingleton.getInstance().deviceTableData);
        stateStatusDto.setFpsgwconsumer(MainSingleton.getInstance().FPS_GW_CONSUMER);
        stateStatusDto.setExit(MainSingleton.getInstance().closeOtherInstaces);
        return stateStatusDto;
    }

    /**
     * Start message server for multi screen, single instance
     */
    public void startMessageServer() {
        if (serverWatchdog != null && !serverWatchdog.isShutdown()) {
            return;
        }
        serverWatchdog = Executors.newSingleThreadScheduledExecutor();
        serverWatchdog.scheduleWithFixedDelay(() -> {
            if (isRunning()) {
                return;
            }
            try {
                start(Constants.MSG_SERVER_PORT);
            } catch (IOException e) {
                log.error("Unable to start message server: {}", e.getMessage());
            }
        }, 0, 2, TimeUnit.SECONDS);
    }

    /**
     * Loads a complete monitor layout before replacing any counts. A changed
     * boundary invalidates a partial frame even when the total LED count is stable.
     */
    public synchronized void initNumLed() {
        StorageManager sm = new StorageManager();
        // Server starts if there are 2 or more monitors
        Configuration newMonitorConfig1 = sm.readConfigFile(Constants.CONFIG_FILENAME);
        Configuration newMonitorConfig2 = sm.readConfigFile(Constants.CONFIG_FILENAME_2);
        Integer newFirstDisplayLedNum = getFullscreenLedNum(newMonitorConfig1);
        Integer newSecondDisplayLedNum = getFullscreenLedNum(newMonitorConfig2);
        Configuration newMonitorConfig3 = null;
        Integer thirdDisplayLedNum = 0;
        if (MainSingleton.getInstance().config.getMultiMonitor() == 3) {
            newMonitorConfig3 = sm.readConfigFile(Constants.CONFIG_FILENAME_3);
            thirdDisplayLedNum = getFullscreenLedNum(newMonitorConfig3);
        }
        if (newFirstDisplayLedNum == null || newSecondDisplayLedNum == null || thirdDisplayLedNum == null) {
            log.warn("Unable to refresh LED number, keeping previous monitor configuration");
            return;
        }
        int total = newFirstDisplayLedNum + newSecondDisplayLedNum + thirdDisplayLedNum;
        if (leds == null || leds.length != total || firstDisplayLedNum != newFirstDisplayLedNum
                || secondDisplayLedNum != newSecondDisplayLedNum) {
            leds = new Color[total];
            resetDisplayReceived();
        }
        monitorConfig1 = newMonitorConfig1;
        monitorConfig2 = newMonitorConfig2;
        monitorConfig3 = newMonitorConfig3;
        firstDisplayLedNum = newFirstDisplayLedNum;
        secondDisplayLedNum = newSecondDisplayLedNum;
        NetworkSingleton.getInstance().totalLedNum = total;
    }

    /**
     * Get fullscreen LED count from a monitor configuration.
     *
     * @param config monitor configuration
     * @return LED count, null when config is temporarily unavailable or incomplete
     */
    private Integer getFullscreenLedNum(Configuration config) {
        if (config == null || config.getLedMatrix() == null) {
            return null;
        }
        LinkedHashMap<Integer, org.dpsoftware.LEDCoordinate> fullscreenLedMatrix = config.getLedMatrix().get(Enums.AspectRatio.FULLSCREEN.getBaseI18n());
        return fullscreenLedMatrix == null ? null : fullscreenLedMatrix.size();
    }

    /**
     * Reset received-frame flags when LED buffers are rebuilt.
     */
    private void resetDisplayReceived() {
        firstDisplayReceived = false;
        secondDisplayReceived = false;
        thirdDisplayReceived = false;
    }

    /**
     * Start the message server, accepts multiple connections
     *
     * @param port used for the message server
     * @throws IOException socket error
     */
    public void start(int port) throws IOException {
        log.info("Starting message server");
        leds = new Color[NetworkSingleton.getInstance().totalLedNum];
        serverSocket = new ServerSocket(port, 50, InetAddress.getByName(Constants.MSG_SERVER_HOST));
        log.info("Message server listening on {}:{}", Constants.MSG_SERVER_HOST, port);
        while (!NetworkSingleton.getInstance().closeServer) {
            if (!serverSocket.isClosed()) {
                new ClientHandler(serverSocket.accept()).start();
            }
        }
    }

    /**
     * Stop the message server
     *
     * @throws IOException socket error
     */
    public void stop() throws IOException {
        log.info("Stopping message server");
        if (serverSocket != null) {
            serverSocket.close();
        }
        if (serverWatchdog != null) {
            serverWatchdog.shutdownNow();
        }
    }

    /**
     * Check if message server is listening.
     *
     * @return true if server socket is open
     */
    public boolean isRunning() {
        return serverSocket != null && !serverSocket.isClosed();
    }

    /**
     * Start stop capture based on other instances input
     *
     * @param msg client input
     */
    void startStopCapture(String msg) {
        JsonNode stateStatusDto = CommonUtility.fromJsonToObject(msg);
        assert stateStatusDto != null;
        boolean otherInstanceRunning = stateStatusDto.get(Constants.RUNNING).asBoolean();
        if (MainSingleton.getInstance().RUNNING != otherInstanceRunning) {
            if (otherInstanceRunning) {
                MainSingleton.getInstance().guiManager.startCapturingThreads();
            } else {
                MainSingleton.getInstance().guiManager.stopCapturingThreads(false);
            }
        }
    }

    /**
     * Merges one monitor's samples under the same lock as layout changes. Publishes
     * a snapshot only when every monitor has supplied a complete frame.
     *
     * @param inputLine local monitor frame in packed RGB or floating-point format
     */
    synchronized void collectAndSendData(String inputLine) {
        try {
            initNumLed();
            String[] ledsString = inputLine.split(",");
            int instanceNumber = Integer.parseInt(ledsString[0]);
            int expectedLedNum = getExpectedLedNum(instanceNumber);
            if (expectedLedNum == 0) {
                resetDisplayReceived();
                return;
            }
            updateSatelliteBuffer();
            int startIndex = switch (instanceNumber) {
                case 1 -> 0;
                case 2 -> firstDisplayLedNum;
                default -> firstDisplayLedNum + secondDisplayLedNum;
            };
            String payload = ledsString.length == 2 ? ledsString[1] : "";
            if (payload.startsWith(MessageClient.FLOAT_RGB_DITHER) || payload.startsWith(MessageClient.FLOAT_RGB_ROUND)) {
                readFloatColors(payload, startIndex, expectedLedNum);
            } else {
                readPackedColors(ledsString, startIndex, expectedLedNum);
            }
            switch (instanceNumber) {
                case 1 -> firstDisplayReceived = true;
                case 2 -> secondDisplayReceived = true;
                case 3 -> thirdDisplayReceived = true;
            }
            if (firstDisplayReceived && secondDisplayReceived
                    && (MainSingleton.getInstance().config.getMultiMonitor() == 2 || thirdDisplayReceived)) {
                resetDisplayReceived();
                offerCompleteFrame();
            }
        } catch (IllegalArgumentException | ArrayIndexOutOfBoundsException e) {
            resetDisplayReceived();
            log.debug("Discarding invalid monitor frame", e);
        }
    }

    /**
     * Restarts assembly when satellite sampling is enabled, disabled or resized.
     * Zero samples means the primary strip only needs packed RGB.
     */
    private void updateSatelliteBuffer() {
        int requiredSamples = MainSingleton.getInstance().config.needsSatelliteSamples() ? leds.length : 0;
        int currentSamples = satelliteSource == null ? 0 : satelliteSource.length;
        if (currentSamples == requiredSamples) return;
        satelliteSource = requiredSamples == 0 ? null : new ColorFloat[requiredSamples];
        resetDisplayReceived();
    }

    /**
     * Keeps the original samples for satellites and rounds the primary strip in
     * the sending monitor's local LED order.
     *
     * @param payload prefixed Base64 RGB triples
     * @param start   first LED of this monitor in the combined frame
     * @param count   expected number of monitor LEDs
     * @throws IllegalArgumentException if the payload is malformed or the layout changed
     */
    private void readFloatColors(String payload, int start, int count) {
        boolean dither = payload.startsWith(MessageClient.FLOAT_RGB_DITHER);
        String prefix = dither ? MessageClient.FLOAT_RGB_DITHER : MessageClient.FLOAT_RGB_ROUND;
        ByteBuffer rgb = ByteBuffer.wrap(Base64.getDecoder().decode(payload.substring(prefix.length())));
        if (rgb.remaining() != count * 3 * Float.BYTES) {
            throw new IllegalArgumentException("Unexpected monitor sample count");
        }
        for (int i = 0; i < count; i++) {
            ColorFloat sample = new ColorFloat(rgb.getFloat(), rgb.getFloat(), rgb.getFloat());
            leds[start + i] = dither ? sample.toDitheredColor(i) : sample.toColor();
            if (satelliteSource != null) satelliteSource[start + i] = sample;
        }
    }

    /**
     * Reads an existing 8-bit monitor frame, including clients without float support.
     *
     * @param fields monitor number followed by packed RGB values
     * @param start  first LED of this monitor in the combined frame
     * @param count  expected number of monitor LEDs
     * @throws IllegalArgumentException if a color is invalid or the layout changed
     */
    private void readPackedColors(String[] fields, int start, int count) {
        if (fields.length - 1 != count) throw new IllegalArgumentException("Unexpected monitor color count");
        for (int i = 0; i < count; i++) {
            Color color = new Color(Integer.parseInt(fields[i + 1]));
            leds[start + i] = color;
            if (satelliteSource != null) {
                satelliteSource[start + i] = new ColorFloat(color.getRed(), color.getGreen(), color.getBlue());
            }
        }
    }

    /**
     * Get expected LED count for a monitor instance.
     *
     * @param instanceNumber monitor instance number
     * @return expected LED count
     */
    private int getExpectedLedNum(int instanceNumber) {
        return switch (instanceNumber) {
            case 1 -> firstDisplayLedNum;
            case 2 -> secondDisplayLedNum;
            case 3 ->
                    MainSingleton.getInstance().config.getMultiMonitor() == 3 && monitorConfig3 != null ? getFullscreenLedNum(monitorConfig3) : 0;
            default -> 0;
        };
    }

    /**
     * Publishes independent snapshots so later monitor updates cannot overwrite queued samples.
     */
    private void offerCompleteFrame() {
        for (Color led : leds) {
            if (led == null) {
                resetDisplayReceived();
                return;
            }
        }
        MainSingleton.getInstance().offerLatestFrame(leds.clone(), satelliteSource == null ? null : satelliteSource.clone());
    }

    /**
     * Client handler, it waits for all the monitors and then sends the message to the queue
     */
    private class ClientHandler extends Thread {
        private final Socket clientSocket;

        public ClientHandler(Socket socket) {
            this.clientSocket = socket;
        }

        /**
         * Processes status, control and frame messages until the client disconnects.
         */
        public void run() {
            try {
                PrintWriter out = new PrintWriter(clientSocket.getOutputStream(), true);
                BufferedReader in = new BufferedReader(new InputStreamReader(clientSocket.getInputStream()));
                String inputLine;
                while ((inputLine = in.readLine()) != null) {
                    // Send status to clients
                    if (inputLine.equals(Constants.MSG_SERVER_STATUS)) {
                        StateStatusDto stateStatusDto = getStateStatusDto();
                        out.println(CommonUtility.toJsonString(stateStatusDto));
                    } else if (inputLine.contains(Constants.CLIENT_ACTION)) {
                        startStopCapture(inputLine);
                        out.println(Constants.OK);
                    } else if (Constants.EXIT.equals(inputLine)) {
                        out.println("bye");
                        NativeExecutor.exit();
                        break;
                    } else { // Collect data from clients and send it to the strip
                        collectAndSendData(inputLine);
                        out.println(Constants.OK);
                    }
                }
                in.close();
                out.close();
                clientSocket.close();
            } catch (IOException e) {
                log.error(e.getMessage());
            }
        }
    }
}
