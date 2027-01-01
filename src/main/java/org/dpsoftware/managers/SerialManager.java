/*
  SerialManager.java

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

import com.fazecast.jSerialComm.SerialPort;
import com.fazecast.jSerialComm.SerialPortDataListener;
import com.fazecast.jSerialComm.SerialPortEvent;
import javafx.application.Platform;
import javafx.scene.control.Alert;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.dpsoftware.LEDCoordinate;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.NativeExecutor;
import org.dpsoftware.audio.AudioSingleton;
import org.dpsoftware.config.Constants;
import org.dpsoftware.config.Enums;
import org.dpsoftware.grabber.GStreamerGrabber;
import org.dpsoftware.grabber.GrabberSingleton;
import org.dpsoftware.gui.GuiManager;
import org.dpsoftware.gui.GuiSingleton;
import org.dpsoftware.gui.LabelKey;
import org.dpsoftware.gui.elements.GlowWormDevice;
import org.dpsoftware.network.NetworkSingleton;
import org.dpsoftware.utilities.CommonUtility;

import java.awt.*;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Serial port utility
 */
@Slf4j
public class SerialManager {

    private static final String BOOT_BAUD_RATE = "BAUDRATE IN USE=";
    // Glow Worm sends its serial status every ten seconds when UDP streaming is idle.
    private static final long BAUD_RATE_PROBE_NANOS = TimeUnit.SECONDS.toNanos(11);
    private static final Object CONNECTION_LOCK = new Object();
    private static final ScheduledExecutorService CONNECTION_EXECUTOR = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("serial-connection").factory());
    private static long connectionRequest;
    private static volatile BaudRateAdjustment baudRateAdjustment;
    /**
     * Localized message shown during an alternative baud rate scan, or {@code null} while idle.
     */
    @Getter
    private static volatile String baudRateScanNotice;
    // All manager instances share the current port. Its output lock protects the pacing state.
    private static volatile SerialFramePacer framePacer = new SerialFramePacer();
    /**
     * Port confirmed by the firmware as a physical UART. Native USB ignores the nominal baud rate.
     */
    private static volatile SerialPort uartPort;
    private final LongSupplier frameClock;
    private boolean alertSent;

    /**
     * Uses the monotonic system clock to pace USB video frames.
     */
    public SerialManager() {
        this(System::nanoTime);
    }

    /**
     * Creates a manager with a controllable clock for serial frame scheduling.
     *
     * @param frameClock monotonic time in nanoseconds, sampled under the serial output lock
     */
    SerialManager(LongSupplier frameClock) {
        this.frameClock = frameClock;
    }

    /**
     * Lets the first frame after a stop or reconnect go through immediately.
     * Replacing the schedule keeps a write still in progress from restoring an old deadline.
     */
    public static void resetSerialPacing() {
        framePacer = new SerialFramePacer();
    }

    /**
     * Writes the legacy {@code DPsoft} prefix, device settings, and settings checksum.
     * The checksum covers the settings bytes. The RLE map and RGB payload follow separately.
     *
     * @param ledsArray serial frame buffer
     * @param j index of the last byte already written, or {@code -1} for an empty buffer
     * @param baudRateToSend firmware baud rate code, or zero to keep the current rate
     * @param ldrAction pending LDR action included with this frame
     * @param totalLeds number of physical LEDs in the encoded frame
     * @return position of the last byte written
     */
    private static int computeChecksumAndData(byte[] ledsArray, int j, int baudRateToSend, int ldrAction, int totalLeds) {
        // Byte is limited to 255, use byte splitting via byte shifting
        int ledsCountHi = (totalLeds >> 8) & 0xFF;             // Byte high
        int ledsCountLo = totalLeds & 0xFF;                    // Byte low
        int brightnessToSend = (AudioSingleton.getInstance().AUDIO_BRIGHTNESS == 255 ? CommonUtility.getNightBrightness() : AudioSingleton.getInstance().AUDIO_BRIGHTNESS) & 0xff;
        int gpioToSend = (MainSingleton.getInstance().gpio) & 0xff;
        int whiteTempToSend = (MainSingleton.getInstance().config.getWhiteTemperature()) & 0xff;
        int fireflyEffectToSend = (MainSingleton.getInstance().fireflyEffect) & 0xff;
        int enableLdr = (MainSingleton.getInstance().config.isEnableLDR() ? 1 : 2) & 0xff;
        int ldrTurnOff = (MainSingleton.getInstance().config.isLdrTurnOff() ? 1 : 2) & 0xff;
        int ldrInterval = (MainSingleton.getInstance().config.getLdrInterval()) & 0xff;
        int ldrMin = (MainSingleton.getInstance().config.getLdrMin()) & 0xff;
        int ldrActionToUse = ldrAction & 0xff;
        int colorModeToSend = (MainSingleton.getInstance().config.getColorMode()) & 0xff;
        int colorOrderToSend = (MainSingleton.getInstance().colorOrder) & 0xff;
        int relayPinToSend = (MainSingleton.getInstance().relayPin >= 0 ? MainSingleton.getInstance().relayPin + 10 : 0) & 0xff;
        int relayInvToSend = (MainSingleton.getInstance().relayInv ? 11 : 10) & 0xff;
        int sbPinToSend = (MainSingleton.getInstance().sbPin >= 0 ? MainSingleton.getInstance().sbPin + 10 : 0) & 0xff;
        int ldrPinToSend = (MainSingleton.getInstance().ldrPin >= 0 ? MainSingleton.getInstance().ldrPin + 10 : 0) & 0xff;
        int gpioClockToSend = (MainSingleton.getInstance().gpioClockPin) & 0xff;
        // Write 26 bytes
        ledsArray[++j] = (byte) ('D');
        ledsArray[++j] = (byte) ('P');
        ledsArray[++j] = (byte) ('s');
        ledsArray[++j] = (byte) ('o');
        ledsArray[++j] = (byte) ('f');
        ledsArray[++j] = (byte) ('t');
        ledsArray[++j] = (byte) (ledsCountHi);
        ledsArray[++j] = (byte) (ledsCountLo);
        ledsArray[++j] = (byte) (brightnessToSend);
        ledsArray[++j] = (byte) (gpioToSend);
        ledsArray[++j] = (byte) (baudRateToSend);
        ledsArray[++j] = (byte) (whiteTempToSend);
        ledsArray[++j] = (byte) (fireflyEffectToSend);
        ledsArray[++j] = (byte) (enableLdr);
        ledsArray[++j] = (byte) (ldrTurnOff);
        ledsArray[++j] = (byte) (ldrInterval);
        ledsArray[++j] = (byte) (ldrMin);
        ledsArray[++j] = (byte) (ldrActionToUse);
        ledsArray[++j] = (byte) (colorModeToSend);
        ledsArray[++j] = (byte) (colorOrderToSend);
        ledsArray[++j] = (byte) (relayPinToSend);
        ledsArray[++j] = (byte) (relayInvToSend);
        ledsArray[++j] = (byte) (sbPinToSend);
        ledsArray[++j] = (byte) (ldrPinToSend);
        ledsArray[++j] = (byte) (gpioClockToSend);
        ledsArray[++j] = (byte) ((ledsCountHi ^ ledsCountLo ^ brightnessToSend ^ gpioToSend ^ baudRateToSend ^ whiteTempToSend ^ fireflyEffectToSend
                ^ enableLdr ^ ldrTurnOff ^ ldrInterval ^ ldrMin ^ ldrActionToUse ^ colorModeToSend ^ colorOrderToSend
                ^ relayPinToSend ^ relayInvToSend ^ sbPinToSend ^ ldrPinToSend ^ gpioClockToSend ^ 0x55));

        return j;
    }

    /**
     * Updates the RLE debug log and overlay when compression diagnostics are enabled
     * and the encoded map has changed.
     *
     * @param rleEntries           encoded pairs of run count and group size
     * @param ledMatrixWithLeaders LED matrix with leader and follower flags
     * @param length               total number of LEDs in the strip
     */
    private static void printRleMaps(List<int[]> rleEntries, LinkedHashMap<Integer, LEDCoordinate> ledMatrixWithLeaders, int length) {
        if (!GrabberSingleton.getInstance().isLosslessCompressionLog()) {
            return;
        }
        // Group details
        StringBuilder sbEntries = new StringBuilder();
        StringBuilder groups = new StringBuilder();
        for (int i = 0; i < rleEntries.size(); i++) {
            int[] entry = rleEntries.get(i);
            int count = entry[0];
            int size = entry[1];
            groups.append(String.format("[%dx%d]", count, size));
            if (i < rleEntries.size() - 1) {
                groups.append(",");
            }
        }
        sbEntries.append(groups);
        if (NetworkSingleton.getInstance().getRleMapInUse().contentEquals(sbEntries)) {
            return;
        }
        NetworkSingleton.getInstance().setRleMapInUse(sbEntries.toString());
        log.debug(sbEntries.toString());
        // Visual printing
        NetworkSingleton.printVisualRleMap(ledMatrixWithLeaders, groups, length);
    }

    /**
     * Initialize Serial communication
     */
    public void initSerial() {
        initSerial("", "");
    }

    /**
     * Encodes a legacy USB frame with the device settings, a mode-1 RLE map, and
     * the RGB color of each group leader. If the grouping exceeds the firmware's
     * map limit or does not match the strip, a size-one group represents each LED.
     *
     * @param leds           one color per physical LED, in strip order
     * @param baudRateToSend firmware baud rate code, or zero to keep the current rate
     * @param ldrAction      LDR action to carry in this frame, or {@code 1} for no action
     * @return the complete serial frame
     * @throws IOException if even the size-one grouping exceeds the firmware's map limit
     */
    static byte[] encodeSerialFrame(Color[] leds, int baudRateToSend, int ldrAction) throws IOException {
        var result = NetworkSingleton.builtRleLeaders(leds);
        var ledMatrix = result.ledMatrix();
        var entries = result.rleEntries();
        int physical = 0;
        int expectedColors = 0;
        for (int[] entry : entries) {
            physical += entry[0] * entry[1];
            expectedColors += entry[0];
        }
        List<Color> leaderColors = new ArrayList<>();
        if (physical == leds.length && ledMatrix != null && ledMatrix.size() == leds.length
                && entries.size() <= Constants.MAX_RLE_ENTRIES) {
            int ledIndex = 0;
            for (LEDCoordinate coord : ledMatrix.values()) {
                if (!coord.isGroupedLed()) {
                    leaderColors.add(leds[ledIndex]);
                }
                ledIndex++;
            }
        }
        // Static maps can disagree with the frame or split a group larger than 255 LEDs into extra leaders.
        if (leaderColors.isEmpty() || leaderColors.size() != expectedColors) {
            entries = NetworkSingleton.buildAllLeadersRleEntries(leds.length);
            if (entries.size() > Constants.MAX_RLE_ENTRIES) {
                throw new IOException("Too many LEDs for the USB RLE map");
            }
            leaderColors = Arrays.asList(leds);
            if (GrabberSingleton.getInstance().isLosslessCompressionLog()) {
                ledMatrix = NetworkSingleton.allLeaders(leds.length).ledMatrix();
            }
        }
        printRleMaps(entries, ledMatrix, leds.length);
        byte[] frame = new byte[Constants.SERIAL_PARAMS + 2 + entries.size() * 2 + leaderColors.size() * 3];
        int j = computeChecksumAndData(frame, -1, baudRateToSend, ldrAction, leds.length);
        frame[++j] = 1;
        frame[++j] = (byte) entries.size();
        for (int[] entry : entries) {
            frame[++j] = (byte) entry[0];
            frame[++j] = (byte) entry[1];
        }
        for (Color color : leaderColors) {
            frame[++j] = (byte) color.getRed();
            frame[++j] = (byte) color.getGreen();
            frame[++j] = (byte) color.getBlue();
        }
        return frame;
    }

    /**
     * Read available serial bytes and retain any unfinished line for the next read.
     *
     * @param serial  port to read from
     * @param pending buffer shared across reads from this port
     * @return complete lines received, in order
     */
    private static List<String> readSerialLines(SerialPort serial, StringBuilder pending) {
        int available = Math.min(serial.bytesAvailable(), 4096);
        if (available <= 0) {
            return List.of();
        }
        byte[] bytes = new byte[available];
        int read = serial.readBytes(bytes, bytes.length);
        if (read <= 0) {
            return List.of();
        }
        pending.append(new String(bytes, 0, read, StandardCharsets.UTF_8));
        List<String> lines = new ArrayList<>();
        int end;
        while ((end = pending.indexOf("\n")) >= 0) {
            lines.add(pending.substring(0, end).stripTrailing());
            pending.delete(0, end + 1);
        }
        if (pending.length() > 4096) {
            pending.setLength(0);
        }
        return lines;
    }

    /**
     * Create a default device
     *
     * @return default device
     */
    private GlowWormDevice createDefaultDevice() {
        GlowWormDevice gwDevice = new GlowWormDevice();
        gwDevice.setDeviceName(Constants.USB_DEVICE);
        gwDevice.setDeviceIP(MainSingleton.getInstance().serial.getSystemPortName());
        gwDevice.setDhcpInUse(false);
        gwDevice.setWifi(Constants.DASH);
        gwDevice.setDeviceVersion(Constants.DASH);
        gwDevice.setDeviceBoard(Constants.DASH);
        gwDevice.setMac(Constants.DASH);
        gwDevice.setGpio(Constants.DASH);
        gwDevice.setNumberOfLEDSconnected(Constants.DASH);
        gwDevice.setLastSeen(MainSingleton.getInstance().formatter.format(new Date()));
        gwDevice.setFirmwareType(Constants.DASH);
        gwDevice.setBaudRate(Constants.DASH);
        gwDevice.setMqttTopic(Constants.DASH);
        gwDevice.setColorMode(Constants.DASH);
        gwDevice.setColorOrder(Enums.ColorOrder.GRB_GRBW.name());
        gwDevice.setLdrValue(Constants.DASH);
        gwDevice.setRelayPin(Constants.DASH);
        gwDevice.setRelayInvertedPin(false);
        gwDevice.setSbPin(Constants.DASH);
        gwDevice.setLdrPin(Constants.DASH);
        gwDevice.setGpioClock(Constants.DASH);
        gwDevice.setLedBuiltin(Constants.DASH);
        return gwDevice;
    }

    /**
     * Decode a baud rate from a firmware startup message or periodic status line.
     *
     * @param line complete serial line
     * @return supported baud rate reported by the firmware, or {@code null} if the line does not report one
     */
    static Enums.BaudRate reportedBaudRate(String line) {
        if (line.startsWith(BOOT_BAUD_RATE)) {
            return Enums.BaudRate.findByExtendedVal(line.substring(BOOT_BAUD_RATE.length()));
        }
        if (line.startsWith(Constants.SERIAL_BAUDRATE)) {
            try {
                return Enums.BaudRate.findByValue(Integer.parseInt(line.substring(Constants.SERIAL_BAUDRATE.length())));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    /**
     * Check whether the selected output identifies the serial port or uses automatic selection.
     *
     * @param selected   output device from the configuration
     * @param serialPort system name of the serial port
     * @return whether the configured output matches the port or is set to {@code AUTO}
     */
    public static boolean matchesOutputDevice(String selected, String serialPort) {
        return Constants.SERIAL_PORT_AUTO.equals(selected) || Objects.equals(selected, serialPort);
    }

    /**
     * Find the latest baud rate correction that still matches the active serial profile.
     *
     * @return applicable correction, or {@code null} when none applies
     */
    public static BaudRateAdjustment activeBaudRateAdjustment() {
        BaudRateAdjustment adjustment = baudRateAdjustment;
        MainSingleton main = MainSingleton.getInstance();
        var config = main.config;
        return adjustment != null && config != null && !config.isWirelessStream()
                && Objects.equals(adjustment.profile(), main.profileArg)
                && matchesOutputDevice(config.getOutputDevice(), adjustment.port())
                && Objects.equals(config.getBaudRate(), adjustment.detectedRate()) ? adjustment : null;
    }

    /**
     * Update the web scan status and send a desktop notification when scanning starts.
     *
     * @param message localized scan notice, or {@code null} to clear the web status
     */
    private static void setBaudRateScanNotice(String message) {
        if (Objects.equals(baudRateScanNotice, message)) {
            return;
        }
        baudRateScanNotice = message;
        MainSingleton main = MainSingleton.getInstance();
        if (message != null && main.guiManager != null && !main.isHeadlessMode()) {
            GuiManager gui = main.guiManager;
            Platform.runLater(() -> gui.showSerialBaudRateScanNotice(message));
        }
    }

    /**
     * Registers the USB device, replays its status lines, and starts serial output
     * with the first video frame eligible for immediate transmission.
     *
     * @param serial       open serial port
     * @param request      identifier of the current connection request
     * @param statusLines  complete device status lines collected during detection
     * @param pending      buffer holding any partial line from the probe
     * @param ongoingProbe probe to accept a late response at the fallback rate, or {@code null} once detection is complete
     */
    private void finishSerialConnection(SerialPort serial, long request, List<String> statusLines, StringBuilder pending, BaudRateProbe ongoingProbe) {
        MainSingleton main = MainSingleton.getInstance();
        serial.setComPortTimeouts(SerialPort.TIMEOUT_READ_SEMI_BLOCKING, main.config.getTimeout(), 0);
        log.info("{}{}", CommonUtility.getWord(LabelKey.SERIAL_PORT_IN_USE), serial.getSystemPortName());
        GuiSingleton.getInstance().deviceTableData.add(createDefaultDevice());
        statusLines.forEach(this::handleSerialEvent);
        log.info("Connected: Serial {} at {} baud", serial.getDescriptivePortName(), serial.getBaudRate());
        main.serialConnected = true;
        main.communicationError = false;
        resetSerialPacing();
        main.output = serial.getOutputStream();
        listenSerialEvents(serial, request, pending, ongoingProbe);
        if (main.guiManager != null) {
            main.guiManager.trayIconManager.resetTray();
        }
    }

    /**
     * Process incoming status lines and reconnect when the active USB port disconnects.
     *
     * @param serial       port to monitor
     * @param request      identifier used to ignore events from a superseded connection
     * @param pending      buffer holding any partial line between reads
     * @param ongoingProbe probe awaiting a firmware baud rate report after fallback, or {@code null}
     */
    private void listenSerialEvents(SerialPort serial, long request, StringBuilder pending, BaudRateProbe ongoingProbe) {
        serial.addDataListener(new SerialPortDataListener() {
            private boolean awaitingRate = ongoingProbe != null;

            @Override
            public int getListeningEvents() {
                return SerialPort.LISTENING_EVENT_DATA_AVAILABLE | SerialPort.LISTENING_EVENT_PORT_DISCONNECTED;
            }

            @Override
            public void serialEvent(SerialPortEvent event) {
                if (event.getEventType() == SerialPort.LISTENING_EVENT_DATA_AVAILABLE) {
                    for (String line : readSerialLines(serial, pending)) {
                        if (serial != MainSingleton.getInstance().serial) return;
                        handleSerialEvent(line);
                        if (awaitingRate) {
                            Enums.BaudRate detected = reportedBaudRate(line);
                            if (detected != null) {
                                awaitingRate = false;
                                CONNECTION_EXECUTOR.execute(() -> {
                                    synchronized (CONNECTION_LOCK) {
                                        if (request == connectionRequest) {
                                            ongoingProbe.applyDetectedRate(detected);
                                        }
                                    }
                                });
                            }
                        }
                    }
                } else if (event.getEventType() == SerialPort.LISTENING_EVENT_PORT_DISCONNECTED) {
                    CONNECTION_EXECUTOR.execute(() -> {
                        synchronized (CONNECTION_LOCK) {
                            if (request == connectionRequest && serial == MainSingleton.getInstance().serial) {
                                log.info("USB device disconnected");
                                closeSerial();
                                initSerial();
                            }
                        }
                    });
                }
            }
        });
    }

    /**
     * Attempts to send the current LED frame at the configured output rate.
     * Early frames and frames that would queue behind a busy UART are skipped
     * before encoding. The scheduler never sleeps or stores colors for a later send.
     *
     * @param leds one color per physical LED, or a single color for the whole strip
     * @return {@code true} after the frame is written and flushed to the serial output stream,
     *         or {@code false} if pacing, UART backlog, LED count or the connection prevents sending
     * @throws IOException if the frame cannot be encoded, written, or flushed
     */
    public boolean sendColorsViaUSB(Color[] leds) throws IOException {
        return sendColorsViaUSB(leds, 0, true);
    }

    /**
     * Queue a serial connection with optional port and baud rate overrides.
     *
     * @param portName explicit port name, or an empty string to use the configured output
     * @param baudrate explicit baud rate, or an empty string to detect it from the firmware
     */
    public void initSerial(String portName, String baudrate) {
        synchronized (CONNECTION_LOCK) {
            if (!MainSingleton.getInstance().config.isWirelessStream() || !portName.isEmpty()) {
                long request = ++connectionRequest;
                CONNECTION_EXECUTOR.execute(() -> connectSerial(request, portName, baudrate));
            }
        }
    }

    /**
     * Open the selected port and apply the explicit baud rate or start automatic detection.
     * Schedule a retry on failure. On Linux, report the first failure in a desktop dialog
     * or in the log when running headless.
     *
     * @param request  identifier of the queued connection request
     * @param portName explicit port name, or an empty string to use the configured output
     * @param baudRate explicit baud rate, or an empty string to enable detection
     */
    private void connectSerial(long request, String portName, String baudRate) {
        synchronized (CONNECTION_LOCK) {
            MainSingleton main = MainSingleton.getInstance();
            if (request != connectionRequest || (portName.isEmpty() && main.config.isWirelessStream())) {
                return;
            }
            try {
                closeSerialPort();
                SerialPort[] ports = SerialPort.getCommPorts();
                String selectedPort = portName.isEmpty() ? main.config.getOutputDevice() : portName;
                boolean auto = portName.isEmpty() && Constants.SERIAL_PORT_AUTO.equals(selectedPort);
                SerialPort serial = auto && ports.length > 0 ? ports[0] : Arrays.stream(ports)
                        .filter(port -> port.getSystemPortName().equals(selectedPort)).findFirst().orElse(null);
                if (serial != null) {
                    main.serial = serial;
                    serial.setDTRandRTS(false, false);
                    serial.setComPortTimeouts(SerialPort.TIMEOUT_NONBLOCKING, 0, 0);
                    if (serial.openPort()) {
                        if (auto && ports.length > 1) {
                            new GuiManager().showLocalizedNotification(LabelKey.SERIAL_PORT_AMBIGUOUS, LabelKey.SERIAL_PORT_AMBIGUOUS_CONTEXT,
                                    LabelKey.SERIAL_ERROR_TITLE, TrayIcon.MessageType.ERROR);
                            log.error(CommonUtility.getWord(LabelKey.SERIAL_ERROR_OPEN_HEADER));
                        }
                        if (baudRate.isEmpty()) {
                            new BaudRateProbe(serial, request).tryNextRate();
                            return;
                        }
                        if (serial.setComPortParameters(Integer.parseInt(baudRate), 8, 1, SerialPort.NO_PARITY)) {
                            finishSerialConnection(serial, request, List.of(), new StringBuilder(), null);
                            return;
                        }
                    }
                }
            } catch (RuntimeException e) {
                log.error("Could not open serial port", e);
            }
            retrySerialConnection(request, portName, baudRate);
            if (NativeExecutor.isLinux() && !alertSent) {
                alertSent = true;
                GuiManager.runLater(() -> {
                    String content = CommonUtility.getWord(LabelKey.USB_NOT_AVAILABLE_CONTENT);
                    if (NativeExecutor.isSnap()) {
                        content += CommonUtility.getWord(LabelKey.USB_NOT_AVAILABLE_CONTENT_SNAP);
                    }
                    main.guiManager.showAlert(CommonUtility.getWord(LabelKey.USB_NOT_AVAILABLE_TITLE),
                            CommonUtility.getWord(LabelKey.USB_NOT_AVAILABLE_HEADER), content, Alert.AlertType.WARNING);
                });
            }
        }
    }

    /**
     * Close the failed connection and schedule another attempt with the same parameters.
     *
     * @param request  identifier used to discard the retry if a newer request supersedes it
     * @param portName explicit port name, or an empty string to use the configured output
     * @param baudRate explicit baud rate, or an empty string to enable detection
     */
    private void retrySerialConnection(long request, String portName, String baudRate) {
        closeSerialPort();
        MainSingleton.getInstance().communicationError = true;
        CONNECTION_EXECUTOR.schedule(() -> connectSerial(request, portName, baudRate), 5, TimeUnit.SECONDS);
    }

    /**
     * Sends one frame to a compatible firmware. Encoding, writing, and consuming
     * a pending LDR action are serialized on the active output stream. If transmission
     * fails, the pending action is restored unless a newer action has taken its place.
     *
     * @param leds           LED colors, or a single color for the whole strip
     * @param baudRateToSend firmware baud rate code, or zero to keep the current rate
     * @param paced          {@code true} to apply video pacing, or {@code false} for an explicit device command
     * @return {@code true} after a successful write and flush, or {@code false} when the frame is skipped
     * @throws IOException if the frame cannot be encoded, written, or flushed
     */
    private boolean sendColorsViaUSB(Color[] leds, int baudRateToSend, boolean paced) throws IOException {
        MainSingleton main = MainSingleton.getInstance();
        OutputStream output = main.output;
        int ledCount = main.ledNumber;
        if (output == null || leds.length == 0 || ledCount <= 0 || ledCount > 0xffff
                || (leds.length != 1 && leds.length != ledCount)) {
            return false;
        }
        // Solid LED management
        if (leds.length == 1) {
            Color color = leds[0];
            leds = new Color[ledCount];
            Arrays.fill(leds, color);
            main.colorInUse = color;
            boolean toggleLed = (color.getRGB() & 0xFFFFFF) != 0;
            if (toggleLed != main.config.isToggleLed()) {
                main.config.setToggleLed(toggleLed);
            }
        }
        if (main.config.isFullFirmware()) {
            main.fireflyEffect = 100;
        } else {
            for (Enums.Effect ef : Enums.Effect.values()) {
                if (ef.getBaseI18n().equals(main.config.getEffect())) {
                    main.fireflyEffect = ef.ordinal() + 1;
                }
            }
        }
        if (!ManagerSingleton.getInstance().serialVersionOk) {
            UpgradeManager upgradeManager = new UpgradeManager();
            Boolean firmwareMatchMinRequirements = upgradeManager.firmwareMatchMinimumRequirements();
            if (firmwareMatchMinRequirements != null && firmwareMatchMinRequirements) {
                ManagerSingleton.getInstance().serialVersionOk = true;
            }
        }
        if (!ManagerSingleton.getInstance().serialVersionOk) {
            return false;
        }
        synchronized (output) {
            if (output != main.output) {
                return false;
            }
            SerialFramePacer pacer = framePacer;
            long now = paced ? frameClock.getAsLong() : 0;
            long period = paced ? TimeUnit.SECONDS.toNanos(1) / Math.max(1, GStreamerGrabber.getTargetFramerateForDevice()) : 0;
            if (paced && !pacer.isDue(now, period)) {
                return false;
            }
            SerialPort port = main.serial;
            int baud = port != null && port == uartPort ? port.getBaudRate() : 0;
            // Explicit commands bypass admission. A skipped video frame must
            // leave both the pending LDR action and the target FPS slot intact.
            if (paced && baud > 0 && !pacer.uart.accepts(now, period, baud, port)) {
                return false;
            }
            int ldrAction = main.ldrAction.getAndSet(1);
            boolean written = false;
            try {
                byte[] frame = encodeSerialFrame(leds, baudRateToSend, ldrAction);
                long writeStart = baud > 0 ? frameClock.getAsLong() : 0;
                output.write(frame);
                output.flush();
                written = true;
                if (baud > 0) pacer.uart.written(writeStart, baud, frame.length);
            } finally {
                if (!written) {
                    main.ldrAction.compareAndSet(1, ldrAction);
                }
            }
            if (paced) {
                pacer.recordSend(now, period);
            }
            return true;
        }
    }

    /**
     * Processes a firmware status line. Only the classic ESP32 and ESP8266
     * builds use an external UART bridge. Native USB and unidentified boards
     * retain ordinary FPS pacing until a UART is positively identified.
     * A Wi-Fi or Ethernet startup message resumes capture only for an active provisioning request.
     *
     * @param inputLine input string
     */
    public void handleSerialEvent(String inputLine) {
        try {
            log.debug(inputLine);
            if (inputLine.startsWith(Constants.SERIAL_BOARD)) {
                String board = inputLine.substring(Constants.SERIAL_BOARD.length()).trim();
                boolean uart = Enums.SupportedDevice.ESP8266.name().equals(board)
                        || Enums.SupportedDevice.ESP32.name().equals(board);
                uartPort = uart ? MainSingleton.getInstance().serial : null;
            }
            GuiSingleton.getInstance().deviceTableData.forEach(glowWormDevice -> {
                if (glowWormDevice.getDeviceName().equals(Constants.USB_DEVICE)) {
                    if (!MainSingleton.getInstance().config.isMqttEnable() && MainSingleton.getInstance().config.isFullFirmware()) {
                        GuiSingleton.getInstance().deviceTableData.forEach(gwDevice -> {
                            if (glowWormDevice.getMac().equals(gwDevice.getMac())) {
                                gwDevice.setLastSeen(MainSingleton.getInstance().formatter.format(new Date()));
                            }
                        });
                    }
                    glowWormDevice.setLastSeen(MainSingleton.getInstance().formatter.format(new Date()));
                    // Skipping the Setting LED loop from Glow Worm Luciferin Serial communication
                    if (!inputLine.contains(Constants.SETTING_LED_SERIAL)) {
                        if (inputLine.contains(Constants.SERIAL_VERSION)) {
                            String deviceVer = inputLine.replace(Constants.SERIAL_VERSION, "");
                            if (MainSingleton.getInstance().config.isCheckForUpdates() && Enums.SupportedDevice.ESP32_S3_CDC.name().equals(glowWormDevice.getDeviceBoard())) {
                                deviceVer = Constants.FORCE_FIRMWARE_AUTO_UPGRADE;
                            }
                            if (!deviceVer.equals(glowWormDevice.getDeviceVersion())) {
                                glowWormDevice.setMatterSupported(false);
                            }
                            glowWormDevice.setDeviceVersion(deviceVer);
                        } else if (inputLine.contains(Constants.SERIAL_LED_NUM)) {
                            glowWormDevice.setNumberOfLEDSconnected(inputLine.replace(Constants.SERIAL_LED_NUM, ""));
                        } else if (inputLine.contains(Constants.SERIAL_BOARD)) {
                            glowWormDevice.setDeviceBoard(inputLine.replace(Constants.SERIAL_BOARD, ""));
                        } else if (inputLine.startsWith(Constants.SERIAL_MATTER)) {
                            glowWormDevice.setMatterSupported(Boolean.parseBoolean(inputLine.substring(Constants.SERIAL_MATTER.length())));
                        } else if (inputLine.contains(Constants.SERIAL_MAC)) {
                            glowWormDevice.setMac(inputLine.replace(Constants.SERIAL_MAC, ""));
                        } else if (inputLine.contains(Constants.SERIAL_GPIO)) {
                            glowWormDevice.setGpio(inputLine.replace(Constants.SERIAL_GPIO, ""));
                        } else if (inputLine.contains(Constants.SERIAL_FIRMWARE)) {
                            glowWormDevice.setFirmwareType(inputLine.replace(Constants.SERIAL_FIRMWARE, ""));
                        } else if (inputLine.contains(Constants.SERIAL_MQTTTOPIC)) {
                            glowWormDevice.setMqttTopic(inputLine.replace(Constants.SERIAL_MQTTTOPIC, ""));
                        } else if (inputLine.contains(Constants.SERIAL_COLOR_MODE)) {
                            glowWormDevice.setColorMode(Enums.ColorMode.values()[Integer.parseInt(inputLine.replace(Constants.SERIAL_COLOR_MODE, "")) - 1].getI18n());
                        } else if (inputLine.contains(Constants.SERIAL_COLOR_ORDER)) {
                            glowWormDevice.setColorOrder(Enums.ColorOrder.findByValue(Integer.parseInt(inputLine.replace(Constants.SERIAL_COLOR_ORDER, ""))).name());
                        } else if (inputLine.startsWith(Constants.SERIAL_BAUDRATE) || inputLine.startsWith(BOOT_BAUD_RATE)) {
                            Enums.BaudRate rate = reportedBaudRate(inputLine);
                            if (rate != null) {
                                glowWormDevice.setBaudRate(rate.getBaudRate());
                            }
                        } else if ((!MainSingleton.getInstance().config.isFullFirmware() || !MainSingleton.getInstance().config.isMqttEnable()) && inputLine.contains(Constants.SERIAL_FRAMERATE)) {
                            MainSingleton.getInstance().FPS_GW_CONSUMER = Float.parseFloat(inputLine.replace(Constants.SERIAL_FRAMERATE, ""));
                        } else if (inputLine.contains(Constants.SERIAL_LDR)) {
                            MainSingleton.getInstance().ldrStrength = Integer.parseInt(inputLine.replace(Constants.SERIAL_LDR, ""));
                            glowWormDevice.setLdrValue(inputLine.replace(Constants.SERIAL_LDR, "") + Constants.PERCENT);
                        } else if (inputLine.contains(Constants.SERIAL_LDR_LDRPIN)) {
                            glowWormDevice.setLdrPin(inputLine.replace(Constants.SERIAL_LDR_LDRPIN, ""));
                        } else if (inputLine.contains(Constants.SERIAL_LDR_RELAYPIN)) {
                            glowWormDevice.setRelayPin(inputLine.replace(Constants.SERIAL_LDR_RELAYPIN, ""));
                        } else if (inputLine.contains(Constants.SERIAL_LDR_RELAYINV)) {
                            glowWormDevice.setRelayInvertedPin(inputLine.replace(Constants.SERIAL_LDR_RELAYINV, "").equals("1"));
                        } else if (inputLine.contains(Constants.SERIAL_LDR_SBPIN)) {
                            glowWormDevice.setSbPin(inputLine.replace(Constants.SERIAL_LDR_SBPIN, ""));
                        } else if (inputLine.contains(Constants.SERIAL_GPIO_CLOCK)) {
                            glowWormDevice.setGpioClock(inputLine.replace(Constants.SERIAL_GPIO_CLOCK, ""));
                        } else if (!MainSingleton.getInstance().getImprovActive().isEmpty()
                                && (inputLine.contains(Constants.SERIAL_IMPROV) || inputLine.contains(Constants.SERIAL_IMPROV_ETH))) {
                            MainSingleton.getInstance().improvActive = "";
                            MainSingleton.getInstance().guiManager.pipelineManager.startCapturePipeline();
                            log.info(CommonUtility.getWord(LabelKey.FIRMWARE_PROGRAM_NOTIFY_HEADER));
                            MainSingleton.getInstance().guiManager.showLocalizedNotification(CommonUtility.getWord(LabelKey.FIRMWARE_PROGRAM_NOTIFY),
                                    CommonUtility.getWord(LabelKey.FIRMWARE_PROGRAM_NOTIFY_HEADER), Constants.FIREFLY_LUCIFERIN, TrayIcon.MessageType.INFO);
                        }
                    }
                }
            });
        } catch (Exception e) {
            // We don't care about this exception, it's caused by unknown serial messages
            log.trace("Unknown serial message ignored", e);
        }
    }

    /**
     * Sends a solid color and device settings over serial, outside video pacing.
     *
     * @param r red channel value
     * @param g green channel value
     * @param b blue channel value
     */
    public void sendSerialParams(int r, int g, int b) {
        sendSerialParams(r, g, b, 0);
    }

    /**
     * Sends a solid color and device settings outside video pacing. A nonzero
     * baud rate code requests a firmware baud rate change.
     *
     * @param r              red channel value
     * @param g              green channel value
     * @param b              blue channel value
     * @param baudRateToSend firmware baud rate code, or zero to keep the current rate
     */
    public void sendSerialParams(int r, int g, int b, int baudRateToSend) {
        try {
            sendColorsViaUSB(new Color[]{new Color(r, g, b)}, baudRateToSend, false);
        } catch (IOException e) {
            log.error(e.getMessage());
        }
    }

    /**
     * Release the current serial port and clear its device entry while keeping the connection request valid for retries.
     */
    private void closeSerialPort() {
        setBaudRateScanNotice(null);
        log.debug("Closing serial connection");
        MainSingleton main = MainSingleton.getInstance();
        OutputStream output = main.output;
        main.output = null;
        uartPort = null;
        main.serialConnected = false;
        ManagerSingleton.getInstance().serialVersionOk = false;
        if (output != null) {
            try {
                output.flush();
                output.close();
            } catch (IOException e) {
                log.error(e.getMessage());
            }
        }
        if (main.serial != null) {
            main.serial.removeDataListener();
            main.serial.setDTRandRTS(false, false);
            main.serial.closePort();
            main.serial = null;
            GuiSingleton.getInstance().deviceTableData.removeIf(entry -> Constants.USB_DEVICE.equals(entry.getDeviceName()));
        }
    }

    /**
     * Check SOLID LEDs config and refresh LED strip state accordingly
     * This function works with GlowWormLuciferin Light, MQTT version does not need it
     */
    public void manageSolidLed() {
        ScheduledExecutorService scheduledExecutorService = Executors.newScheduledThreadPool(2);
        scheduledExecutorService.scheduleAtFixedRate(() -> {
            if (!MainSingleton.getInstance().RUNNING) {
                if (MainSingleton.getInstance().config.isToggleLed() && !MainSingleton.getInstance().config.isFullFirmware()) {
                    Color[] colorToUse = new Color[1];
                    if (MainSingleton.getInstance().colorInUse == null) {
                        String[] color = MainSingleton.getInstance().config.getColorChooser().split(",");
                        colorToUse[0] = new Color(Integer.parseInt(color[0]), Integer.parseInt(color[1]), Integer.parseInt(color[2]));
                        MainSingleton.getInstance().config.setBrightness(Integer.parseInt(color[3]));
                    } else {
                        colorToUse[0] = MainSingleton.getInstance().colorInUse;
                    }
                    try {
                        if (MainSingleton.getInstance().serial != null && MainSingleton.getInstance().serial.isOpen()) {
                            sendColorsViaUSB(colorToUse);
                        }
                    } catch (IOException e) {
                        log.error(e.getMessage());
                    }
                }
            }
        }, 2, 100, TimeUnit.MILLISECONDS);
    }

    /**
     * Tracks the target cadence separately from actual USB write times. A producer
     * running at 75 FPS, for example, cannot hit every 60 FPS deadline exactly.
     * Advancing the scheduled time preserves the average rate without holding a frame.
     */
    private static final class SerialFramePacer {
        private final UartBudget uart = new UartBudget();
        private long periodNanos;
        private long nextDeadline;
        private long lastSend;

        /**
         * Allows small variations in capture time. The minimum spacing prevents a
         * late frame and the next early frame from being sent back to back.
         *
         * @param now    current monotonic time in nanoseconds
         * @param period requested time between frames in nanoseconds
         * @return whether the current frame can be sent immediately
         */
        boolean isDue(long now, long period) {
            if (period != periodNanos) return true;
            long tolerance = Math.min(TimeUnit.MILLISECONDS.toNanos(3), period / 4);
            return nextDeadline - now <= tolerance && now - lastSend >= period / 2;
        }

        /**
         * Advances the schedule only after a successful write. Start a new cadence
         * on the first frame, on a rate change, or after missing a whole period.
         * Subtraction keeps comparisons valid across a nanoTime wrap.
         *
         * @param now    time sampled before encoding the frame, in nanoseconds
         * @param period requested time between frames in nanoseconds
         */
        void recordSend(long now, long period) {
            boolean restart = period != periodNanos || now - nextDeadline >= period;
            nextDeadline = (restart ? now : nextDeadline) + period;
            lastSend = now;
            periodNanos = period;
        }
    }

    /**
     * Return the list of connected serial devices, available or not
     *
     * @return available devices
     */
    public Map<String, Boolean> getAvailableDevices() {
        Map<String, Boolean> availableDevice = new HashMap<>();
        SerialPort[] ports = SerialPort.getCommPorts();
        for (SerialPort port : ports) {
            availableDevice.put(port.getSystemPortName(), true);
        }
        return availableDevice;
    }

    /**
     * Close serial communication and remove all attached listeners
     */
    public void closeSerial() {
        synchronized (CONNECTION_LOCK) {
            connectionRequest++;
            closeSerialPort();
        }
    }

    /**
     * Estimates when the USB-to-UART bridge can start the next frame. The
     * driver's output queue may already be empty while bytes are still on
     * the wire. Keep only a deadline, never a copy of the pending colors.
     * Access is serialized by the same output lock as the frame pacer.
     */
    private static final class UartBudget {
        private static final long MAX_QUEUE_NANOS = TimeUnit.MILLISECONDS.toNanos(10);
        private int baud;
        private long freeAt;
        private long lastCandidate;

        /**
         * Computes the transmission time for 8N1, including the start and stop bits.
         *
         * @param bytes positive number of encoded or queued bytes
         * @param rate  active baud rate, strictly positive
         * @return time in nanoseconds, rounded up
         */
        private static long duration(int bytes, int rate) {
            return Math.ceilDiv(TimeUnit.SECONDS.toNanos(10L * bytes), rate);
        }

        /**
         * Allows a short overlap to keep the line busy when the capture period
         * does not divide the transmission time evenly. If another capture is
         * likely before this one could start, leave the slot for fresher colors.
         * Use the slower of the target and observed rates so an early capture
         * does not shrink the window below one target period. The 10 ms ceiling
         * applies only to the estimated wait before starting transmission.
         *
         * @param now    monotonic time of this eligible video frame
         * @param period target time between video frames in nanoseconds
         * @param rate   active port rate in bits per second
         * @param port   active UART, whose driver may also report pending bytes
         * @return whether the frame can be submitted without waiting in Firefly
         */
        boolean accepts(long now, long period, int rate, SerialPort port) {
            long window = MAX_QUEUE_NANOS;
            if (rate == baud) window = Math.min(window, Math.max(period, now - lastCandidate));
            lastCandidate = now;
            long remaining = rate == baud ? freeAt - now : 0;
            // Avoid a native driver call if the wire alone is already too busy.
            if (remaining >= window) return false;
            // Both estimates can describe the same bytes. Adding them would
            // throttle healthy ports. A missing driver count leaves the estimate intact.
            int queued = port.bytesAwaitingWrite();
            if (queued > 0) {
                long driverWait = duration(queued, rate);
                if (driverWait >= window) return false;
                remaining = Math.max(remaining, driverWait);
            }
            baud = rate;
            freeAt = now + Math.max(0, remaining);
            return true;
        }

        /**
         * Accounts for the actual encoded size after a successful write,
         * including explicit commands. Time spent in the write counts toward
         * transmission, so a blocking driver does not incur a second delay.
         *
         * @param start monotonic time immediately before writing
         * @param rate  baud rate used for this write
         * @param bytes complete encoded frame length including settings and RLE map
         */
        void written(long start, int rate, int bytes) {
            // An unpaced command can be the first write at this baud rate.
            if (baud != rate) lastCandidate = start;
            if (baud != rate || freeAt - start < 0) freeAt = start;
            baud = rate;
            freeAt += duration(bytes, rate);
        }
    }

    /**
     * A baud rate correction saved to the active profile and shown in the desktop and web interfaces.
     *
     * @param profile      active profile identifier
     * @param port         system name of the serial port
     * @param previousRate baud rate previously stored in the profile
     * @param detectedRate baud rate reported by the device and saved to the profile
     * @param message      localized explanation of the correction
     */
    public record BaudRateAdjustment(String profile, String port, String previousRate, String detectedRate,
                                     String message) {
    }

    /**
     * Listen for firmware status while trying the baud rates supported by Luciferin.
     */
    private final class BaudRateProbe implements Runnable {
        private final SerialPort serial;
        private final long request;
        private final String profile;
        private final String configuredRate;
        private final Enums.BaudRate fallback;
        private final Iterator<Enums.BaudRate> rates;
        private final StringBuilder pending = new StringBuilder();
        private final Deque<String> statusLines = new ArrayDeque<>();
        private boolean tryingConfiguredRate;
        private long deadline;

        /**
         * Capture the active profile and build the list of rates to try, starting with the saved rate when supported.
         *
         * @param serial  open port to probe
         * @param request identifier of the connection that owns the probe
         */
        private BaudRateProbe(SerialPort serial, long request) {
            this.serial = serial;
            this.request = request;
            MainSingleton main = MainSingleton.getInstance();
            var config = main.config;
            profile = main.profileArg;
            configuredRate = config.getBaudRate();
            Enums.BaudRate preferred = config.isFullFirmware() ? Enums.BaudRate.BAUD_RATE_115200 : Enums.BaudRate.BAUD_RATE_500000;
            Enums.BaudRate saved = Enums.BaudRate.findByExtendedVal(configuredRate);
            tryingConfiguredRate = saved != null;
            fallback = saved == null ? preferred : saved;
            Set<Enums.BaudRate> candidates = new LinkedHashSet<>(List.of(fallback, preferred));
            candidates.add(config.isFullFirmware() ? Enums.BaudRate.BAUD_RATE_500000 : Enums.BaudRate.BAUD_RATE_115200);
            candidates.addAll(List.of(Enums.BaudRate.values()));
            rates = candidates.iterator();
        }

        /**
         * Log and try each candidate until the driver accepts one, or restore the fallback rate when the list is exhausted.
         */
        private void tryNextRate() {
            pending.setLength(0);
            statusLines.clear();
            while (rates.hasNext()) {
                if (!tryingConfiguredRate && baudRateScanNotice == null) {
                    log.info("Scanning for the device baud rate on {}", serial.getSystemPortName());
                    setBaudRateScanNotice(CommonUtility.getWord(LabelKey.BAUDRATE_SCAN_MESSAGE).replace("{0}", serial.getSystemPortName()));
                }
                tryingConfiguredRate = false;
                int rate = Integer.parseInt(rates.next().getBaudRate());
                log.info("Trying {} baud on {}", rate, serial.getSystemPortName());
                serial.flushIOBuffers();
                if (serial.setComPortParameters(rate, 8, 1, SerialPort.NO_PARITY)) {
                    deadline = System.nanoTime() + BAUD_RATE_PROBE_NANOS;
                    CONNECTION_EXECUTOR.schedule(this, 50, TimeUnit.MILLISECONDS);
                    return;
                }
            }
            setBaudRateScanNotice(null);
            if (serial.setBaudRate(Integer.parseInt(fallback.getBaudRate()))) {
                log.warn("Could not detect baud rate on {}. Using configured rate {}", serial.getSystemPortName(), fallback.getBaudRate());
                finishSerialConnection(serial, request, List.of(), pending, this);
            } else {
                retrySerialConnection(request, "", "");
            }
        }

        /**
         * Poll only while this connection request is current and retry the connection if polling fails.
         */
        @Override
        public void run() {
            synchronized (CONNECTION_LOCK) {
                if (request != connectionRequest) {
                    return;
                }
                try {
                    poll();
                } catch (RuntimeException e) {
                    log.error("Could not detect baud rate on {}", serial.getSystemPortName(), e);
                    retrySerialConnection(request, "", "");
                }
            }
        }

        /**
         * Check for a firmware report and advance to the next baud rate when the current attempt times out.
         */
        private void poll() {
            if (serial.bytesAvailable() < 0) {
                retrySerialConnection(request, "", "");
                return;
            }
            Enums.BaudRate detected = null;
            for (String line : readSerialLines(serial, pending)) {
                if (statusLines.size() == 32) {
                    statusLines.removeFirst();
                }
                statusLines.addLast(line);
                Enums.BaudRate reported = reportedBaudRate(line);
                if (reported != null) {
                    detected = reported;
                }
            }
            if (detected != null) {
                setBaudRateScanNotice(null);
                applyDetectedRate(detected);
                finishSerialConnection(serial, request, List.copyOf(statusLines), pending, null);
            } else if (System.nanoTime() >= deadline) {
                tryNextRate();
            } else {
                CONNECTION_EXECUTOR.schedule(this, 50, TimeUnit.MILLISECONDS);
            }
        }

        /**
         * Apply the reported rate to the port. Record any saved profile correction for the
         * web interface and notify the desktop only when a graphical session is active.
         *
         * @param detected supported baud rate reported by the firmware
         */
        private void applyDetectedRate(Enums.BaudRate detected) {
            int workingRate = serial.getBaudRate();
            String detectedRate = detected.getBaudRate();
            int reportedRate = Integer.parseInt(detectedRate);
            String port = serial.getSystemPortName();
            if (reportedRate != workingRate) {
                log.info("Applying detected rate of {} baud on {}", reportedRate, port);
                if (!serial.setBaudRate(reportedRate)) {
                    serial.setBaudRate(workingRate);
                    log.warn("Could not apply reported rate {} on {}", reportedRate, port);
                }
            }
            if (Objects.equals(configuredRate, detectedRate)) {
                return;
            }
            try {
                if (!new StorageManager().writeDetectedBaudRate(profile, port, configuredRate, detectedRate)) {
                    return;
                }
                String message = CommonUtility.getWord(LabelKey.BAUDRATE_MISMATCH_MESSAGE)
                        .replace("{0}", port).replace("{1}", Objects.toString(configuredRate, Constants.DASH)).replace("{2}", detectedRate);
                BaudRateAdjustment adjustment = new BaudRateAdjustment(profile, port, configuredRate, detectedRate, message);
                baudRateAdjustment = adjustment;
                log.warn("Baud rate mismatch on {}: updated the profile from {} to {} baud", port, configuredRate, detectedRate);
                GuiManager gui = MainSingleton.getInstance().guiManager;
                if (gui != null && !MainSingleton.getInstance().isHeadlessMode()) {
                    Platform.runLater(() -> gui.showSerialBaudRateAdjustment(adjustment));
                }
            } catch (IOException e) {
                log.error("Could not save detected baud rate {} on {}", detectedRate, port, e);
            }
        }
    }

}
