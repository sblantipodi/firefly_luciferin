/*
  AutomaticCaptureRecoveryTest.java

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

import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.NativeExecutor;
import org.dpsoftware.config.Configuration;
import org.dpsoftware.config.Constants;
import org.dpsoftware.config.Enums;
import org.dpsoftware.config.InstanceConfigurer;
import org.dpsoftware.gui.elements.DisplayInfo;
import org.dpsoftware.managers.DisplayManager;
import org.dpsoftware.managers.ManagerSingleton;
import org.dpsoftware.managers.PipelineManager;
import org.dpsoftware.managers.StorageManager;
import org.dpsoftware.utilities.CaptureDeviceUtilities;
import org.freedesktop.gstreamer.*;
import org.freedesktop.gstreamer.elements.AppSink;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AutomaticCaptureRecoveryTest {
    /** Verifies Windows desktop fallback with and without AWT screen capture support. */
    @Test
    void windowsFallbackUsesRobotOnlyWhenAwtCanCapture() {
        for (var method : List.of(Configuration.CaptureMethod.DDUPL_DX11, Configuration.CaptureMethod.DDUPL_DX12)) {
            assertEquals(Configuration.CaptureMethod.CPU, method.compatibilityFallback(false));
            assertEquals(Configuration.CaptureMethod.WinAPI, method.compatibilityFallback(true));
        }
    }

    /** Verifies that an old pipeline cannot overwrite the settings for the next capture session. */
    @ParameterizedTest
    @CsvSource({"Other,PIPEWIREXDG_OPENGL", "Cinema,USB_VIDEO"})
    void ignoresSupersededPipeline(String activeProfile, String activeMethod) throws Exception {
        MainSingleton main = new MainSingleton();
        main.profileArg = activeProfile;
        main.config = new Configuration();
        main.config.setCaptureMethod(activeMethod);
        var manager = new GrabberManager();
        try (var storage = mockConstruction(StorageManager.class); var launcher = mockStatic(NativeExecutor.class)) {
            manager.restartWithCompatibleCapture(main, "Cinema", "PIPEWIREXDG_OPENGL", true);
            assertTrue(storage.constructed().isEmpty());
            launcher.verifyNoInteractions();
        }
    }

    /**
     * Checks the saved profile at the instant the watchdog requests the replacement process.
     *
     * @param method failing capture method
     * @param savedMethod method already on disk when the watchdog runs
     * @param fallback expected method after the watchdog runs
     * @param directory isolated profile directory
     */
    @ParameterizedTest
    @CsvSource({"PIPEWIREXDG_OPENGL,PIPEWIREXDG_OPENGL,PIPEWIREXDG", "PIPEWIREXDG_NVIDIA,PIPEWIREXDG_NVIDIA,PIPEWIREXDG",
            "XIMAGESRC_NVIDIA,XIMAGESRC_NVIDIA,XIMAGESRC", "USB_VIDEO_AMD_HIP,USB_VIDEO_AMD_HIP,USB_VIDEO",
            "WIN_USB_VIDEO,WIN_USB_VIDEO,WIN_USB_VIDEO", "AVFVIDEOSRC,AVFVIDEOSRC,AVFVIDEOSRC",
            "PIPEWIREXDG_OPENGL,USB_VIDEO_NVIDIA,USB_VIDEO_NVIDIA", "PIPEWIREXDG_OPENGL,AUTO,AUTO"})
    void watchdogPersistsFallbackBeforeRestart(String method, String savedMethod, String fallback, @TempDir Path directory) throws Exception {
        MainSingleton main = new MainSingleton();
        main.whoAmI = 2;
        main.profileArg = "Cinema";
        main.headlessMode = true;
        main.RUNNING = true;
        main.config = new Configuration();
        main.config.setCaptureMethod(method);
        Path profile = directory.resolve("2_Cinema.yaml");
        String original = "captureMethod: " + savedMethod + "\nextraSetting: retained\n";
        Files.writeString(profile, original);
        GrabberSingleton state = new GrabberSingleton();
        state.pipe = mock(Pipeline.class);
        GrabberManager manager = new GrabberManager();
        manager.vc = mock(GStreamerGrabber.class);
        when(manager.vc.getCaptureProfile()).thenReturn(main.profileArg);
        when(manager.vc.getCaptureMethod()).thenReturn(method);
        try (var singleton = mockStatic(MainSingleton.class); var grabbers = mockStatic(GrabberSingleton.class);
             var paths = mockStatic(InstanceConfigurer.class); var launcher = mockStatic(NativeExecutor.class)) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            grabbers.when(GrabberSingleton::getInstance).thenReturn(state);
            paths.when(InstanceConfigurer::getConfigPath).thenReturn(directory.toString());
            launcher.when(() -> NativeExecutor.restartNativeInstance("Cinema")).thenAnswer(invocation -> {
                var saved = new YAMLMapper().readTree(profile.toFile());
                assertEquals(fallback, saved.path("captureMethod").asText());
                assertEquals("retained", saved.path("extraSetting").asText());
                return null;
            });
            var failures = new GrabberManager.CaptureFailures();
            for (int i = 1; i < Constants.MAX_PIPELINE_RESTARTS; i++) {
                manager.restartCapturePipeline(main, failures, "notPlaying");
            }
            launcher.verifyNoInteractions();
            assertEquals(original, Files.readString(profile));
            manager.restartCapturePipeline(main, failures, "notPlaying");
            launcher.verify(() -> NativeExecutor.restartNativeInstance("Cinema"));
        }
    }

    /**
     * Simulates a watchdog pause with stale FPS data and checks the profile after exhausted retries.
     *
     * @param mqttEnabled whether the current profile uses MQTT
     * @param directory   isolated profile directory
     * @throws Exception if the test profile cannot be written or read
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void watchdogRestartsAfterSuspendWithoutChangingDirectXCapture(boolean mqttEnabled, @TempDir Path directory) throws Exception {
        MainSingleton main = new MainSingleton();
        main.whoAmI = 2;
        main.profileArg = "Cinema";
        main.RUNNING = true;
        main.headlessMode = true;
        main.config = new Configuration();
        main.config.setMqttEnable(mqttEnabled);
        main.config.setCaptureMethod(Configuration.CaptureMethod.DDUPL_DX12.name());
        Path profile = directory.resolve("2_Cinema.yaml");
        String original = "captureMethod: DDUPL_DX12\nextraSetting: retained\n";
        Files.writeString(profile, original);
        var state = new GrabberSingleton();
        state.pipe = mock(Pipeline.class);
        var manager = new GrabberManager();
        manager.vc = mock(GStreamerGrabber.class);
        when(manager.vc.getCaptureProfile()).thenReturn(main.profileArg);
        when(manager.vc.getCaptureMethod()).thenReturn(main.config.getCaptureMethod());
        var managers = new ManagerSingleton();
        managers.pipelineStarting = true; // Keep the mocked pipeline available for all retries.
        var failures = new GrabberManager.CaptureFailures();
        var retries = new AtomicInteger();
        var missing = new AtomicReference<String>();
        var missingTicks = new AtomicInteger();
        Runnable tick = () -> manager.checkCapturePipeline(main, failures, retries, missing, missingTicks);
        try (var singleton = mockStatic(MainSingleton.class); var grabbers = mockStatic(GrabberSingleton.class);
             var services = mockStatic(ManagerSingleton.class); var launcher = mockStatic(NativeExecutor.class);
             var paths = mockStatic(InstanceConfigurer.class); var displays = mockConstruction(DisplayManager.class,
                (display, _) -> when(display.getDisplayInfo(anyInt())).thenReturn(mock(DisplayInfo.class)))) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            grabbers.when(GrabberSingleton::getInstance).thenReturn(state);
            services.when(ManagerSingleton::getInstance).thenReturn(managers);
            paths.when(InstanceConfigurer::getConfigPath).thenReturn(directory.toString());
            main.FPS_PRODUCER_COUNTER = 7;
            manager.recordWatchdogTick(true, main.FPS_PRODUCER_COUNTER, System.currentTimeMillis() - TimeUnit.SECONDS.toMillis(61));
            tick.run();
            tick.run();
            main.FPS_PRODUCER_COUNTER = 0;
            for (int i = 1; i < Constants.MAX_PIPELINE_RESTARTS; i++) {
                tick.run();
            }
            launcher.verify(() -> NativeExecutor.restartNativeInstance(any()), never());
            tick.run();
            launcher.verify(() -> NativeExecutor.restartNativeInstance(main.profileArg));
            assertEquals(original, Files.readString(profile));
            assertEquals(Configuration.CaptureMethod.DDUPL_DX12.name(), main.config.getCaptureMethod());
        }
    }

    /**
     * Checks that a short pause, new frames or a new capture session allow the normal fallback.
     *
     * @param pauseMillis time between watchdog ticks in milliseconds
     * @param freshFrames producer count after the first post-pause tick
     * @param stopped     whether capture was stopped and started again
     * @throws Exception if the fallback write cannot be verified
     */
    @ParameterizedTest
    @CsvSource({"60000,0,false", "60001,1,false", "60001,0,true"})
    void watchdogAllowsFallbackOutsideResumeRecovery(long pauseMillis, int freshFrames, boolean stopped) throws Exception {
        var main = new MainSingleton();
        main.profileArg = "Cinema";
        main.config = new Configuration();
        var method = Configuration.CaptureMethod.DDUPL_DX11;
        main.config.setCaptureMethod(method.name());
        var manager = new GrabberManager();
        manager.recordWatchdogTick(true, 0, 1000);
        manager.recordWatchdogTick(true, 0, 1000 + pauseMillis);
        if (stopped) manager.stopCapture();
        manager.recordWatchdogTick(true, freshFrames, 1500 + pauseMillis);
        try (var storage = mockConstruction(StorageManager.class); var launcher = mockStatic(NativeExecutor.class)) {
            manager.restartWithCompatibleCapture(main, main.profileArg, method.name(), true);
            verify(storage.constructed().getFirst()).writeCaptureFallback(eq(main.profileArg), eq(method), any());
            launcher.verify(() -> NativeExecutor.restartNativeInstance(main.profileArg));
        }
    }

    @ParameterizedTest
    @CsvSource({"Previous,PIPEWIREXDG_NVIDIA", "Cinema,PIPEWIREXDG_OPENGL"})
    void startupFailuresTriggerFallbackForTheFailingProfileAndMethod(String previousProfile, String previousMethod,
                                                                     @TempDir Path directory) throws Exception {
        MainSingleton main = new MainSingleton();
        main.whoAmI = 2;
        main.RUNNING = true;
        main.headlessMode = true;
        main.config = new Configuration();
        main.profileArg = previousProfile;
        main.config.setCaptureMethod(previousMethod);
        Path profile = directory.resolve("2_Cinema.yaml");
        String original = "captureMethod: PIPEWIREXDG_NVIDIA\nextraSetting: retained\n";
        Files.writeString(profile, original);

        var manager = new GrabberManager();
        var failures = new GrabberManager.CaptureFailures();
        var retries = new AtomicInteger();
        var missing = new AtomicReference<String>();
        var missingTicks = new AtomicInteger();
        var unavailable = new PipelineManager.MissingCaptureElementException("nvcodec", null);
        try (var singleton = mockStatic(MainSingleton.class); var grabbers = mockStatic(GrabberSingleton.class);
             var managers = mockStatic(ManagerSingleton.class); var launcher = mockStatic(NativeExecutor.class);
             var paths = mockStatic(InstanceConfigurer.class); var pipelines = mockStatic(PipelineManager.class)) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            grabbers.when(GrabberSingleton::getInstance).thenReturn(new GrabberSingleton());
            managers.when(ManagerSingleton::getInstance).thenReturn(new ManagerSingleton());
            launcher.when(NativeExecutor::isLinux).thenReturn(true);
            paths.when(InstanceConfigurer::getConfigPath).thenReturn(directory.toString());
            pipelines.when(() -> PipelineManager.getLinuxPipelineParams(any())).thenThrow(unavailable);
            Runnable attempt = () -> manager.checkCapturePipeline(main, failures, retries, missing, missingTicks);

            assertSame(unavailable, assertThrows(PipelineManager.MissingCaptureElementException.class, attempt::run));
            main.profileArg = "Cinema";
            main.config.setCaptureMethod("PIPEWIREXDG_NVIDIA");
            for (int i = 1; i < Constants.MAX_PIPELINE_RESTARTS; i++) {
                assertThrows(PipelineManager.MissingCaptureElementException.class, attempt::run);
            }
            launcher.verify(() -> NativeExecutor.restartNativeInstance(any()), never());
            assertEquals(original, Files.readString(profile));
            assertThrows(PipelineManager.MissingCaptureElementException.class, attempt::run);
            launcher.verify(() -> NativeExecutor.restartNativeInstance("Cinema"));
            var saved = new YAMLMapper().readTree(profile.toFile());
            assertEquals("PIPEWIREXDG", saved.path("captureMethod").asText());
            assertEquals("retained", saved.path("extraSetting").asText());
        }
    }

    /**
     * Checks that an unreadable profile prevents a relaunch with the failing method.
     *
     * @param directory isolated configuration directory without a profile
     */
    @Test
    void watchdogSkipsRelaunchWhenProfileCannotBeSaved(@TempDir Path directory) throws Exception {
        MainSingleton main = new MainSingleton();
        main.whoAmI = 1;
        main.config = new Configuration();
        main.config.setCaptureMethod("PIPEWIREXDG_OPENGL");
        try (var singleton = mockStatic(MainSingleton.class); var paths = mockStatic(InstanceConfigurer.class);
             var launcher = mockStatic(NativeExecutor.class)) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            paths.when(InstanceConfigurer::getConfigPath).thenReturn(directory.toString());
            GrabberManager manager = new GrabberManager();
            manager.restartWithCompatibleCapture(main, main.profileArg, main.config.getCaptureMethod(), true);
            launcher.verifyNoInteractions();
        }
    }

    /**
     * Verifies that non-NVIDIA and unrecognized capture methods skip NVRTC discovery.
     *
     * @param method configured capture method name, which may be null or empty
     */
    @ParameterizedTest
    @EnabledOnOs(OS.LINUX)
    @NullAndEmptySource
    @ValueSource(strings = {"PIPEWIREXDG", "PIPEWIREXDG_AMD_INTEL", "PIPEWIREXDG_AMD_HIP", "PIPEWIREXDG_OPENGL", "legacy"})
    void nonNvidiaCaptureSkipsCudaDiscovery(String method) {
        MainSingleton main = new MainSingleton();
        main.config = new Configuration();
        main.config.setCaptureMethod(method);
        String previousLibraryPath = System.getProperty(Constants.JNA_LIB_PATH);
        try (var singleton = mockStatic(MainSingleton.class); var cuda = mockStatic(LinuxCudaRuntime.class)) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            ImageProcessor.initGStreamerLibraryPaths();
            cuda.verifyNoInteractions();
        } finally {
            if (previousLibraryPath == null) {
                System.clearProperty(Constants.JNA_LIB_PATH);
            } else {
                System.setProperty(Constants.JNA_LIB_PATH, previousLibraryPath);
            }
        }
    }

    /**
     * Verifies that a native parse error leaves GStreamer able to parse the next capture bin.
     */
    @Test
    @EnabledIfSystemProperty(named = "luciferin.gstreamerTests", matches = "true")
    void parseErrorReleasesPartialBinAndAllowsTheNextPipeline() {
        Gst.init();
        for (String invalid : List.of("luciferinmissingelement", "identity ! luciferinmissingelement")) {
            IllegalStateException error = assertThrows(IllegalStateException.class, () -> GrabberManager.parseCaptureBin(invalid));
            assertTrue(error.getMessage().contains("luciferinmissingelement"));
        }
        try (var bin = GrabberManager.parseCaptureBin("identity ! queue")) {
            assertNotNull(bin);
        }
    }

    /**
     * Verify that a watchdog restart stops frame generation and reapplies the capture caps
     * before replaying the pipeline with the same grabber.
     *
     * @throws Exception if the watchdog restart method cannot be invoked via reflection
     */
    @Test
    void watchdogStopsFrameGenerationBeforeReplayingTheExistingPipeline() throws Exception {
        MainSingleton main = new MainSingleton();
        main.headlessMode = true;
        main.RUNNING = true;
        GrabberSingleton state = new GrabberSingleton();
        Pipeline pipeline = mock(Pipeline.class);
        state.pipe = pipeline;
        GStreamerGrabber grabber = mock(GStreamerGrabber.class);
        GrabberManager manager = new GrabberManager();
        manager.vc = grabber;
        var failures = new GrabberManager.CaptureFailures();

        try (var grabbers = mockStatic(GrabberSingleton.class)) {
            grabbers.when(GrabberSingleton::getInstance).thenReturn(state);
            manager.restartCapturePipeline(main, failures, "tooManyRetries");
        }

        var lifecycle = inOrder(pipeline, grabber);
        lifecycle.verify(pipeline).stop();
        lifecycle.verify(grabber).stopFrameGeneration();
        lifecycle.verify(grabber).configureCaptureCaps();
        lifecycle.verify(pipeline).play();
        assertSame(grabber, manager.vc);
    }

    /**
     * Check the source caps sent to GStreamer when a live quality change races with pipeline disposal.
     */
    @ParameterizedTest
    @CsvSource({"USB_VIDEO,true", "USB_VIDEO_OPENGL,true", "USB_VIDEO_OPENGL,false", "WIN_USB_VIDEO,false"})
    void qualityChangeRebuildsUsbSourceWithCurrentCaps(Configuration.CaptureMethod method, boolean disposed) {
        MainSingleton main = new MainSingleton();
        main.headlessMode = true;
        main.RUNNING = true;
        main.config = new Configuration();
        main.config.setCaptureMethod(method.name());
        main.config.setScreenResX(3840);
        main.config.setScreenResY(2160);
        main.config.setOsScaling(100);
        var device = new CaptureDeviceUtilities.CaptureDevice("/dev/video0", "USB capture", 0);
        var mjpeg = new CaptureDeviceUtilities.PixelFormat("MJPG");
        var fair = new CaptureDeviceUtilities.Resolution(960, 540);
        var source = new CaptureDeviceUtilities.Resolution(3840, 2160);
        fair.getFps().add(60);
        source.getFps().add(30);
        mjpeg.getResolutions().addAll(List.of(fair, source));
        device.getFormats().add(mjpeg);
        var state = new GrabberSingleton();
        var manager = new GrabberManager();
        var failures = new GrabberManager.CaptureFailures();
        var descriptions = new ArrayList<String>();
        var previousMatrix = GStreamerGrabber.ledMatrix;
        boolean windows = method == Configuration.CaptureMethod.WIN_USB_VIDEO;
        try (var singleton = mockStatic(MainSingleton.class); var grabbers = mockStatic(GrabberSingleton.class);
             var os = mockStatic(NativeExecutor.class); var devices = mockStatic(CaptureDeviceUtilities.class, CALLS_REAL_METHODS);
             var factories = mockStatic(ElementFactory.class); var elements = mockStatic(Element.class);
             var parser = mockStatic(GrabberManager.class); var pipelines = mockConstruction(Pipeline.class);
             var sinks = mockConstruction(GStreamerGrabber.class, (sink, _) -> {
                 sink.videosink = mock(AppSink.class);
                 when(sink.getElement()).thenReturn(sink.videosink);
             })) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            grabbers.when(GrabberSingleton::getInstance).thenReturn(state);
            os.when(NativeExecutor::isWindows).thenReturn(windows);
            os.when(NativeExecutor::isLinux).thenReturn(!windows);
            devices.when(CaptureDeviceUtilities::discover).thenReturn(List.of(device));
            factories.when(() -> ElementFactory.find(anyString())).thenReturn(mock(ElementFactory.class));
            elements.when(() -> Element.linkMany(any(Element[].class))).thenReturn(true);
            parser.when(() -> GrabberManager.parseCaptureBin(anyString())).thenAnswer(invocation -> {
                descriptions.add(invocation.getArgument(0));
                return mock(Bin.class);
            });

            main.config.setResamplingFactor(Enums.ResamplingFactor.FAIR.getResamplingFactorValue());
            main.config.setCaptureDevice(CaptureDeviceUtilities.findPixelFormat(device.getFriendlyName(), main.config));
            manager.restartCapturePipeline(main, failures, "pipeNull");
            assertTrue(descriptions.getFirst().contains("image/jpeg,width=960,height=540,framerate=60/1"));
            if (disposed) {
                // The capture scheduler can dispose the stopped pipeline before the delayed restart.
                state.pipe = null;
                manager.bin = null;
                manager.vc = null;
            }
            main.config.setResamplingFactor(Enums.ResamplingFactor.NATIVE.getResamplingFactorValue());
            main.config.setCaptureDevice(CaptureDeviceUtilities.findPixelFormat(device.getFriendlyName(), main.config));
            manager.restartCapturePipeline(main, failures, disposed ? "pipeNull" : "notPlaying");
            assertEquals(2, descriptions.size());
            if (!disposed) {
                verify(pipelines.constructed().getFirst()).dispose();
                verify(sinks.constructed().getFirst()).stopFrameGeneration();
            }
            assertTrue(descriptions.getLast().contains("image/jpeg,width=3840,height=2160,framerate=30/1"), descriptions::getLast);
            if (method == Configuration.CaptureMethod.USB_VIDEO_OPENGL) {
                assertTrue(descriptions.getFirst().contains("GLMemory),width=480,height=270,"));
                assertTrue(descriptions.getLast().contains("GLMemory),width=3840,height=2160,"));
            }
            manager.restartCapturePipeline(main, failures, "tooManyRetries");
            assertEquals(2, pipelines.constructed().size());
            verify(sinks.constructed().getLast()).configureCaptureCaps();
        } finally {
            GStreamerGrabber.ledMatrix = previousMatrix;
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void missingSourceIsPublishedAndClearedWhenCaptureResumes(boolean headless) throws Exception {
        MainSingleton main = new MainSingleton();
        main.headlessMode = headless;
        main.RUNNING = true;
        main.config = new Configuration();
        main.config.setCaptureMethod(Configuration.CaptureMethod.WIN_USB_VIDEO.name());
        GrabberSingleton state = new GrabberSingleton();
        try (var singleton = mockStatic(MainSingleton.class);
             var managers = mockStatic(ManagerSingleton.class);
             var grabbers = mockStatic(GrabberSingleton.class)) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            managers.when(ManagerSingleton::getInstance).thenReturn(new ManagerSingleton());
            grabbers.when(GrabberSingleton::getInstance).thenReturn(state);
            GrabberManager grabber = new GrabberManager();
            var missing = new AtomicReference<String>();
            var ticks = new AtomicInteger();
            var failures = new GrabberManager.CaptureFailures();
            for (int i = 1; i < Constants.MAX_PIPELINE_RESTARTS; i++) {
                assertFalse(failures.reachedLimit(main.profileArg, main.config.getCaptureMethod()));
            }
            for (int i = 0; i < 4; i++) {
                grabber.checkCapturePipeline(main, failures, new AtomicInteger(), missing, ticks);
                assertNotNull(state.unavailableCaptureSource);
                assertEquals(missing.get(), state.unavailableCaptureSource);
            }
            main.FPS_PRODUCER_COUNTER = 1;
            grabber.checkCapturePipeline(main, failures, new AtomicInteger(), missing, ticks);
            assertNull(state.unavailableCaptureSource);
            assertFalse(failures.reachedLimit(main.profileArg, main.config.getCaptureMethod()));
            assertNull(missing.get());
        }
    }

    @Test
    void reconnectingUsbSourceClearsPublishedWarning() throws Exception {
        MainSingleton main = new MainSingleton();
        main.config = new Configuration();
        main.bundle = ResourceBundle.getBundle("messagebundle", Locale.ENGLISH);
        main.config.setCaptureMethod(Configuration.CaptureMethod.WIN_USB_VIDEO.name());
        var device = new CaptureDeviceUtilities.CaptureDevice("/dev/video0", "USB capture", 0);
        main.config.setCaptureDevice(new CaptureDeviceUtilities.BestCaptureFormat(device,
                new CaptureDeviceUtilities.PixelFormat("MJPG"), new CaptureDeviceUtilities.Resolution(1920, 1080)));
        GrabberSingleton state = new GrabberSingleton();
        try (var singleton = mockStatic(MainSingleton.class);
             var grabbers = mockStatic(GrabberSingleton.class);
             var devices = mockStatic(CaptureDeviceUtilities.class)) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            grabbers.when(GrabberSingleton::getInstance).thenReturn(state);
            devices.when(CaptureDeviceUtilities::discover).thenReturn(List.of(), List.of(device));
            GrabberManager grabber = new GrabberManager();
            Method check = GrabberManager.class.getDeclaredMethod("getUnavailableCaptureSource");
            check.setAccessible(true);
            assertNotNull(check.invoke(grabber));
            assertTrue(state.unavailableCaptureSource.startsWith("USB video device: "));
            assertNull(check.invoke(grabber));
            assertNull(state.unavailableCaptureSource);
        }
    }

    @Test
    void missingUsbSourceDoesNotConsumeCandidates() throws Exception {
        MainSingleton main = new MainSingleton();
        main.RUNNING = true;
        main.config = new Configuration();
        main.config.setAutomaticCapturePending(true);
        ManagerSingleton manager = new ManagerSingleton();
        try (MockedStatic<MainSingleton> singleton = mockStatic(MainSingleton.class);
             MockedStatic<ManagerSingleton> managers = mockStatic(ManagerSingleton.class);
             MockedStatic<GrabberSingleton> grabbers = mockStatic(GrabberSingleton.class)) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            managers.when(ManagerSingleton::getInstance).thenReturn(manager);
            GrabberSingleton state = new GrabberSingleton();
            grabbers.when(GrabberSingleton::getInstance).thenReturn(state);
            GrabberManager grabber = new GrabberManager();
            CaptureMethodSelection selection = new CaptureMethodSelection(false, false, false, true);
            Field field = GrabberManager.class.getDeclaredField("captureSelection");
            field.setAccessible(true);
            field.set(grabber, selection);
            Method probe = GrabberManager.class.getDeclaredMethod("probeCaptureMethod", MainSingleton.class);
            probe.setAccessible(true);
            for (int i = 0; i < 8; i++) {
                probe.invoke(grabber, main);
            }
            assertSame(selection, field.get(grabber));
            assertEquals(Configuration.CaptureMethod.USB_VIDEO_NVIDIA, selection.current());
            assertTrue(main.config.isAutomaticCapturePending());
            assertNotNull(state.unavailableCaptureSource);
        }
    }

    @Test
    void startupExceptionAllowsLaterWatchdogTicks() throws Exception {
        GrabberSingleton state = new GrabberSingleton();
        try (MockedStatic<GrabberSingleton> singleton = mockStatic(GrabberSingleton.class)) {
            singleton.when(GrabberSingleton::getInstance).thenReturn(state);
            GrabberManager grabber = new GrabberManager();
            assertDoesNotThrow(() -> grabber.runCaptureTask(() -> {
                throw new PipelineManager.MissingCaptureElementException("cudascalea",
                        new IllegalArgumentException("No such GStreamer factory"));
            }));
            AtomicInteger attempts = new AtomicInteger();
            grabber.runCaptureTask(attempts::incrementAndGet);
            assertEquals(0, attempts.get());
            // Advance past the backoff without making the test sleep.
            Field retry = GrabberManager.class.getDeclaredField("captureRetryAfter");
            retry.setAccessible(true);
            retry.setLong(grabber, System.nanoTime() - 1);
            grabber.runCaptureTask(attempts::incrementAndGet);
            assertEquals(1, attempts.get());
        }
    }
}
