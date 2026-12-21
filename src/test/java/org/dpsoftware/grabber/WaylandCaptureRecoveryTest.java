/*
  WaylandCaptureRecoveryTest.java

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
package org.dpsoftware.grabber;

import org.dpsoftware.MainSingleton;
import org.dpsoftware.NativeExecutor;
import org.dpsoftware.audio.AudioLoopback;
import org.dpsoftware.audio.AudioSingleton;
import org.dpsoftware.config.Configuration;
import org.dpsoftware.config.Constants;
import org.dpsoftware.config.Enums;
import org.dpsoftware.gui.GuiManager;
import org.dpsoftware.gui.GuiSingleton;
import org.dpsoftware.gui.trayicon.TrayIconManager;
import org.dpsoftware.managers.ManagerSingleton;
import org.dpsoftware.managers.PipelineManager;
import org.dpsoftware.managers.StorageManager;
import org.freedesktop.dbus.FileDescriptor;
import org.freedesktop.gstreamer.*;
import org.freedesktop.gstreamer.elements.AppSink;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.util.ArrayList;
import java.util.concurrent.CancellationException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WaylandCaptureRecoveryTest {
    private static final String METHOD = Configuration.CaptureMethod.PIPEWIREXDG_OPENGL.name();
    private final MainSingleton main = new MainSingleton();
    private final GrabberSingleton state = new GrabberSingleton();
    private final GrabberManager manager = new GrabberManager();
    private final GrabberManager.CaptureFailures failures = new GrabberManager.CaptureFailures();
    private final AtomicInteger retries = new AtomicInteger();

    /** Runs one watchdog check without starting native schedulers. */
    private void tick() {
        manager.checkCapturePipeline(main, failures, retries, new AtomicReference<>(), new AtomicInteger());
    }

    /** Simulate a live source that is waiting for its first buffer. */
    private static void pendingPlayback(Pipeline pipe) {
        doAnswer(call -> {
            State[] states = call.getArgument(1);
            states[0] = State.PAUSED;
            states[1] = State.PLAYING;
            return null;
        }).when(pipe).getState(eq(0L), any(State[].class));
    }

    /** Simulate the end of the startup grace period without making the tests wait ten seconds. */
    private void expirePlaybackStart() throws ReflectiveOperationException {
        var started = GrabberManager.class.getDeclaredField("playbackStarted");
        started.setAccessible(true);
        started.setLong(manager, System.nanoTime() - TimeUnit.SECONDS.toNanos(11));
    }

    /** Skip the NVIDIA-specific preflight and exercise the same backend in AUTO and manual mode. */
    private CaptureMethodSelection configureSelection(boolean automatic) throws ReflectiveOperationException {
        var selection = new CaptureMethodSelection(false, false, true, false);
        selection.advance();
        if (automatic) {
            var field = GrabberManager.class.getDeclaredField("captureSelection");
            field.setAccessible(true);
            field.set(manager, selection);
        }
        main.config.setCaptureMethod(selection.current().name());
        main.config.setAutomaticCapturePending(automatic);
        return selection;
    }

    @Test
    void pendingPlaybackIsBoundedAndIsNotDisposedDuringStartup() throws ReflectiveOperationException {
        main.RUNNING = true;
        main.headlessMode = true;
        main.config = new Configuration();
        main.config.setCaptureMethod(METHOD);
        state.pipe = mock(Pipeline.class);
        pendingPlayback(state.pipe);
        when(state.pipe.isPlaying()).thenThrow(new AssertionError("isPlaying waits indefinitely for preroll"));
        manager.vc = mock(GStreamerGrabber.class);
        when(manager.vc.getCaptureMethod()).thenReturn(METHOD);
        try (var singleton = mockStatic(MainSingleton.class); var grabbers = mockStatic(GrabberSingleton.class);
             var managers = mockStatic(ManagerSingleton.class)) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            grabbers.when(GrabberSingleton::getInstance).thenReturn(state);
            managers.when(ManagerSingleton::getInstance).thenReturn(new ManagerSingleton());
            manager.restartCapturePipeline(main, failures, "notPlaying");
            tick();
            tick();
            verify(state.pipe).stop();
            verify(state.pipe).play();
            expirePlaybackStart();
            tick();
            tick();
            verify(state.pipe, times(2)).stop();
            verify(state.pipe, times(2)).play();
            verify(state.pipe, never()).dispose();
            verify(state.pipe, never()).isPlaying();
        }
    }

    /** Bound the wait from another thread so a regression cannot hang the test JVM in native code. */
    @Test
    @EnabledIfSystemProperty(named = "luciferin.gstreamerTests", matches = "true")
    void liveSourceWithoutFramesDoesNotBlockTheController() throws Exception {
        Gst.init();
        main.RUNNING = true;
        main.config = new Configuration();
        main.config.setCaptureMethod(METHOD);
        try (var pipe = (Pipeline) Gst.parseLaunch("appsrc is-live=true ! queue ! appsink sync=false")) {
            state.pipe = pipe;
            try {
                assertEquals(StateChangeReturn.ASYNC, pipe.play());
                State[] states = new State[2];
                pipe.getState(0, states);
                assertEquals(State.PLAYING, states[1]);
                var check = new FutureTask<Void>(() -> {
                    try (var grabbers = mockStatic(GrabberSingleton.class); var managers = mockStatic(ManagerSingleton.class)) {
                        grabbers.when(GrabberSingleton::getInstance).thenReturn(state);
                        managers.when(ManagerSingleton::getInstance).thenReturn(new ManagerSingleton());
                        tick();
                        // Force the disposal check independently of the no-frame watchdog.
                        main.FPS_PRODUCER_COUNTER = 1;
                        tick();
                        assertSame(pipe, state.pipe);
                    }
                    return null;
                });
                Thread.ofPlatform().daemon().start(check);
                check.get(3, TimeUnit.SECONDS);
            } finally {
                pipe.stop();
            }
        }
    }

    /** Stop after the portal returns but before the new pipeline is published, also with an immediate Start. */
    @ParameterizedTest
    @CsvSource({"false,false", "false,true", "true,false", "true,true"})
    void stopDuringConstructionDiscardsTheOldAttempt(boolean automatic, boolean resume) throws Exception {
        main.RUNNING = true;
        main.headlessMode = true;
        main.config = new Configuration();
        main.config.setEffect(Enums.Effect.BIAS_LIGHT.getBaseI18n());
        main.guiManager = new GuiManager();
        main.guiManager.trayIconManager = mock(TrayIconManager.class);
        var gui = new GuiSingleton();
        gui.setGrabberManager(manager);
        var lifecycle = new ManagerSingleton();
        lifecycle.pipelineStarting = true;
        var selection = configureSelection(automatic);
        var method = selection.current();
        var session = session(101, 11);
        var previousMatrix = GStreamerGrabber.ledMatrix;
        try (var singleton = mockStatic(MainSingleton.class); var grabbers = mockStatic(GrabberSingleton.class);
             var managers = mockStatic(ManagerSingleton.class); var os = mockStatic(NativeExecutor.class);
             var ui = mockStatic(GuiSingleton.class); var audio = mockStatic(AudioSingleton.class);
             var loopback = mockConstruction(AudioLoopback.class);
             var portal = mockStatic(WaylandPortal.class); var factories = mockStatic(ElementFactory.class);
             var elements = mockStatic(Element.class); var parser = mockStatic(GrabberManager.class);
             var pipelines = mockConstruction(Pipeline.class, (pipe, _) -> when(pipe.getBus()).thenReturn(mock(Bus.class)));
             var sinks = mockConstruction(GStreamerGrabber.class, (sink, _) -> {
                 sink.videosink = mock(AppSink.class);
                 when(sink.getElement()).thenReturn(sink.videosink);
             })) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            grabbers.when(GrabberSingleton::getInstance).thenReturn(state);
            managers.when(ManagerSingleton::getInstance).thenReturn(lifecycle);
            ui.when(GuiSingleton::getInstance).thenReturn(gui);
            audio.when(AudioSingleton::getInstance).thenReturn(new AudioSingleton());
            os.when(NativeExecutor::isLinux).thenReturn(true);
            factories.when(() -> ElementFactory.find(anyString())).thenReturn(mock(ElementFactory.class));
            elements.when(() -> Element.linkMany(any(Element[].class))).thenReturn(true);
            portal.when(() -> WaylandPortal.open(eq(main), any())).thenReturn(session);
            var bin = mock(Bin.class);
            parser.when(() -> GrabberManager.parseCaptureBin(anyString())).thenAnswer(call -> {
                assertNull(state.pipe);
                new PipelineManager().stopCapturePipeline();
                if (resume) {
                    lifecycle.pipelineStopping = false;
                    lifecycle.pipelineStarting = true;
                    main.RUNNING = true;
                }
                return bin;
            }).thenReturn(mock(Bin.class));
            manager.runCaptureTask(this::tick);
            var discarded = pipelines.constructed().getFirst();
            verify(discarded, never()).play();
            verify(discarded).dispose();
            verify(bin).dispose();
            verify(sinks.constructed().getFirst().videosink).dispose();
            assertNull(state.pipe);
            assertNull(manager.vc);
            assertEquals(method, selection.current());
            assertEquals(automatic, main.config.isAutomaticCapturePending());
            lifecycle.pipelineStopping = false;
            lifecycle.pipelineStarting = true;
            main.RUNNING = true;
            tick();
            verify(state.pipe).play();
            if (automatic) {
                var probing = state.pipe;
                manager.stopCapture();
                tick();
                verify(probing).dispose();
                assertNotSame(probing, state.pipe);
                assertEquals(method, selection.current());
                verify(state.pipe).play();
            }
            portal.verify(() -> WaylandPortal.open(eq(main), any()), times(1));
        } finally {
            GStreamerGrabber.ledMatrix = previousMatrix;
        }
    }

    /**
     * Verifies cancellation suspends retries, does not consume the last watchdog
     * attempt or advance AUTO, and allows a new request after Stop and Start.
     *
     * @param automatic whether the automatic backend probe is pending
     * @throws ReflectiveOperationException if the automatic probe cannot be installed
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void cancelledChooserWaitsForExplicitRestart(boolean automatic) throws ReflectiveOperationException {
        main.config = new Configuration();
        main.RUNNING = true;
        main.guiManager = mock(GuiManager.class);
        var selection = configureSelection(automatic);
        var method = selection.current();
        for (int i = 1; i < Constants.MAX_PIPELINE_RESTARTS; i++) {
            assertFalse(failures.reachedLimit(main.profileArg, method.name()));
        }
        try (var singleton = mockStatic(MainSingleton.class); var grabbers = mockStatic(GrabberSingleton.class);
             var managers = mockStatic(ManagerSingleton.class); var os = mockStatic(NativeExecutor.class);
             var portal = mockStatic(WaylandPortal.class); var ui = mockStatic(GuiManager.class);
             var factories = mockStatic(ElementFactory.class); var storage = mockConstruction(StorageManager.class)) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            grabbers.when(GrabberSingleton::getInstance).thenReturn(state);
            managers.when(ManagerSingleton::getInstance).thenReturn(new ManagerSingleton());
            os.when(NativeExecutor::isLinux).thenReturn(true);
            factories.when(() -> ElementFactory.find(anyString())).thenReturn(mock(ElementFactory.class));
            portal.when(() -> WaylandPortal.open(eq(main), any())).thenThrow(new CancellationException());
            var stop = new AtomicReference<Runnable>();
            ui.when(() -> GuiManager.runLater(any())).thenAnswer(call -> {
                stop.set(call.getArgument(0));
                return null;
            });
            manager.runCaptureTask(this::tick);
            manager.runCaptureTask(this::tick);
            portal.verify(() -> WaylandPortal.open(eq(main), any()), times(1));
            stop.get().run();
            verify(main.guiManager).stopCapturingThreads(true);
            assertEquals(method, selection.current());
            assertEquals(automatic, main.config.isAutomaticCapturePending());
            assertTrue(storage.constructed().isEmpty());
            assertTrue(failures.reachedLimit(main.profileArg, method.name()));
            manager.cancelPendingWaylandRequest();
            manager.runCaptureTask(this::tick);
            portal.verify(() -> WaylandPortal.open(eq(main), any()), times(2));
        }
    }

    /** Checks portal unavailability is retried without triggering the compatibility fallback. */
    @Test
    void portalFailureDoesNotCountAsBackendFailure() {
        main.RUNNING = true;
        main.config = new Configuration();
        main.config.setCaptureMethod(METHOD);
        try (var os = mockStatic(NativeExecutor.class); var grabbers = mockStatic(GrabberSingleton.class);
             var pipeline = mockStatic(PipelineManager.class); var storage = mockConstruction(StorageManager.class)) {
            os.when(NativeExecutor::isLinux).thenReturn(true);
            grabbers.when(GrabberSingleton::getInstance).thenReturn(state);
            pipeline.when(() -> PipelineManager.getLinuxPipelineParams(any()))
                    .thenThrow(new WaylandPortal.Failure(new IOException()));
            for (int i = 0; i < Constants.MAX_PIPELINE_RESTARTS; i++) {
                assertThrows(WaylandPortal.Failure.class, () -> manager.restartCapturePipeline(main, failures, "pipeNull"));
            }
            assertTrue(storage.constructed().isEmpty());
            os.verify(() -> NativeExecutor.restartNativeInstance(any()), never());
        }
    }

    /**
     * Provides a session with distinct descriptor and stream values.
     *
     * @param id simulated PipeWire node
     * @param fd simulated PipeWire descriptor
     * @return live portal session
     */
    private WaylandPortal session(int id, int fd) {
        var session = mock(WaylandPortal.class);
        when(session.isValid()).thenReturn(true);
        when(session.getDetails()).thenReturn(new PipelineManager.XdgStreamDetails(id, new FileDescriptor(fd)));
        return session;
    }

    /**
     * Checks that normal restarts reuse a valid stream, while a session revoked
     * during sleep or a silent stall requires a fresh descriptor and pipeline.
     *
     * @param revoked whether the portal explicitly revoked the original session
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void renewsOnlyRevokedOrPersistentlyStalledStream(boolean revoked) throws ReflectiveOperationException {
        main.RUNNING = true;
        main.headlessMode = true;
        main.config = new Configuration();
        main.config.setCaptureMethod(METHOD);
        var first = session(101, 11);
        var second = session(202, 22);
        var descriptions = new ArrayList<String>();
        var previousMatrix = GStreamerGrabber.ledMatrix;
        try (var singleton = mockStatic(MainSingleton.class); var grabbers = mockStatic(GrabberSingleton.class);
             var managers = mockStatic(ManagerSingleton.class); var os = mockStatic(NativeExecutor.class);
             var factories = mockStatic(ElementFactory.class); var elements = mockStatic(Element.class);
             var parser = mockStatic(GrabberManager.class); var portal = mockStatic(WaylandPortal.class);
             var storage = mockConstruction(StorageManager.class);
             var pipelines = mockConstruction(Pipeline.class, (pipe, _) -> pendingPlayback(pipe));
             var sinks = mockConstruction(GStreamerGrabber.class, (sink, _) -> {
                 sink.videosink = mock(AppSink.class);
                 when(sink.getElement()).thenReturn(sink.videosink);
                 when(sink.getCaptureProfile()).thenReturn(main.profileArg);
                 when(sink.getCaptureMethod()).thenReturn(METHOD);
             })) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            grabbers.when(GrabberSingleton::getInstance).thenReturn(state);
            managers.when(ManagerSingleton::getInstance).thenReturn(new ManagerSingleton());
            os.when(NativeExecutor::isLinux).thenReturn(true);
            factories.when(() -> ElementFactory.find(anyString())).thenReturn(mock(ElementFactory.class));
            elements.when(() -> Element.linkMany(any(Element[].class))).thenReturn(true);
            portal.when(() -> WaylandPortal.open(eq(main), any())).thenReturn(first, second);
            parser.when(() -> GrabberManager.parseCaptureBin(anyString())).thenAnswer(call -> {
                descriptions.add(call.getArgument(0));
                return mock(Bin.class);
            });
            tick();
            manager.restartCapturePipeline(main, failures, "notPlaying");
            verify(first, never()).close();
            assertEquals(1, descriptions.size());
            if (revoked) {
                main.RUNNING = false;
                when(first.isValid()).thenReturn(false);
                tick();
                assertNull(state.pipe);
                assertEquals(1, descriptions.size());
                main.RUNNING = true;
                tick();
            } else {
                for (int i = 1; i <= Constants.MAX_PIPELINE_RESTARTS / 2; i++) {
                    expirePlaybackStart();
                    tick();
                    tick();
                }
            }
            var order = inOrder(pipelines.constructed().getFirst(), first);
            order.verify(pipelines.constructed().getFirst()).dispose();
            order.verify(first).close();
            assertEquals(2, descriptions.size());
            assertTrue(descriptions.getFirst().contains("fd=11 path=101"));
            assertTrue(descriptions.getLast().contains("fd=22 path=202"));
            assertEquals(2, sinks.constructed().size());
            manager.restartCapturePipeline(main, failures, "notPlaying");
            if (!revoked) {
                for (int i = Constants.MAX_PIPELINE_RESTARTS / 2 + 1; i < Constants.MAX_PIPELINE_RESTARTS; i++) {
                    manager.restartCapturePipeline(main, failures, "tooManyRetries");
                }
                assertEquals(1, storage.constructed().size());
                os.verify(() -> NativeExecutor.restartNativeInstance(main.profileArg));
            }
            portal.verify(() -> WaylandPortal.open(eq(main), any()), times(2));
            verify(second, never()).close();
            manager.shutdownCaptureScheduler();
            manager.shutdownCaptureScheduler();
            verify(second).close();
        } finally {
            GStreamerGrabber.ledMatrix = previousMatrix;
        }
    }
}
