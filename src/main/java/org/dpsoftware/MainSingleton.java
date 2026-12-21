/*
  MainSingleton.java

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

import com.fazecast.jSerialComm.SerialPort;
import javafx.application.HostServices;
import jdk.incubator.vector.VectorSpecies;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.dpsoftware.config.Configuration;
import org.dpsoftware.config.Constants;
import org.dpsoftware.grabber.ColorFloat;
import org.dpsoftware.gui.GuiManager;

import java.awt.*;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ResourceBundle;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Main singleton used to share common data
 */
@Getter
@Setter
@NoArgsConstructor
public class MainSingleton {

    @Getter
    private final static MainSingleton instance;

    static {
        instance = new MainSingleton();
    }

    // Who am I supposed to be? Used to manage multiple instances of Luciferin running at the same time
    public int whoAmI = 1;
    public boolean spawnInstances = true; // set this to false to avoid spawning new instances on multi monitor setup
    // Calculate Screen Capture Framerate and how fast your microcontroller can consume it
    public float FPS_CONSUMER_COUNTER;
    public float FPS_PRODUCER_COUNTER;
    public float FPS_CONSUMER = 0;
    public float FPS_PRODUCER = 0;
    public float FPS_GW_CONSUMER = 0;
    public SimpleDateFormat formatter;
    public volatile SerialPort serial;
    public volatile OutputStream output;
    public boolean serialConnected = false;
    // LED strip, monitor and microcontroller config
    public volatile Configuration config;
    // Start and Stop threads
    public volatile boolean RUNNING = false;
    @Getter(AccessLevel.NONE)
    private final Object frameQueueLock = new Object();
    // One pending frame; producers replace obsolete output via offerLatestFrame.
    public BlockingQueue<LedFrame> sharedQueue;
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private LedFrame latestFrame;
    // Number of LEDs on the strip
    public int ledNumber;
    public int ledNumHighLowCount;
    public int ledNumHighLowCountSecondPart;
    public GuiManager guiManager;
    public volatile boolean communicationError = false;
    public Color colorInUse;
    public int gpio = 255; // 255 means not set, firmware discards this value
    public int colorOrder = 0; // 1 means GRB, 2 RGB, 3 BGR
    /**
     * Pending serial LDR action. Values are 1 for no action, 2 for calibrate, 3 for reset, and 4 for save.
     */
    public final AtomicInteger ldrAction = new AtomicInteger(1);
    public int fireflyEffect = 0;
    public int relayPin = -1;
    public Boolean relayInv = true;
    public int sbPin = -1;
    public int ldrPin = -1;
    public int gpioClockPin = 255;
    public boolean nightMode = false;
    public String version = "";
    public ResourceBundle bundle;
    public String profileArg;
    public HostServices hostServices;
    // Updated after mDNS registration and hostname conflict negotiation.
    public volatile String webInterfaceUrl = Constants.HTTP + "localhost:" + Constants.CONFIG_SERVER_DEFAULT_PORT + "/";
    public boolean closeOtherInstaces = false;
    public int wifiStrength = 0;
    public int ldrStrength = 0;
    public boolean restartOnly = false;
    public boolean exitTriggered = false;
    public int supportedSpeciesLengthSimd = 0;
    public VectorSpecies<Integer> SPECIES;
    public boolean initialized = false;
    public volatile boolean waitingWaylandToken = false;
    public boolean cpuLatencyBenchRunning = false;
    public int cpuLatencyBench = 0;
    public boolean restartNeeded = false;
    public String improvActive = "";
    public boolean hdrActive;
    public boolean headlessMode = false;

    /**
     * Publishes an already quantized frame, including audio effects.
     *
     * @param colors primary strip colors transferred to the queue
     */
    public void offerLatestFrame(Color[] colors) {
        offerLatestFrame(colors, null);
    }

    /**
     * Publishes precomputed colors, including frames assembled from multiple monitors.
     *
     * @param colors          primary strip colors transferred to the queue
     * @param satelliteSource matching floating-point samples, or null for 8-bit output only
     */
    public void offerLatestFrame(Color[] colors, ColorFloat[] satelliteSource) {
        offerLatestFrame(new LedFrame(colors, satelliteSource));
    }

    /**
     * Replaces pending output and the Wayland replay source in one operation across producers.
     *
     * @param frame newest frame to publish
     */
    public void offerLatestFrame(LedFrame frame) {
        synchronized (frameQueueLock) {
            latestFrame = frame;
            while (!sharedQueue.offer(latestFrame)) {
                sharedQueue.poll();
            }
        }
    }

    /**
     * Replays the latest capture on Wayland only when no newer output is pending.
     * Refreshes the 8-bit colors after a live dithering change when the source samples are available.
     *
     * @return true if the replay was queued
     */
    public boolean offerKeepaliveFrame() {
        synchronized (frameQueueLock) {
            if (latestFrame == null || !sharedQueue.isEmpty()) {
                return false;
            }
            Configuration current = config;
            if (latestFrame.replaySource() != null && latestFrame.dithered() != current.isDithering()) {
                latestFrame = LedFrame.fromCapture(latestFrame.replaySource(), current, true);
            }
            return sharedQueue.offer(latestFrame);
        }
    }

    /**
     * Discards pending output and the replay source when the capture layout changes.
     */
    public void clearFrames() {
        synchronized (frameQueueLock) {
            latestFrame = null;
            if (sharedQueue != null) sharedQueue.clear();
        }
    }

    /**
     * Keeps the output and any retained samples together when the queue drops older frames.
     *
     * @param colors primary strip colors before reordering and output corrections
     * @param satelliteSource original samples for independent dithering, or null for 8-bit output only
     * @param replaySource original samples for Wayland keepalives, or null for precomputed output
     * @param dithered rounding mode used for the replayable capture
     */
    public record LedFrame(Color[] colors, ColorFloat[] satelliteSource, ColorFloat[] replaySource, boolean dithered) {
        /**
         * Wraps precomputed output that can be replayed as supplied.
         *
         * @param colors          primary strip colors
         * @param satelliteSource floating-point samples for satellites, or null if unused
         */
        public LedFrame(Color[] colors, ColorFloat[] satelliteSource) {
            this(colors, satelliteSource, null, false);
        }

        /**
         * Rounds a local capture using one dithering setting for the entire frame.
         * Satellites and Wayland share a single snapshot when both need the samples.
         *
         * @param samples         RGB samples after smoothing and color temperature correction
         * @param config          current output settings
         * @param retainForReplay whether Wayland may need to round the same capture again
         * @return the frame in capture order
         */
        public static LedFrame fromCapture(ColorFloat[] samples, Configuration config, boolean retainForReplay) {
            boolean dither = config.isDithering();
            boolean forSatellites = dither && config.hasUdpSatellites();
            Color[] colors = new Color[samples.length];
            for (int i = 0; i < samples.length; i++) {
                colors[i] = dither ? samples[i].toDitheredColor(i) : samples[i].toColor();
            }
            ColorFloat[] snapshot = retainForReplay || forSatellites ? samples.clone() : null;
            return new LedFrame(colors, forSatellites ? snapshot : null, retainForReplay ? snapshot : null, dither);
        }
    }

}

