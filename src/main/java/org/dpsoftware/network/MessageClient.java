/*
  MessageClient.java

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

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import lombok.extern.slf4j.Slf4j;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.NativeExecutor;
import org.dpsoftware.config.Configuration;
import org.dpsoftware.config.Constants;
import org.dpsoftware.config.Enums;
import org.dpsoftware.grabber.ColorFloat;
import org.dpsoftware.gui.GuiSingleton;
import org.dpsoftware.gui.elements.GlowWormDevice;
import org.dpsoftware.utilities.CommonUtility;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Message client for Java Sockets, used for single device multi monitor
 */
@Slf4j
public class MessageClient {

    // Both formats carry the same float RGB triples. The prefix selects primary-strip rounding only.
    static final String FLOAT_RGB_DITHER = "D:";
    static final String FLOAT_RGB_ROUND = "F:";

    public Socket clientSocket;
    private PrintWriter out;
    private BufferedReader in;
    private long lastConnectionAttempt;

    /**
     * Polls the main instance over the same connection used for shared-strip frames.
     */
    public static void getSingleInstanceMultiScreenStatus() {
        ScheduledExecutorService scheduledExecutorService = Executors.newScheduledThreadPool(1);
        // Create a task that runs every 2 seconds
        Runnable framerateTask = () -> {
            try {
                MessageClient client = NetworkSingleton.getInstance().msgClient;
                if (!client.startConnection(Constants.MSG_SERVER_HOST, Constants.MSG_SERVER_PORT)) {
                    return;
                }
                String response = client.sendMessage(Constants.MSG_SERVER_STATUS);
                if (response.isEmpty()) {
                    return;
                }
                JsonNode stateStatusDto = CommonUtility.fromJsonToObject(response);
                assert stateStatusDto != null;
                MainSingleton.getInstance().config.setEffect(stateStatusDto.get(Constants.EFFECT).asText());
                boolean mainInstanceRunning = stateStatusDto.get(Constants.RUNNING).asText().equals(Constants.TRUE);
                // Close instance if server is closed.
                boolean exit = stateStatusDto.get(Constants.EXIT.toLowerCase()).asBoolean();
                if (!CommonUtility.isSingleDeviceMainInstance() && exit) {
                    NativeExecutor.exit();
                }
                MainSingleton.getInstance().FPS_GW_CONSUMER = Float.parseFloat(stateStatusDto.get(Constants.FPS_GW_CONSUMER).asText());
                // Update device table data
                GuiSingleton.getInstance().deviceTableData.remove(0, GuiSingleton.getInstance().deviceTableData.size());
                JsonNode arrayNode = stateStatusDto.get(Constants.DEVICE_TABLE_DATA);
                if (arrayNode.isArray()) {
                    ObjectReader reader = CommonUtility.JSON_MAPPER.readerFor(new TypeReference<List<GlowWormDevice>>() {
                    });
                    List<GlowWormDevice> list = reader.readValue(arrayNode);
                    GuiSingleton.getInstance().deviceTableData.addAll(list);
                }
                // Set other instances Running
                if (MainSingleton.getInstance().RUNNING != mainInstanceRunning) {
                    if (mainInstanceRunning) {
                        MainSingleton.getInstance().guiManager.startCapturingThreads();
                    } else {
                        MainSingleton.getInstance().guiManager.stopCapturingThreads(false);
                    }
                }
            } catch (Exception e) {
                log.error(e.getMessage());
            }
        };
        scheduledExecutorService.scheduleAtFixedRate(framerateTask, 10, 2, TimeUnit.SECONDS);
    }

    /**
     * Encodes a monitor's samples for the local line-oriented connection. Only the
     * main instance knows the satellite layout, so shared UDP strips carry float RGB
     * triples and the monitor's primary rounding mode. Other outputs keep packed RGB.
     *
     * @param instance monitor number starting at one
     * @param samples capture colors after smoothing and temperature correction
     * @param config monitor output settings
     * @return one frame without the line terminator
     */
    public static String encodeFrame(int instance, ColorFloat[] samples, Configuration config) {
        boolean dither = config.isDithering();
        if (config.isWirelessStream() && Enums.StreamType.UDP.getStreamType().equals(config.getStreamType())) {
            ByteBuffer rgb = ByteBuffer.allocate(samples.length * 3 * Float.BYTES);
            for (ColorFloat color : samples) {
                rgb.putFloat(color.r()).putFloat(color.g()).putFloat(color.b());
            }
            String prefix = dither ? FLOAT_RGB_DITHER : FLOAT_RGB_ROUND;
            return instance + "," + prefix + Base64.getEncoder().encodeToString(rgb.array());
        }
        StringBuilder message = new StringBuilder().append(instance).append(',');
        for (int i = 0; i < samples.length; i++) {
            var color = dither ? samples[i].toDitheredColor(i) : samples[i].toColor();
            message.append(color.getRGB()).append(',');
        }
        return message.toString();
    }

    /**
     * Check if the client is connected to the message server.
     *
     * @return true if connected
     */
    public boolean isConnected() {
        return clientSocket != null && clientSocket.isConnected() && !clientSocket.isClosed() && out != null && in != null;
    }

    /**
     * Opens or reuses the connection shared by capture and status requests.
     *
     * @param ip   ip of the msg server
     * @param port port of the msg server
     * @return true when connected, false on connection failure or during the retry delay
     */
    @SuppressWarnings("all")
    public synchronized boolean startConnection(String ip, int port) {
        if (isConnected()) {
            return true;
        }
        long now = System.currentTimeMillis();
        if (now - lastConnectionAttempt < Constants.UDP_RECONNECT_DELAY_MS) {
            return false;
        }
        lastConnectionAttempt = now;
        try {
            clientSocket = new Socket(ip, port);
            out = new PrintWriter(clientSocket.getOutputStream(), true);
            in = new BufferedReader(new InputStreamReader(clientSocket.getInputStream()));
            return true;
        } catch (IOException e) {
            closeConnection();
            log.info("Message server not ready: {}", e.getMessage());
            return false;
        }
    }

    /**
     * Exchanges one request and its response atomically on the shared connection.
     *
     * @param msg message to send
     * @return server response, or an empty string on disconnect or I/O failure
     */
    public synchronized String sendMessage(String msg) {
        try {
            if (isConnected()) {
                out.println(msg);
                String response = in.readLine();
                if (response == null) {
                    closeConnection();
                    return "";
                }
                return response;
            }
        } catch (IOException e) {
            closeConnection();
            log.warn("Message server connection lost: {}", e.getMessage());
        }
        return "";
    }

    private void closeConnection() {
        try {
            if (in != null) {
                in.close();
            }
            if (out != null) {
                out.close();
            }
            if (clientSocket != null) {
                clientSocket.close();
            }
        } catch (IOException e) {
            log.debug(e.getMessage());
        } finally {
            in = null;
            out = null;
            clientSocket = null;
        }
    }

    /**
     * Close connection to the msg server
     *
     */
    @SuppressWarnings("unused")
    public void stopConnection() {
        log.info("Stopping message client");
        closeConnection();
    }
}
