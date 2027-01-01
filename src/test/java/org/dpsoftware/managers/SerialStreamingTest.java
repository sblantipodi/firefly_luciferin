/*
  SerialStreamingTest.java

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
import javafx.collections.FXCollections;
import org.dpsoftware.LEDCoordinate;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.config.Configuration;
import org.dpsoftware.config.Constants;
import org.dpsoftware.config.Enums;
import org.dpsoftware.gui.GuiManager;
import org.dpsoftware.gui.GuiSingleton;
import org.dpsoftware.gui.elements.GlowWormDevice;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.awt.*;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SerialStreamingTest {
    private final MainSingleton main = MainSingleton.getInstance();
    private final ManagerSingleton manager = ManagerSingleton.getInstance();
    private long nowNanos;
    private final SerialManager serial = new SerialManager(() -> nowNanos);
    private Configuration savedConfig;
    private SerialPort savedPort;
    private OutputStream savedOutput;
    private int savedCount;
    private int savedAction;
    private boolean savedVersion;
    private int savedEffect;
    private Color savedColor;

    private static void assertLegacyFrame(Color[] expected, byte[] frame) {
        assertArrayEquals(new byte[]{'D', 'P', 's', 'o', 'f', 't'}, Arrays.copyOf(frame, 6));
        assertEquals(expected.length, Byte.toUnsignedInt(frame[6]) * 256 + Byte.toUnsignedInt(frame[7]));
        int checksum = 0x55;
        for (int i = 6; i < Constants.SERIAL_PARAMS; i++) {
            checksum ^= Byte.toUnsignedInt(frame[i]);
        }
        assertEquals(0, checksum);
        assertEquals(1, frame[26]);
        int mapSize = Byte.toUnsignedInt(frame[27]);
        assertTrue(mapSize > 0 && mapSize <= Constants.MAX_RLE_ENTRIES);
        int rgb = 28 + 2 * mapSize;
        int pixel = 0;
        for (int i = 28; i < 28 + 2 * mapSize; i += 2) {
            for (int leader = 0; leader < Byte.toUnsignedInt(frame[i]); leader++) {
                int color = Byte.toUnsignedInt(frame[rgb++]) << 16
                        | Byte.toUnsignedInt(frame[rgb++]) << 8 | Byte.toUnsignedInt(frame[rgb++]);
                for (int repeat = 0; repeat < Byte.toUnsignedInt(frame[i + 1]); repeat++) {
                    assertEquals(expected[pixel++].getRGB() & 0xFFFFFF, color);
                }
            }
        }
        assertEquals(expected.length, pixel);
        assertEquals(frame.length, rgb);
    }

    @BeforeEach
    void setUp() {
        savedConfig = main.config;
        savedPort = main.serial;
        main.serial = null;
        savedOutput = main.output;
        savedCount = main.ledNumber;
        savedAction = main.ldrAction.getAndSet(1);
        savedVersion = manager.serialVersionOk;
        savedEffect = main.fireflyEffect;
        savedColor = main.colorInUse;
        main.config = new Configuration();
        main.config.setFullFirmware(true);
        main.config.setUseLosslessCompression(true);
        main.config.setWirelessStream(false);
        main.config.setSmoothingType(Enums.Smoothing.DISABLED.getBaseI18n());
        main.config.setDesiredFramerate(Enums.Framerate.UNLOCKED.getBaseI18n());
        main.ledNumber = 500;
        manager.serialVersionOk = true;
        SerialManager.resetSerialPacing();
    }

    @AfterEach
    void restore() {
        main.config = savedConfig;
        main.serial = savedPort;
        main.output = savedOutput;
        main.ledNumber = savedCount;
        main.ldrAction.set(savedAction);
        SerialManager.resetSerialPacing();
        manager.serialVersionOk = savedVersion;
        main.fireflyEffect = savedEffect;
        main.colorInUse = savedColor;
    }

    /**
     * Checks that an Ethernet startup resumes capture once for a pending provisioning request.
     */
    @Test
    void ethernetStartupCompletesOnlyActiveProvisioning() {
        var gui = GuiSingleton.getInstance();
        var devices = gui.deviceTableData;
        var previousGui = main.guiManager;
        var previousFormatter = main.formatter;
        var previousDevice = main.improvActive;
        try {
            var usb = new GlowWormDevice();
            usb.setDeviceName(Constants.USB_DEVICE);
            gui.deviceTableData = FXCollections.observableArrayList(usb);
            main.formatter = new SimpleDateFormat(Constants.DATE_FORMAT);
            main.guiManager = mock(GuiManager.class);
            main.guiManager.pipelineManager = mock(PipelineManager.class);
            main.improvActive = "Glow Worm";
            serial.handleSerialEvent(Constants.SERIAL_IMPROV_ETH);
            assertTrue(main.improvActive.isEmpty());
            serial.handleSerialEvent(Constants.SERIAL_IMPROV_ETH);
            verify(main.guiManager.pipelineManager, times(1)).startCapturePipeline();
        } finally {
            gui.deviceTableData = devices;
            main.guiManager = previousGui;
            main.formatter = previousFormatter;
            main.improvActive = previousDevice;
        }
    }

    @Test
    void limitsTheMapBeforeNarrowingTheEntryCountToAByte() throws IOException {
        for (int groups : new int[]{250, 251, 256}) {
            Color[] pixels = new Color[500];
            int position = 0;
            int[] sizes = {1, 2, 1, 3};
            for (int group = 0; group < groups; group++) {
                int end = group == groups - 1 ? pixels.length : position + sizes[group % sizes.length];
                Arrays.fill(pixels, position, end, new Color(group + 1));
                position = end;
            }
            byte[] frame = SerialManager.encodeSerialFrame(pixels, 0, 1);
            assertEquals(groups == 250 ? 250 : 2, Byte.toUnsignedInt(frame[27]));
            assertLegacyFrame(pixels, frame);
        }
    }

    @Test
    void invalidStaticMapFallsBackForEveryStripLengthFrom300To500() throws IOException {
        main.config.setUseLosslessCompression(false);
        main.config.setDefaultLedMatrix("test");
        var matrix = new LinkedHashMap<Integer, LEDCoordinate>();
        for (int led = 0; led < 500; led++) {
            var coordinate = new LEDCoordinate();
            coordinate.setGroupedLed(led != 0);
            matrix.put(led + 1, coordinate);
        }
        main.config.setLedMatrix(Map.of("test", matrix));
        Color[] pixels = new Color[500];
        Arrays.setAll(pixels, Color::new);
        for (int leds = 300; leds <= 500; leds++) {
            Color[] strip = Arrays.copyOf(pixels, leds);
            byte[] frame = SerialManager.encodeSerialFrame(strip, 0, 1);
            assertEquals(2, Byte.toUnsignedInt(frame[27]));
            assertLegacyFrame(strip, frame);
        }
    }

    @ParameterizedTest
    @CsvSource({"300,false", "300,true", "500,false", "500,true"})
    void keepsStaticGroupsCompactAcrossEveryStripOffset(int count, boolean clockwise) throws IOException {
        main.config.setUseLosslessCompression(false);
        main.config.setOrientation((clockwise ? Enums.Orientation.CLOCKWISE : Enums.Orientation.ANTICLOCKWISE).getBaseI18n());
        main.config.setDefaultLedMatrix("test");
        var matrix = new LinkedHashMap<Integer, LEDCoordinate>();
        Color[] capture = new Color[count];
        for (int i = 0; i < count; ++i) {
            LEDCoordinate led = new LEDCoordinate();
            led.setGroupedLed(i % 5 != 0);
            matrix.put(i + 1, led);
            capture[i] = new Color(i / 5);
        }
        main.config.setLedMatrix(Map.of("test", matrix));
        Color[] strip = new Color[count];
        for (int offset = 0; offset < count; ++offset) {
            main.config.setLedStartOffset(offset);
            for (int i = 0; i < count; ++i) {
                int source = (i + offset) % count;
                strip[i] = capture[clockwise ? count - 1 - source : source];
            }
            byte[] frame = SerialManager.encodeSerialFrame(strip, 0, 1);
            assertLegacyFrame(strip, frame);
            // A cut inside a group adds two map entries and one RGB triplet.
            assertEquals(30 + 3 * (count / 5) + (offset % 5 == 0 ? 0 : 7), frame.length);
        }
        matrix.forEach((key, led) -> assertEquals((key - 1) % 5 != 0, led.isGroupedLed()));
    }

    @ParameterizedTest
    @CsvSource({"40,30", "75,60", "144,60", "144,120", "165,120", "60,60", "120,60", "30,60", "540,540"})
    void preservesAverageCadenceWithoutReplayingFrames(int inputFps, int targetFps) throws IOException {
        main.config.setDesiredFramerate(Integer.toString(targetFps));
        main.ledNumber = 2;
        main.output = OutputStream.nullOutputStream();
        Color[] pixels = {Color.RED, Color.BLUE};
        int sent = 0;
        long last = 0;
        for (int i = 0; i < 10 * inputFps; ++i) {
            nowNanos = TimeUnit.SECONDS.toNanos(i) / inputFps;
            if (serial.sendColorsViaUSB(pixels)) {
                if (sent > 0) assertTrue(nowNanos - last >= TimeUnit.SECONDS.toNanos(1) / targetFps / 2);
                last = nowNanos;
                ++sent;
            }
        }
        assertEquals(10 * Math.min(inputFps, targetFps), sent);
    }

    @ParameterizedTest
    @CsvSource({"300,1", "300,5", "500,1", "500,5"})
    void writesOnlyCurrentColorsAtTheTargetRate(int count, int groupSize) throws IOException {
        main.ledNumber = count;
        main.config.setDesiredFramerate("60");
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        main.output = output;
        int sent = 0;
        for (int i = 0; i < 75; ++i) {
            nowNanos = TimeUnit.SECONDS.toNanos(i) / 75;
            Color[] pixels = new Color[count];
            int base = i << 16;
            Arrays.setAll(pixels, led -> new Color(base + led / groupSize));
            output.reset();
            if (serial.sendColorsViaUSB(pixels)) {
                assertLegacyFrame(pixels, output.toByteArray());
                assertEquals(groupSize == 1 ? 32 + 3 * count : 30 + 3 * count / groupSize, output.size());
                ++sent;
            } else {
                assertEquals(0, output.size());
            }
        }
        assertEquals(60, sent);
    }

    @Test
    void handlesBackpressureWithoutConsumingTheLdrActionOrBlockingCommands() throws IOException {
        SerialPort port = uart(1_500_000);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        main.output = output;
        assertTrue(sendAtMillis(0));
        output.reset();
        main.ldrAction.set(2);
        when(port.bytesAwaitingWrite()).thenReturn(1_500); // 10 ms of queued 8N1 data
        assertFalse(sendAtMillis(20));
        assertEquals(2, main.ldrAction.get());
        assertEquals(0, output.size());
        serial.sendSerialParams(0, 0, 0, 6);
        assertEquals(6, output.toByteArray()[10]);
        assertEquals(2, output.toByteArray()[17]);
        when(port.bytesAwaitingWrite()).thenReturn(0);
        assertTrue(sendAtMillis(40));
    }

    private SerialPort uart(int rate) {
        main.serial = mock(SerialPort.class);
        when(main.serial.getBaudRate()).thenReturn(rate);
        serial.handleSerialEvent("board:ESP32");
        return main.serial;
    }

    @ParameterizedTest
    @CsvSource({"300,1,120", "300,1,240", "500,1,60", "500,1,120", "300,5,540", "500,5,240", "500,5,540"})
    void fitsTheEncodedBytesToTheUartWithoutHalvingTheFrameRate(int count, int group, int fps) throws IOException {
        int baud = 1_500_000;
        SerialPort port = uart(baud);
        // Some drivers report zero even while the bridge is transmitting.
        when(port.bytesAwaitingWrite()).thenReturn(0);
        main.ledNumber = count;
        main.config.setDesiredFramerate(Integer.toString(fps));
        var output = new ByteArrayOutputStream();
        main.output = output;
        Color[] pixels = new Color[count];
        long second = TimeUnit.SECONDS.toNanos(1);
        int bytes = group == 1 ? 32 + 3 * count : 30 + 3 * count / group;
        long transmission = Math.ceilDiv(10L * bytes * second, baud);
        long freeAt = 0;
        int sent = 0;
        for (int i = 0; i < fps; ++i) {
            nowNanos = second * i / fps;
            int base = i * 1024;
            Arrays.setAll(pixels, led -> new Color(base + led / group));
            output.reset();
            if (serial.sendColorsViaUSB(pixels)) {
                assertEquals(bytes, output.size());
                assertLegacyFrame(pixels, output.toByteArray());
                assertTrue(freeAt - nowNanos <= Math.min(TimeUnit.MILLISECONDS.toNanos(10), second / fps + 1));
                freeAt = Math.max(freeAt, nowNanos) + transmission;
                ++sent;
            } else {
                assertEquals(0, output.size());
            }
        }
        assertEquals(Math.min(fps, Math.ceilDiv(second, transmission)), sent);
    }

    @Test
    void respectsChangingCompressionAndBaudAcrossClockWrap() throws IOException {
        SerialPort port = uart(500_000);
        when(port.bytesAwaitingWrite()).thenReturn(-1);
        serial.handleSerialEvent("board:ESP8266");
        main.output = OutputStream.nullOutputStream();
        Color[] large = new Color[500];
        Arrays.setAll(large, Color::new);
        Color[] small = {Color.BLUE};
        nowNanos = Long.MAX_VALUE - TimeUnit.MILLISECONDS.toNanos(4);
        assertTrue(serial.sendColorsViaUSB(large)); // 30.64 ms at 500,000 baud
        nowNanos += TimeUnit.MILLISECONDS.toNanos(8);
        assertFalse(serial.sendColorsViaUSB(small));
        nowNanos += TimeUnit.MILLISECONDS.toNanos(8);
        assertFalse(serial.sendColorsViaUSB(small));
        nowNanos += TimeUnit.MILLISECONDS.toNanos(8);
        assertTrue(serial.sendColorsViaUSB(small));
        nowNanos += TimeUnit.MILLISECONDS.toNanos(8);
        assertTrue(serial.sendColorsViaUSB(large));
        // A newly detected rate invalidates the old estimate. Small frames
        // at the new speed must not inherit the previous full-strip cost.
        when(port.getBaudRate()).thenReturn(1_500_000);
        for (int i = 0; i < 10; ++i) {
            nowNanos += TimeUnit.MILLISECONDS.toNanos(2);
            assertTrue(serial.sendColorsViaUSB(small));
        }
    }

    @Test
    void neverCountsTheSameBytesTwiceOrChargesTimeSpentInWriteAgain() throws IOException {
        SerialPort port = uart(1_500_000);
        main.output = new ByteArrayOutputStream() {
            @Override
            public void write(byte[] bytes) {
                nowNanos += TimeUnit.MILLISECONDS.toNanos(6);
            }
        };
        Color[] large = new Color[500];
        Arrays.setAll(large, Color::new);
        assertTrue(serial.sendColorsViaUSB(large));
        // At t=6 ms the model and driver both report the same 632 remaining
        // bytes. They will drain before the next capture at t=12 ms.
        when(port.bytesAwaitingWrite()).thenReturn(632);
        assertTrue(serial.sendColorsViaUSB(new Color[]{Color.BLUE}));
        when(port.bytesAwaitingWrite()).thenReturn(0);
        assertTrue(serial.sendColorsViaUSB(large));
    }

    @Test
    void anUnpacedCommandStillOccupiesTheWireAndReconnectClearsTheEstimate() throws IOException {
        uart(500_000);
        main.output = OutputStream.nullOutputStream();
        main.config.setUseLosslessCompression(false);
        serial.sendSerialParams(1, 2, 3);
        assertFalse(sendAtMillis(8));
        SerialManager.resetSerialPacing();
        assertTrue(sendAtMillis(8));
        assertFalse(sendAtMillis(16));
        main.serial = mock(SerialPort.class);
        when(main.serial.getBaudRate()).thenReturn(115_200);
        main.output = OutputStream.nullOutputStream();
        SerialManager.resetSerialPacing();
        assertTrue(sendAtMillis(18));
        assertTrue(sendAtMillis(20));
        verify(main.serial, never()).bytesAwaitingWrite();
    }

    @Test
    void preservesNativeUsbThroughputEvenWithALowNominalBaudRate() throws IOException {
        main.serial = mock(SerialPort.class);
        when(main.serial.getBaudRate()).thenReturn(115_200);
        when(main.serial.bytesAwaitingWrite()).thenReturn(4_096);
        main.output = OutputStream.nullOutputStream();
        Color[] pixels = new Color[500];
        Arrays.setAll(pixels, Color::new);
        for (String board : new String[]{"UNKNOWN", "ESP32_S3", "ESP32_S2", "ESP32_C3", "ESP32_C6", "ESP32_S3_CDC"}) {
            serial.handleSerialEvent("board:" + board);
            nowNanos += TimeUnit.MILLISECONDS.toNanos(2);
            assertTrue(serial.sendColorsViaUSB(pixels));
        }
        verify(main.serial, never()).bytesAwaitingWrite();
    }

    @Test
    void absorbsSmallJitterAndRestartsAfterAStallWithoutBursts() throws IOException {
        main.config.setDesiredFramerate("50"); // 20 ms per frame, 3 ms early tolerance
        main.output = OutputStream.nullOutputStream();
        assertTrue(sendAtMillis(0));
        assertFalse(sendAtMillis(16));
        assertTrue(sendAtMillis(17));
        assertFalse(sendAtMillis(36));
        assertTrue(sendAtMillis(37));
        assertTrue(sendAtMillis(79)); // Just before the next deadline at 80 ms.
        assertFalse(sendAtMillis(80));
        assertTrue(sendAtMillis(90));
        assertTrue(sendAtMillis(100));
        assertTrue(sendAtMillis(1_000));
        assertFalse(sendAtMillis(1_001));
        assertFalse(sendAtMillis(1_016));
        assertTrue(sendAtMillis(1_017));
    }

    @Test
    void handlesClockWrapAndSwitchesToTheSmoothingRateImmediately() throws IOException {
        main.output = OutputStream.nullOutputStream();
        main.config.setDesiredFramerate("30");
        nowNanos = Long.MAX_VALUE - TimeUnit.MILLISECONDS.toNanos(1);
        Color[] pixels = {Color.RED};
        assertTrue(serial.sendColorsViaUSB(pixels));
        nowNanos += TimeUnit.MILLISECONDS.toNanos(9);
        assertFalse(serial.sendColorsViaUSB(pixels));
        main.config.setSmoothingType(Enums.Smoothing.SMOOTHING_LVL_3.getBaseI18n());
        main.config.setSmoothingTargetFramerate(120);
        assertTrue(serial.sendColorsViaUSB(pixels));
        assertFalse(serial.sendColorsViaUSB(pixels));
        nowNanos += TimeUnit.MILLISECONDS.toNanos(8);
        assertTrue(serial.sendColorsViaUSB(pixels));
    }

    @Test
    void resettingDuringAWriteKeepsTheNextCaptureEligible() throws IOException {
        main.output = new ByteArrayOutputStream() {
            @Override
            public void flush() {
                SerialManager.resetSerialPacing();
            }
        };
        assertTrue(sendAtMillis(0));
        main.output = OutputStream.nullOutputStream();
        assertTrue(sendAtMillis(0));
        assertFalse(new SerialManager(() -> nowNanos).sendColorsViaUSB(new Color[]{Color.BLUE}));
    }

    private boolean sendAtMillis(long millis) throws IOException {
        nowNanos = TimeUnit.MILLISECONDS.toNanos(millis);
        return serial.sendColorsViaUSB(new Color[]{Color.RED});
    }

    @Test
    void firstUnlockedFrameAndExplicitCommandAreWritten() throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        main.output = output;
        assertTrue(serial.sendColorsViaUSB(new Color[]{Color.RED}));
        assertTrue(output.size() > Constants.SERIAL_PARAMS);

        output.reset();
        main.ldrAction.set(2);
        assertFalse(serial.sendColorsViaUSB(new Color[]{Color.RED}));
        assertEquals(0, output.size());
        assertEquals(2, main.ldrAction.get());
        serial.sendSerialParams(0, 0, 0);
        assertEquals(2, output.toByteArray()[17]);
        assertEquals(1, main.ldrAction.get());
        assertFalse(serial.sendColorsViaUSB(new Color[]{Color.RED}));
        nowNanos += TimeUnit.SECONDS.toNanos(1) / Integer.parseInt(Constants.FRAMERATE_CAP);
        assertTrue(serial.sendColorsViaUSB(new Color[]{Color.RED}));
    }

    @Test
    void failedWriteRetainsPendingLdrActionAndSendSlot() throws IOException {
        uart(115_200);
        main.ldrAction.set(3);
        main.output = new OutputStream() {
            @Override
            public void write(int value) throws IOException {
                throw new IOException("test");
            }
        };
        assertThrows(IOException.class, () -> serial.sendColorsViaUSB(new Color[]{Color.RED}));
        assertEquals(3, main.ldrAction.get());
        ByteArrayOutputStream retry = new ByteArrayOutputStream();
        main.output = retry;
        assertTrue(sendAtMillis(0));
        assertEquals(3, retry.toByteArray()[17]);
    }
}
