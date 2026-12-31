/*
  GrabberManager.java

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
package org.dpsoftware.grabber;

import com.sun.jna.Pointer;
import javafx.application.Platform;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import lombok.extern.slf4j.Slf4j;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.NativeExecutor;
import org.dpsoftware.audio.AudioSingleton;
import org.dpsoftware.config.Configuration;
import org.dpsoftware.config.Constants;
import org.dpsoftware.config.Enums;
import org.dpsoftware.gui.GuiManager;
import org.dpsoftware.gui.LabelKey;
import org.dpsoftware.gui.controllers.SettingsController;
import org.dpsoftware.managers.*;
import org.dpsoftware.managers.dto.MqttFramerateDto;
import org.dpsoftware.utilities.CaptureDeviceUtilities;
import org.dpsoftware.utilities.CommonUtility;
import org.freedesktop.gstreamer.*;
import org.freedesktop.gstreamer.lowlevel.GlibAPI;
import org.freedesktop.gstreamer.lowlevel.GstAPI;
import org.freedesktop.gstreamer.lowlevel.GstParseAPI;

import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Screen grabbing manager
 */
@Slf4j
public class GrabberManager {

    public Bin bin;
    public GStreamerGrabber vc;
    private boolean linuxPingUnavailable = false;
    private String linuxPipelineParams;
    private int usbResamplingFactor; // Zero for display capture.
    private static final int WAYLAND_REFRESH_AFTER_RESTARTS = Constants.MAX_PIPELINE_RESTARTS / 2;
    private final AtomicReference<WaylandPortal> waylandSession = new AtomicReference<>();
    private volatile long captureGeneration;
    private volatile long cancelledGeneration = -1;
    private static final long CAPTURE_START_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(10);
    private static final long SUSPEND_THRESHOLD_MILLIS = TimeUnit.SECONDS.toMillis(60);
    private long lastActiveWatchdogMillis;
    private long watchdogGeneration;
    private float previousProducerCount;
    private boolean resumePending;
    private CaptureMethodSelection captureSelection;
    private long playbackStarted;
    private long playbackGeneration;
    private long captureRetryAfter;
    private String probeUnavailableSource;
    private ScheduledExecutorService linuxCaptureExecutor;
    private ScheduledFuture<?> captureTask;
    private final AtomicBoolean captureProbeFailed = new AtomicBoolean();

    /**
     * Launch Advanced screen grabber (DDUPL for Windows, ximagesrc for Linux)
     */
    @SuppressWarnings("all") // The scheduled executor lives until shutdownCaptureScheduler().
    public void launchAdvancedGrabber() {
        shutdownCaptureScheduler();
        MainSingleton main = MainSingleton.getInstance();
        CaptureFailures failures = new CaptureFailures();
        ImageProcessor.initGStreamerLibraryPaths();
        // WebRTC support in gst1-java is available from GStreamer 1.14. Supplying the minimum version here is also necessary for the binding's
        Gst.init(Version.of(1, 14), Constants.SCREEN_GRABBER, "");
        AtomicInteger pipelineRetry = new AtomicInteger();
        if (main.getConfig().isAutomaticCapturePending()) {
            boolean usb = main.getConfig().isUsbCaptureSource();
            captureSelection = new CaptureMethodSelection(NativeExecutor.isWindows(), NativeExecutor.isMac(),
                    NativeExecutor.isWayland(), usb);
        }
        AtomicReference<String> missingSource = new AtomicReference<>();
        AtomicInteger missingSourceTicks = new AtomicInteger();
        // Linux portal and native state changes can block; keep the GStreamer bus executor free.
        ScheduledExecutorService captureExecutor;
        if (NativeExecutor.isLinux()) {
            linuxCaptureExecutor = Executors.newSingleThreadScheduledExecutor(task -> {
                Thread thread = new Thread(task, "capture-controller");
                thread.setDaemon(true);
                return thread;
            });
            captureExecutor = linuxCaptureExecutor;
        } else {
            captureExecutor = Gst.getExecutor();
        }
        captureTask = captureExecutor.scheduleAtFixedRate(() -> runCaptureTask(() ->
                        checkCapturePipeline(main, failures, pipelineRetry, missingSource, missingSourceTicks)),
                1, 500, TimeUnit.MILLISECONDS);
    }

    /**
     * Get suggested framerate
     *
     * @return suggested framerate
     */
    private static int getSuggestedFramerate() {
        int suggestedFramerate;
        if (MainSingleton.getInstance().FPS_GW_CONSUMER > (144 + Constants.BENCHMARK_ERROR_MARGIN)) {
            suggestedFramerate = 144;
        } else if (MainSingleton.getInstance().FPS_GW_CONSUMER > (120 + Constants.BENCHMARK_ERROR_MARGIN)) {
            suggestedFramerate = 120;
        } else if (MainSingleton.getInstance().FPS_GW_CONSUMER > (90 + Constants.BENCHMARK_ERROR_MARGIN)) {
            suggestedFramerate = 90;
        } else if (MainSingleton.getInstance().FPS_GW_CONSUMER > (60 + Constants.BENCHMARK_ERROR_MARGIN)) {
            suggestedFramerate = 60;
        } else if (MainSingleton.getInstance().FPS_GW_CONSUMER > (50 + Constants.BENCHMARK_ERROR_MARGIN)) {
            suggestedFramerate = 50;
        } else if (MainSingleton.getInstance().FPS_GW_CONSUMER > (40 + Constants.BENCHMARK_ERROR_MARGIN)) {
            suggestedFramerate = 40;
        } else if (MainSingleton.getInstance().FPS_GW_CONSUMER > (30 + Constants.BENCHMARK_ERROR_MARGIN)) {
            suggestedFramerate = 30;
        } else if (MainSingleton.getInstance().FPS_GW_CONSUMER > (25 + Constants.BENCHMARK_ERROR_MARGIN)) {
            suggestedFramerate = 25;
        } else if (MainSingleton.getInstance().FPS_GW_CONSUMER > (20 + Constants.BENCHMARK_ERROR_MARGIN)) {
            suggestedFramerate = 20;
        } else if (MainSingleton.getInstance().FPS_GW_CONSUMER > (15 + Constants.BENCHMARK_ERROR_MARGIN)) {
            suggestedFramerate = 15;
        } else if (MainSingleton.getInstance().FPS_GW_CONSUMER > (10 + Constants.BENCHMARK_ERROR_MARGIN)) {
            suggestedFramerate = 10;
        } else {
            suggestedFramerate = 5;
        }
        return suggestedFramerate;
    }

    /**
     * Check capture progress and source availability. Detect long pauses in the active
     * watchdog and discard revoked Wayland sessions before probing or restarting a backend.
     *
     * @param main current application state and capture configuration
     * @param failures consecutive watchdog failures for the active capture settings
     * @param pipelineRetry number of watchdog ticks without produced frames
     * @param missingSource last unavailable source, used to avoid repeated alerts
     * @param missingSourceTicks watchdog ticks while the source is unavailable
     * @throws CancellationException if the current portal request was cancelled
     * @throws IllegalStateException if the stream or pipeline could not be opened
     */
    void checkCapturePipeline(MainSingleton main, CaptureFailures failures, AtomicInteger pipelineRetry,
                              AtomicReference<String> missingSource, AtomicInteger missingSourceTicks) {
        if (cancelledGeneration == captureGeneration) {
            return;
        }
        WaylandPortal session = waylandSession.get();
        if (session != null && !session.isValid()) {
            log.info("Wayland session ended, releasing the previous stream");
            releaseWaylandStream();
            failures.reset();
            pipelineRetry.set(0);
        }
        if (captureSelection != null) {
            // A stopped AUTO probe must retry the same candidate, even after an immediate Start.
            if (playbackStarted != 0 && playbackGeneration != captureGeneration) {
                releaseCapturePipeline();
            }
            probeCaptureMethod(main);
            return;
        }
        boolean active = !ManagerSingleton.getInstance().pipelineStopping && main.RUNNING;
        float producerCount = main.FPS_PRODUCER_COUNTER;
        recordWatchdogTick(active, producerCount, System.currentTimeMillis());
        if (active && producerCount == 0) {
            Pipeline pipeline = GrabberSingleton.getInstance().pipe;
            boolean pipeNull = pipeline == null;
            boolean notPlaying = false;
            if (!pipeNull) {
                State[] states = pipelineStates(pipeline);
                // Allow asynchronous preroll the same time as an AUTO probe, even after a slow chooser.
                if (states[1] == State.PLAYING && playbackStarted != 0
                        && System.nanoTime() - playbackStarted < CAPTURE_START_TIMEOUT_NANOS) {
                    return;
                }
                notPlaying = states[0] != State.PLAYING && states[1] != State.PLAYING;
            }
            boolean tooManyRetries = pipelineRetry.incrementAndGet() >= 2;
            log.debug("Watchdog tick #{}: pipeNull={}, notPlaying={}, tooManyRetries={}", pipelineRetry.get(), pipeNull, notPlaying, tooManyRetries);
            if (pipeNull || notPlaying || tooManyRetries) {
                // Device discovery can be slow: retry every three seconds while the source is missing.
                if (missingSource.get() != null && missingSourceTicks.incrementAndGet() < 6) {
                    disposePipeline();
                    return;
                }
                missingSourceTicks.set(0);
                String unavailableSource = getUnavailableCaptureSource();
                if (unavailableSource != null) {
                    if (GrabberSingleton.getInstance().pipe != null) {
                        GrabberSingleton.getInstance().pipe.stop();
                    }
                    pipelineRetry.set(0);
                    if (!unavailableSource.equals(missingSource.getAndSet(unavailableSource))) {
                        log.warn("Capture source unavailable; pipeline not started: {}", unavailableSource);
                        if (!main.isHeadlessMode() && main.guiManager != null) {
                            Platform.runLater(() -> main.guiManager.showAlert(Constants.SCREEN_GRABBER,
                                    CommonUtility.getWord(LabelKey.CAPTURE_SOURCE_UNAVAILABLE),
                                    CommonUtility.getWord(LabelKey.CAPTURE_SOURCE_UNAVAILABLE_CONTEXT).replace("{0}", unavailableSource),
                                    Alert.AlertType.WARNING));
                        }
                    }
                    disposePipeline();
                    return;
                }
                if (missingSource.getAndSet(null) != null) {
                    log.info("Capture source available again; starting pipeline");
                }
                restartCapturePipeline(main, failures,
                        pipeNull ? "pipeNull" : (notPlaying ? "notPlaying" : "tooManyRetries"));
                pipelineRetry.set(0);
            }
        } else {
            pipelineRetry.set(0);
            failures.reset();
            if (producerCount > 0) {
                missingSource.set(null);
                GrabberSingleton.getInstance().unavailableCaptureSource = null;
            }
        }
        disposePipeline();
    }

    /**
     * Detect a possible suspend using wall time, which includes time spent asleep.
     * The FPS counter may still contain pre-suspend frames until its next periodic reset.
     * Keep the resume flag until fresh frames arrive or the capture session ends.
     *
     * @param active        whether capture is running and not stopping
     * @param producerCount frames produced in the current FPS sampling period
     * @param nowMillis     wall-clock time of this watchdog tick in milliseconds
     */
    void recordWatchdogTick(boolean active, float producerCount, long nowMillis) {
        if (!active || watchdogGeneration != captureGeneration) {
            resumePending = false;
        } else if (lastActiveWatchdogMillis != 0 && nowMillis - lastActiveWatchdogMillis > SUSPEND_THRESHOLD_MILLIS) {
            resumePending = true;
        } else if (producerCount > 0 && producerCount != previousProducerCount) {
            resumePending = false;
        }
        watchdogGeneration = captureGeneration;
        lastActiveWatchdogMillis = active ? nowMillis : 0;
        previousProducerCount = producerCount;
    }

    /**
     * Cancel capture and any pending portal request, close the Linux executor
     * and the owned Wayland session, and stop the interpolation worker.
     */
    public void shutdownCaptureScheduler() {
        cancelPendingWaylandRequest();
        if (captureTask != null) {
            captureTask.cancel(false);
            captureTask = null;
        }
        if (linuxCaptureExecutor != null) {
            linuxCaptureExecutor.shutdownNow();
            linuxCaptureExecutor = null;
        }
        stopFrameGeneration();
        closeWaylandSession();
        GrabberSingleton.getInstance().unavailableCaptureSource = null;
    }

    /** Invalidate pending requests and any pipeline still being built, including across a rapid Stop/Start. */
    public synchronized void cancelPendingWaylandRequest() {
        captureGeneration++;
    }

    /** Serialize Stop with the final permission check and play, keeping the authorized stream reusable. */
    public synchronized void stopCapture() {
        cancelPendingWaylandRequest();
        // The controller owns any partially built bin and will discard it before play.
        if (playbackStarted == 0) {
            return;
        }
        Pipeline pipeline = GrabberSingleton.getInstance().pipe;
        if (pipeline != null) {
            pipeline.stop();
        }
        stopFrameGeneration();
    }

    /** Release the old pipeline before closing the session that owns its descriptor. */
    private void releaseWaylandStream() {
        try {
            releaseCapturePipeline();
        } finally {
            closeWaylandSession();
        }
    }

    /** Drop both cached pipeline parameters and their underlying portal connection. */
    private void closeWaylandSession() {
        WaylandPortal session = waylandSession.getAndSet(null);
        if (session != null) {
            linuxPipelineParams = null;
            session.close();
        }
    }

    /**
     * Reuse the authorized stream across probes. A cancelled chooser stops the current
     * capture attempt without advancing automatic selection or changing the profile.
     *
     * @param main active application state
     * @param generation capture attempt that requested the stream
     * @return the stream belonging to this capture attempt
     * @throws CancellationException if the chooser was dismissed or capture stopped
     * @throws WaylandPortal.Failure if the portal could not supply a stream
     */
    private PipelineManager.XdgStreamDetails waylandStream(MainSingleton main, long generation) {
        WaylandPortal session = waylandSession.get();
        if (session != null) {
            return session.getDetails();
        }
        try {
            session = WaylandPortal.open(main, () -> captureStopped(main, generation));
        } catch (CancellationException e) {
            if (!captureStopped(main, generation)) {
                cancelledGeneration = generation;
                GuiManager.runLater(() -> {
                    if (generation == captureGeneration && main.RUNNING && main.guiManager != null) {
                        main.guiManager.stopCapturingThreads(true);
                    }
                });
            }
            throw e;
        }
        waylandSession.set(session);
        if (captureStopped(main, generation)) {
            if (waylandSession.compareAndSet(session, null)) {
                session.close();
            }
            throw new CancellationException("Wayland capture stopped");
        }
        // A slow chooser can leave many fixed-rate ticks queued before the first frame.
        captureRetryAfter = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        return session.getDetails();
    }

    private boolean captureStopped(MainSingleton main, long generation) {
        return generation != captureGeneration || !main.RUNNING || ManagerSingleton.getInstance().pipelineStopping
                || Thread.currentThread().isInterrupted();
    }

    /** Keep portal calls and pipeline construction outside the lock so Stop can cancel them immediately. */
    private synchronized StateChangeReturn playCapturePipeline(MainSingleton main, long generation) {
        if (captureStopped(main, generation)) {
            releaseCapturePipeline();
            throw new CancellationException("Capture stopped before playback");
        }
        StateChangeReturn result = GrabberSingleton.getInstance().pipe.play();
        playbackStarted = System.nanoTime();
        playbackGeneration = generation;
        return result;
    }

    /**
     * Stop frame generation on the current video grabber, if one exists.
     */
    public void stopFrameGeneration() {
        if (vc != null) {
            vc.stopFrameGeneration();
        }
    }

    /**
     * Start or restart the pipeline. Renew a stalled PipeWire stream once before
     * falling back, without charging permission failures to the selected backend.
     *
     * @param main current application state and capture configuration
     * @param failures consecutive watchdog failures for the active capture settings
     * @param reason watchdog condition that triggered the restart
     * @throws CancellationException if capture was cancelled
     * @throws IllegalStateException if the portal or pipeline cannot be started
     */
    void restartCapturePipeline(MainSingleton main, CaptureFailures failures, String reason) {
        long generation = captureGeneration;
        if (waylandSession.get() != null && failures.shouldRenewStream(main.profileArg, main.config.getCaptureMethod())) {
            log.info("Renewing stalled Wayland stream before capture fallback");
            releaseWaylandStream();
        }
        // USB input caps are fixed in the source bin. Updating the appsink alone would upscale the old frames.
        if (GrabberSingleton.getInstance().pipe != null && usbResamplingFactor != 0
                && usbResamplingFactor != main.getConfig().getResamplingFactor()) {
            releaseCapturePipeline();
            failures.reset();
        }
        if (GrabberSingleton.getInstance().pipe != null) {
            log.info("Restarting pipeline (reason={})", reason);
            GrabberSingleton.getInstance().pipe.stop();
            // The interpolation worker keeps emitting after the video sink stops receiving frames.
            stopFrameGeneration();
            String profile = vc.getCaptureProfile();
            String method = vc.getCaptureMethod();
            if (failures.reachedLimit(profile, method)) {
                restartWithCompatibleCapture(main, profile, method, true);
            }
            vc.configureCaptureCaps();
        } else {
            String profile = main.profileArg;
            String method = main.getConfig().getCaptureMethod();
            try {
                startPipeline(main, generation);
                attachVideoSink();
            } catch (CancellationException | WaylandPortal.Failure e) {
                throw e;
            } catch (RuntimeException failure) {
                linuxPipelineParams = null;
                if (!captureStopped(main, generation) && failures.reachedLimit(profile, method)) {
                    restartWithCompatibleCapture(main, profile, method, false);
                }
                throw failure;
            }
            if (waylandSession.get() == null) {
                failures.reset();
            }
        }
        if (!main.isHeadlessMode()) {
            JFrame f = new JFrame(Constants.SCREEN_GRABBER);
            JPanel panel = new JPanel();
            panel.setPreferredSize(new Dimension(main.getConfig().getScreenResX(), main.getConfig().getScreenResY()));
            panel.setBackground(Color.BLACK);
            f.add(panel);
            f.pack();
            f.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
            playCapturePipeline(main, generation);
            f.setVisible(false);
        } else {
            playCapturePipeline(main, generation);
        }
    }

    /**
     * Restart with the current profile after a suspected suspend. For other failures,
     * save the source-compatible fallback before launching the replacement process.
     *
     * @param main running instance whose capture pipeline exhausted its retries
     * @param profile profile at the start of the failing attempt
     * @param method capture method at the start of the failing attempt
     * @param restartSameMethod whether to relaunch an existing pipeline whose source has only one backend
     */
    void restartWithCompatibleCapture(MainSingleton main, String profile, String method, boolean restartSameMethod) {
        if (!Objects.equals(profile, main.profileArg) || !Objects.equals(method, main.getConfig().getCaptureMethod())) {
            log.info("Capture settings changed while the watchdog was retrying the previous pipeline");
            return;
        }
        if (resumePending && watchdogGeneration == captureGeneration) {
            log.warn("Capture failed after a long watchdog pause, restarting profile {} with {}", profile, method);
            NativeExecutor.restartNativeInstance(profile);
            return;
        }
        Configuration.CaptureMethod current = Configuration.CaptureMethod.valueOf(method);
        Configuration.CaptureMethod fallback = current.compatibilityFallback(GraphicsEnvironment.isHeadless());
        if (fallback != current) {
            try {
                if (new StorageManager().writeCaptureFallback(profile, current, fallback)) {
                    log.warn("Saved fallback capture method {} for profile {}", fallback, profile);
                } else {
                    log.info("Profile {} already specifies another capture method", profile);
                }
            } catch (IOException e) {
                log.error("Could not save capture method {} for restart, retrying the current pipeline", fallback, e);
                return;
            }
        } else if (!restartSameMethod) {
            return;
        }
        log.error("Pipeline restart limit reached for {}, restarting with profile {}", current, profile);
        NativeExecutor.restartNativeInstance(profile);
    }

    /**
     * Try the configured backends until a real video frame reaches the appsink.
     * Portal failures do not indicate that a backend is incompatible.
     *
     * @param main current application state and capture configuration
     * @throws CancellationException if the portal request was cancelled
     * @throws WaylandPortal.Failure if the portal is unavailable
     */
    private void probeCaptureMethod(MainSingleton main) {
        long generation = captureGeneration;
        if (!main.RUNNING || ManagerSingleton.getInstance().pipelineStopping) {
            return;
        }
        try {
            if (playbackStarted == 0) {
                main.getConfig().setCaptureMethod(captureSelection.current().name());
                linuxPipelineParams = null;
                String unavailableSource = getUnavailableCaptureSource();
                if (unavailableSource != null) {
                    if (!unavailableSource.equals(probeUnavailableSource)) {
                        log.warn("Waiting for capture source: {}", unavailableSource);
                    }
                    probeUnavailableSource = unavailableSource;
                    captureRetryAfter = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                    return;
                }
                probeUnavailableSource = null;
                log.info("Trying capture method {}", captureSelection.current());
                startPipeline(main, generation);
                captureProbeFailed.set(false);
                GrabberSingleton.getInstance().pipe.getBus().connect((Bus.ERROR) (_, code, message) -> {
                    log.warn("Capture probe failed: {} ({})", message, code);
                    captureProbeFailed.set(true);
                });
                attachVideoSink();
                if (playCapturePipeline(main, generation) == StateChangeReturn.FAILURE) {
                    throw new IllegalStateException("GStreamer could not start the capture pipeline");
                }
            } else if (vc != null && vc.isFrameReceived()) {
                finishCaptureSelection(main, false);
            } else if (captureProbeFailed.get()
                    || System.nanoTime() - playbackStarted >= CAPTURE_START_TIMEOUT_NANOS) {
                failCaptureProbe(main);
            }
        } catch (CancellationException | WaylandPortal.Failure e) {
            throw e;
        } catch (RuntimeException e) {
            if (captureStopped(main, generation)) {
                releaseCapturePipeline();
                throw new CancellationException("Capture stopped during automatic selection");
            }
            if (e instanceof PipelineManager.MissingCaptureElementException missing) {
                log.warn("Capture method {} unavailable: missing GStreamer element {}",
                        main.getConfig().getCaptureMethod(), missing.getElement());
            } else {
                log.warn("Capture method {} unavailable", main.getConfig().getCaptureMethod(), e);
            }
            failCaptureProbe(main);
        }
    }

    /**
     * Create the video grabber and link its sink to the capture bin before starting the pipeline.
     *
     * @throws IllegalStateException if the capture bin cannot be linked to the video sink
     */
    private void attachVideoSink() {
        vc = new GStreamerGrabber();
        GrabberSingleton.getInstance().pipe.addMany(bin, vc.getElement());
        if (!Pipeline.linkMany(bin, vc.getElement())) {
            throw new IllegalStateException("Cannot link capture pipeline to video sink");
        }
    }

    /**
     * Keep the periodic capture task alive after errors, without retrying a cancelled chooser.
     *
     * @param task capture check to execute on this scheduler tick
     */
    void runCaptureTask(Runnable task) {
        if (System.nanoTime() < captureRetryAfter) {
            return;
        }
        try {
            task.run();
        } catch (CancellationException e) {
            log.debug("Capture cancelled: {}", e.getMessage());
        } catch (RuntimeException e) {
            captureRetryAfter = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            if (e instanceof PipelineManager.MissingCaptureElementException missing) {
                log.warn("GStreamer element {} unavailable; retrying capture in three seconds", missing.getElement());
            } else {
                log.warn("Capture pipeline unavailable; retrying in three seconds", e);
            }
            try {
                releaseCapturePipeline();
            } catch (RuntimeException cleanupFailure) {
                log.warn("Cannot release failed capture pipeline", cleanupFailure);
            }
        }
    }

    /**
     * Builds a new screen capture pipeline for the configured method and operating system.
     *
     * @param main current application state and capture configuration
     * @param generation capture attempt to use throughout the portal handshake and construction
     * @throws CancellationException if capture was cancelled during a portal request
     * @throws IllegalStateException if a required source, stream or pipeline element is unavailable
     */
    private void startPipeline(MainSingleton main, long generation) {
        Configuration config = main.getConfig();
        Configuration.CaptureMethod method = Configuration.CaptureMethod.valueOf(config.getCaptureMethod());
        usbResamplingFactor = method.isUsb() ? config.getResamplingFactor() : 0;
        String description;
        if (NativeExecutor.isWindows()) {
            if (method == Configuration.CaptureMethod.DDUPL_DX11) {
                String monitorNativePeer = String.valueOf(new DisplayManager().getDisplayInfo(config.getMonitorNumber()).getNativePeer());
                description = PipelineManager.getPipeline(Constants.GSTREAMER_PIPELINE_WINDOWS_HARDWARE_HANDLE_DX11)
                        .replace("{0}", monitorNativePeer);
            } else if (method == Configuration.CaptureMethod.DDUPL_DX12) {
                String monitorNativePeer = String.valueOf(new DisplayManager().getDisplayInfo(config.getMonitorNumber()).getNativePeer());
                description = PipelineManager.getPipeline(Constants.GSTREAMER_PIPELINE_WINDOWS_HARDWARE_HANDLE_DX12)
                        .replace("{0}", monitorNativePeer);
            } else {
                description = PipelineManager.setUsbVideoPipelineParams(PipelineManager.getPipeline(Constants.GSTREAMER_PIPELINE_WINDOWS_EXT_SRC))
                        .replace("{0}", config.getCaptureDeviceFriendlyName());
            }
        } else if (NativeExecutor.isLinux()) {
            // USB descriptions already contain the selected resolution, framerate and OpenGL scaling.
            if (linuxPipelineParams == null || method.isUsb()) {
                linuxPipelineParams = PipelineManager.getLinuxPipelineParams(() -> waylandStream(main, generation));
            }
            String devPath = config.hasCaptureDevice() ? config.getCaptureDevice().getDevPath() : "";
            int keepAliveTime = Math.max(1, (1000 / GStreamerGrabber.getTargetFramerate()) / 2);
            description = linuxPipelineParams
                    .replace(Constants.PIPEWIRE_KEEPALIVE, String.valueOf(keepAliveTime))
                    .replace(Constants.FPS_PLACEHOLDER, String.valueOf(GStreamerGrabber.getTargetFramerate()));
            if (!devPath.isEmpty()) {
                description = description.replace("{0}", devPath);
            }
        } else {
            description = PipelineManager.getPipeline(Constants.GSTREAMER_PIPELINE_MAC);
        }
        // Linux checks its complete element list before requesting the Wayland portal.
        if (!NativeExecutor.isLinux() && org.dpsoftware.config.EnvConstants.CUSTOM_GSTREAMER_PIPELINE == null) {
            PipelineManager.requireCaptureElements(description);
        }
        log.info("Starting a new pipeline");
        Pipeline pipeline = new Pipeline();
        try {
            bin = parseCaptureBin(description);
            GrabberSingleton.getInstance().pipe = pipeline;
        } catch (RuntimeException e) {
            pipeline.dispose();
            throw e;
        }
    }

    /**
     * Release the failed candidate and advance to the next capture method.
     *
     * @param main current application state whose capture method may change
     */
    private void failCaptureProbe(MainSingleton main) {
        releaseCapturePipeline();
        if (!captureSelection.advance()) {
            finishCaptureSelection(main, true);
        }
    }

    /**
     * Persist the selected capture method and clear the pending automatic selection.
     *
     * @param main current application state whose configuration is saved
     * @param fallback true when every candidate failed and the final method is retained
     */
    private void finishCaptureSelection(MainSingleton main, boolean fallback) {
        Configuration config = main.getConfig();
        config.setCaptureMethod(captureSelection.current().name());
        config.setAutomaticCapturePending(false);
        captureSelection = null;
        log.info("{} capture method {}", fallback ? "Using compatibility fallback" : "Selected", config.getCaptureMethod());
        try {
            new StorageManager().writeConfig(config, null);
        } catch (IOException e) {
            log.error("Cannot save selected capture method", e);
        }
        if (!main.isHeadlessMode() && main.guiManager != null) {
            main.guiManager.refreshAutomaticCaptureMethod();
        }
    }

    /**
     * Stop and dispose the pipeline, bin and video sink before replacing a capture source.
     */
    private synchronized void releaseCapturePipeline() {
        playbackStarted = 0;
        Pipeline pipeline = GrabberSingleton.getInstance().pipe;
        GrabberSingleton.getInstance().pipe = null;
        if (pipeline != null) {
            try {
                pipeline.stop();
            } catch (RuntimeException e) {
                log.warn("Cannot stop capture pipeline", e);
            } finally {
                pipeline.dispose();
            }
        }
        if (bin != null) {
            bin.dispose();
            bin = null;
        }
        if (vc != null) {
            vc.stopFrameGeneration();
            vc.videosink.dispose();
            vc = null;
        }
        GStreamerGrabber.ledMatrix = null;
    }

    /**
     * Consecutive watchdog failures for one profile and capture method.
     */
    static final class CaptureFailures {
        private String profile;
        private String method;
        private int count;
        private boolean streamRenewed;

        /**
         * Allow one session renewal per failure sequence before falling back.
         *
         * @param profile active profile
         * @param method current capture backend
         * @return whether the current stalled stream should be replaced
         */
        private boolean shouldRenewStream(String profile, String method) {
            if (streamRenewed || count < WAYLAND_REFRESH_AFTER_RESTARTS
                    || !Objects.equals(this.profile, profile) || !Objects.equals(this.method, method)) {
                return false;
            }
            streamRenewed = true;
            return true;
        }

        /**
         * Counts consecutive failures for the same capture settings.
         *
         * @param profile profile in use when capture started
         * @param method failing capture backend
         * @return whether the watchdog should apply the compatibility fallback
         */
        boolean reachedLimit(String profile, String method) {
            if (!Objects.equals(this.profile, profile) || !Objects.equals(this.method, method)) {
                this.profile = profile;
                this.method = method;
                reset();
            }
            if (++count < Constants.MAX_PIPELINE_RESTARTS) {
                return false;
            }
            count = 0;
            return true;
        }

        /** Clear both watchdog attempts and the single renewal allowance after recovery. */
        private void reset() {
            count = 0;
            streamRenewed = false;
        }
    }

    /**
     * Parses a capture bin with ghost pads for unlinked pads and releases any partial bin on error.
     * Frees the native parse error by pointer to avoid JNA reading the freed structure.
     *
     * @param description GStreamer pipeline description
     * @return the parsed bin, owned by the caller
     * @throws IllegalStateException if GStreamer reports a parse error or returns no bin
     */
    static Bin parseCaptureBin(String description) {
        Pointer[] error = {null};
        Bin parsed = GstParseAPI.GSTPARSE_API.gst_parse_bin_from_description(description, true, error);
        if (error[0] != null) {
            try {
                if (parsed != null) {
                    parsed.dispose();
                }
                throw new IllegalStateException(new GstAPI.GErrorStruct(error[0]).getMessage());
            } finally {
                GlibAPI.GLIB_API.g_error_free(error[0]);
            }
        }
        if (parsed == null) {
            throw new IllegalStateException("GStreamer could not create the capture bin");
        }
        return parsed;
    }

    /**
     * Publish source availability for the web UI independently of desktop alerts and headless mode.
     *
     * @return a description of the missing configured source, or null when it is available
     */
    private String getUnavailableCaptureSource() {
        String unavailableSource = findUnavailableCaptureSource();
        GrabberSingleton.getInstance().unavailableCaptureSource = unavailableSource;
        return unavailableSource;
    }

    /**
     * Returns a description of the missing configured source, or null when it is available.
     */
    private String findUnavailableCaptureSource() {
        Configuration config = MainSingleton.getInstance().config;
        String method = config.getCaptureMethod();
        boolean usb = Configuration.CaptureMethod.valueOf(method).isUsb();
        if (usb) {
            var selected = config.getCaptureDevice();
            if (selected == null) {
                return CommonUtility.getWord(LabelKey.CAPTURE_SOURCE_USB_UNCONFIGURED);
            }
            String identity = NativeExecutor.isWindows() ? selected.getFriendlyName() : selected.getDevPath();
            if (identity == null || identity.isBlank()) {
                return CommonUtility.getWord(LabelKey.CAPTURE_SOURCE_USB_UNCONFIGURED);
            }
            boolean present = CaptureDeviceUtilities.discover().stream().anyMatch(device ->
                    NativeExecutor.isWindows() ? identity.equalsIgnoreCase(device.getFriendlyName())
                            : identity.equals(device.getDevPath()));
            return present ? null : CommonUtility.getWord(LabelKey.CAPTURE_SOURCE_USB).replace("{0}", identity);
        }
        boolean monitor = Configuration.CaptureMethod.DDUPL_DX11.name().equals(method)
                || Configuration.CaptureMethod.DDUPL_DX12.name().equals(method)
                || Configuration.CaptureMethod.XIMAGESRC.name().equals(method)
                || Configuration.CaptureMethod.XIMAGESRC_NVIDIA.name().equals(method);
        if (monitor) {
            int index = config.getMonitorNumber();
            if (index < 0 || new DisplayManager().getDisplayInfo(index) == null) {
                return CommonUtility.getWord(LabelKey.CAPTURE_SOURCE_MONITOR).replace("{0}", String.valueOf(index));
            }
        }
        return null;
    }

    /** Read current and pending state without waiting for a source to produce its first frame. */
    private static State[] pipelineStates(Pipeline pipeline) {
        State[] states = new State[2];
        pipeline.getState(0, states);
        return states;
    }

    /** Release a stopped pipeline, leaving asynchronous transitions to PLAYING to the watchdog. */
    private synchronized void disposePipeline() {
        Pipeline pipeline = GrabberSingleton.getInstance().pipe;
        if (pipeline == null || ManagerSingleton.getInstance().pipelineStarting) {
            return;
        }
        State[] states = pipelineStates(pipeline);
        if (states[0] != State.PLAYING && states[1] != State.PLAYING) {
            playbackStarted = 0;
            stopFrameGeneration();
            log.info("Dispose pipeline: releasing bin and pipeline (this clears lastRgbBuffer)");
            Gst.invokeLater(bin::dispose);
            Gst.invokeLater(vc.videosink::dispose);
            Gst.invokeLater(vc.getElement()::dispose);
            Gst.invokeLater(pipeline::dispose);
            GStreamerGrabber.ledMatrix = null;
            bin = null;
            vc.videosink = null;
            vc = null;
            GrabberSingleton.getInstance().pipe = null;
            System.gc();
        }
    }

    /**
     * Producers for CPU and WinAPI capturing
     *
     * @param scheduledExecutorService executor service used to restart grabbing if it fails
     * @param executorNumber           number of threads to execute standard pipeline
     * @throws AWTException GUI exception
     */
    public void launchStandardGrabber(ScheduledExecutorService scheduledExecutorService, int executorNumber) throws AWTException {
        Robot robot = null;
        for (int i = 0; i < executorNumber; i++) {
            // One AWT Robot instance every 3 threads seems to be the sweet spot for performance/memory.
            if (!(MainSingleton.getInstance().config.getCaptureMethod().equals(Configuration.CaptureMethod.WinAPI.name())) && i % 3 == 0) {
                robot = new Robot();
                log.info(CommonUtility.getWord(LabelKey.SPAWNING_ROBOTS));
            }
            Robot finalRobot = robot;
            // No need for completablefuture here, we wrote the queue with a producer and we forget it
            scheduledExecutorService.scheduleAtFixedRate(() -> {
                if (MainSingleton.getInstance().RUNNING) {
                    producerTask(finalRobot);
                }
            }, 0, 25, TimeUnit.MILLISECONDS);
        }
    }

    /**
     * Write Serial Stream to the Serial Output
     *
     * @param robot an AWT Robot instance for screen capture.
     *              One instance every three threads seems to be the hot spot for performance.
     */
    private void producerTask(Robot robot) {
        if (!AudioSingleton.getInstance().RUNNING_AUDIO || Enums.Effect.MUSIC_MODE_BRIGHT.getBaseI18n().equals(MainSingleton.getInstance().config.getEffect())
                || Enums.Effect.MUSIC_MODE_RAINBOW.getBaseI18n().equals(MainSingleton.getInstance().config.getEffect())) {
            PipelineManager.offerToTheQueue(ImageProcessor.getColors(robot, null));
            MainSingleton.getInstance().FPS_PRODUCER_COUNTER++;
        }
        //System.gc(); // uncomment when hammering the JVM
    }

    /**
     * It creates background tasks that runs every 5 seconds.
     * - Calculate Screen Capture Framerate and how fast your microcontroller can consume it.
     * - Check if HDR is ON to enable dynamic gamma calculation.
     */
    public void createBackgroundTasks() {
        AtomicInteger framerateAlert = new AtomicInteger();
        AtomicBoolean notified = new AtomicBoolean(false);
        ScheduledExecutorService scheduledExecutorService = Executors.newScheduledThreadPool(1);
        Runnable framerateTask = () -> {
            boolean isHdrActive = NativeExecutor.isHdrActive();
            if (isHdrActive != MainSingleton.getInstance().isHdrActive()) {
                MainSingleton.getInstance().setHdrActive(isHdrActive);
                log.info("HDR is {}", MainSingleton.getInstance().isHdrActive() ? "ON" : "OFF");
            }
            if (MainSingleton.getInstance().FPS_PRODUCER_COUNTER > 0 || MainSingleton.getInstance().FPS_CONSUMER_COUNTER > 0) {
                if (CommonUtility.isSingleDeviceOtherInstance() && MainSingleton.getInstance().config.getEffect().contains(Constants.MUSIC_MODE)) {
                    MainSingleton.getInstance().FPS_PRODUCER = MainSingleton.getInstance().FPS_GW_CONSUMER;
                } else {
                    MainSingleton.getInstance().FPS_PRODUCER = MainSingleton.getInstance().FPS_PRODUCER_COUNTER / 5;
                }
                MainSingleton.getInstance().FPS_CONSUMER = MainSingleton.getInstance().FPS_CONSUMER_COUNTER / 5;
                log.trace(" --* Producing @ {} FPS *--  --* Consuming @ {} FPS *-- ", MainSingleton.getInstance().FPS_PRODUCER, MainSingleton.getInstance().FPS_GW_CONSUMER);
                MainSingleton.getInstance().FPS_CONSUMER_COUNTER = MainSingleton.getInstance().FPS_PRODUCER_COUNTER = 0;
            } else {
                MainSingleton.getInstance().FPS_PRODUCER = MainSingleton.getInstance().FPS_CONSUMER = 0;
            }
            runBenchmark(framerateAlert, notified);
            if (MainSingleton.getInstance().config.isMqttEnable()) {
                if (!MainSingleton.getInstance().exitTriggered) {
                    MqttFramerateDto mqttFramerateDto = new MqttFramerateDto();
                    mqttFramerateDto.setProducing(String.valueOf(MainSingleton.getInstance().FPS_PRODUCER));
                    mqttFramerateDto.setConsuming(String.valueOf(MainSingleton.getInstance().FPS_CONSUMER));
                    mqttFramerateDto.setEffect(MainSingleton.getInstance().config.getEffect());
                    mqttFramerateDto.setColorMode(String.valueOf(Enums.ColorMode.values()[MainSingleton.getInstance().config.getColorMode() - 1].getBaseI18n()));
                    mqttFramerateDto.setAspectRatio(MainSingleton.getInstance().config.isAutoDetectBlackBars() ?
                            CommonUtility.getWord(LabelKey.AUTO_DETECT_BLACK_BARS) : MainSingleton.getInstance().config.getDefaultLedMatrix());
                    mqttFramerateDto.setGamma(String.valueOf(MainSingleton.getInstance().config.getGamma()));
                    String adaptiveGamma = String.format("%.3f", Double.longBitsToDouble(ImageProcessor.currentGammaAtomic.get()));
                    if (NativeExecutor.isWindows())
                        adaptiveGamma += " (" + (MainSingleton.getInstance().hdrActive ? Constants.HDR : Constants.SDR) + ")";
                    mqttFramerateDto.setAdaptiveGamma(adaptiveGamma);
                    mqttFramerateDto.setSmoothingLvl((Enums.Ema.findByValue(MainSingleton.getInstance().config.getEmaAlpha()).getBaseI18n()));
                    mqttFramerateDto.setFrameGen((Enums.FrameGeneration.findByValue(MainSingleton.getInstance().config.getFrameInsertionTarget()).getBaseI18n()));
                    mqttFramerateDto.setProfile(LabelKey.DEFAULT.equals(MainSingleton.getInstance().profileArg) ?
                            CommonUtility.getWord(LabelKey.DEFAULT) : MainSingleton.getInstance().profileArg);
                    mqttFramerateDto.setCubeLut(MainSingleton.getInstance().config.getCubeLut());
                    NetworkManager.publishToTopic(NetworkManager.getTopic(Constants.TOPIC_FIREFLY_LUCIFERIN_FRAMERATE),
                            CommonUtility.toJsonString(mqttFramerateDto));
                }
            }
        };
        scheduledExecutorService.scheduleAtFixedRate(framerateTask, 0, 5, TimeUnit.SECONDS);
    }

    /**
     * Ping device
     */
    public void pingDevice() {
        if (MainSingleton.getInstance().config.isFullFirmware() && log.isDebugEnabled()) {
            ScheduledExecutorService scheduledExecutorService = Executors.newScheduledThreadPool(1);
            Runnable framerateTask = () -> {
                if (CommonUtility.getDeviceToUse() != null && CommonUtility.getDeviceToUse().getDeviceIP() != null
                        && NetworkManager.isValidIp(CommonUtility.getDeviceToUse().getDeviceIP())) {
                    String deviceIp = CommonUtility.getDeviceToUse().getDeviceIP();
                    if (NativeExecutor.isWindows() || !linuxPingUnavailable) {
                        List<String> pingCmd = new ArrayList<>(Arrays.stream(NativeExecutor.isWindows() ? Constants.PING_WINDOWS : Constants.PING_LINUX).toList());
                        pingCmd.add(deviceIp);
                        List<String> pingResult = NativeExecutor.runNative(pingCmd.toArray(String[]::new), 4000);
                        if (NativeExecutor.isWindows() || !pingResult.isEmpty()) {
                            return;
                        }
                        linuxPingUnavailable = true;
                        log.debug("Linux ping command not available, using curl HEAD fallback.");
                    }
                    List<String> curlCmd = new ArrayList<>(Arrays.stream(Constants.CURL_HEAD_LINUX).toList());
                    curlCmd.add(Constants.HTTP + deviceIp);
                    NativeExecutor.runNative(curlCmd.toArray(String[]::new), 4000);
                }
            };
            scheduledExecutorService.scheduleAtFixedRate(framerateTask, 0, 5, TimeUnit.SECONDS);
        }
    }

    /**
     * Log the suggested frame rate. When sync checks allow an adjustment, prompt desktop
     * users or apply the suggestion automatically in headless mode. Restart with the
     * current profile after saving the adjusted rate.
     */
    private static void suggestFramerate() {
        MainSingleton main = MainSingleton.getInstance();
        Configuration config = main.config;
        String suggested = String.valueOf(getSuggestedFramerate());
        String header = CommonUtility.getWord(LabelKey.FRAMERATE_HEADER);
        String content = CommonUtility.getWord(LabelKey.FRAMERATE_CONTEXT).replace("{0}", suggested);
        log.error("{}. {}", header, content);
        if (!config.isSyncCheck() || (!config.getSmoothingType().equals(Enums.Smoothing.DISABLED.getBaseI18n())
                && config.getFrameInsertionTarget() != 0)) {
            return;
        }
        if (!main.isHeadlessMode()) {
            Optional<ButtonType> result = main.guiManager.showAlert(CommonUtility.getWord(LabelKey.FRAMERATE_TITLE),
                    header, content, Alert.AlertType.CONFIRMATION);
            if (result.orElse(ButtonType.OK) != ButtonType.OK) {
                return;
            }
        }
        try {
            config.setDesiredFramerate(suggested);
            new StorageManager().writeConfig(config, null);
            if (main.isHeadlessMode()) {
                NativeExecutor.restartNativeInstanceWithCurrentProfile();
            } else {
                new SettingsController().exit(null);
            }
        } catch (IOException e) {
            log.error("Can't write config file.", e);
        }
    }

    /**
     * Compare the device frame rate with the capture rate. Attempt recovery when the device
     * stops responding and queue a frame rate suggestion when it consistently falls behind.
     *
     * @param framerateAlert count of consecutive samples outside the allowed margin
     * @param notified       flag that prevents repeated suggestions for the same benchmark
     */
    public void runBenchmark(AtomicInteger framerateAlert, AtomicBoolean notified) {
        int benchIteration = Constants.NUMBER_OF_BENCHMARK_ITERATION;
        // Wayland has a more swinging frame rate due to the fact that it doesn't capture an image if frame is still, give it some more room for error.
        if (NativeExecutor.isWayland()) {
            benchIteration = Constants.NUMBER_OF_BENCHMARK_ITERATION * 10;
        }
        if (!notified.get()) {
            if ((MainSingleton.getInstance().FPS_PRODUCER > 0) && (framerateAlert.get() < benchIteration)
                    && (MainSingleton.getInstance().FPS_GW_CONSUMER < MainSingleton.getInstance().FPS_PRODUCER - Constants.BENCHMARK_ERROR_MARGIN)) {
                framerateAlert.getAndIncrement();
            } else {
                framerateAlert.set(0);
            }
            int iterationNumber;
            if (MainSingleton.getInstance().config.isMultiScreenSingleDevice()) {
                iterationNumber = benchIteration;
            } else {
                iterationNumber = benchIteration / 2;
            }
            if (MainSingleton.getInstance().FPS_GW_CONSUMER == 0 && framerateAlert.get() == iterationNumber && MainSingleton.getInstance().config.isFullFirmware()) {
                log.info("Glow Worm Luciferin is not responding, restarting...");
                NativeExecutor.restartNativeInstance();
            }
            if (MainSingleton.getInstance().FPS_GW_CONSUMER == 0 && framerateAlert.get() == 1 && MainSingleton.getInstance().config.isFullFirmware() && !MainSingleton.getInstance().config.isMultiScreenSingleDevice()) {
                if (MainSingleton.getInstance().guiManager.pipelineManager.scheduledExecutorService.isShutdown()) {
                    log.info("Reconnecting with the device...");
                    MainSingleton.getInstance().guiManager.pipelineManager.startWiFiMqttManagedPipeline();
                }
            }
            if (framerateAlert.get() == benchIteration && !notified.get() && MainSingleton.getInstance().FPS_GW_CONSUMER > 0) {
                notified.set(true);
                GuiManager.runLater(GrabberManager::suggestFramerate);
            }
        }
    }

}
