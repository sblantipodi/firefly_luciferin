/*
  WaylandPortalTest.java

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
import javafx.application.Platform;
import javafx.scene.control.Alert;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.NativeExecutor;
import org.dpsoftware.config.Configuration;
import org.dpsoftware.config.InstanceConfigurer;
import org.dpsoftware.gui.GuiManager;
import org.dpsoftware.managers.DisplayManager;
import org.dpsoftware.utilities.CommonUtility;
import org.freedesktop.dbus.DBusPath;
import org.freedesktop.dbus.FileDescriptor;
import org.freedesktop.dbus.connections.impl.DBusConnection;
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder;
import org.freedesktop.dbus.interfaces.DBusSigHandler;
import org.freedesktop.dbus.messages.DBusSignal;
import org.freedesktop.dbus.types.UInt32;
import org.freedesktop.dbus.types.Variant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Timeout(10)
class WaylandPortalTest {
    private static final String SESSION = "/session/1";
    private static final String CREATE = "/request/create";
    private static final String SELECT = "/request/select";
    private static final String START = "/request/start";
    private static final String OTHER = "/request/other";
    private static final String HANDLE_TOKEN = "handle_token";
    private static final String SESSION_HANDLE = "session_handle";
    private static final String RESTORE_TOKEN = "restore_token";
    private static final String STREAMS = "streams";
    private static final int SUCCESS = 0;
    private static final int CANCELLED = 1;
    private static final int ERROR = 2;

    private final MainSingleton main = new MainSingleton();
    private final DBusConnection bus = mock(DBusConnection.class);
    private final DbusScreenCast portal = mock(DbusScreenCast.class);
    private final AutoCloseable listener = mock(AutoCloseable.class);
    private final List<DBusSigHandler<DBusSignal>> handlers = new ArrayList<>();
    private final Set<Object> tokens = new HashSet<>();
    private final Map<String, Variant<?>> result = new HashMap<>();
    private MockedStatic<DBusConnectionBuilder> builders;
    private MockedStatic<NativeExecutor> os;

    /**
     * Simulates synchronous signal delivery before the proxy returns the request path.
     *
     * @throws Exception if a simulated bus call fails
     */
    @BeforeEach
    void preparePortal() throws Exception {
        main.config = new Configuration();
        main.headlessMode = true;
        builders = mockStatic(DBusConnectionBuilder.class);
        os = mockStatic(NativeExecutor.class);
        os.when(NativeExecutor::isWayland).thenReturn(true);
        var builder = mock(DBusConnectionBuilder.class);
        builders.when(DBusConnectionBuilder::forSessionBus).thenReturn(builder);
        when(builder.withShared(false)).thenReturn(builder);
        when(builder.build()).thenReturn(bus);
        when(bus.isConnected()).thenReturn(true);
        when(bus.getRemoteObject(anyString(), anyString(), eq(DbusScreenCast.class))).thenReturn(portal);
        when(bus.addGenericSigHandler(any(), any())).thenAnswer(call -> {
            handlers.add(call.getArgument(1));
            return handlers.size() == 1 ? listener : mock(AutoCloseable.class);
        });
        var streams = mock(Variant.class);
        doReturn(Collections.singletonList(new Object[]{new UInt32(42), Map.of()})).when(streams).getValue();
        result.put(STREAMS, streams);
        when(portal.CreateSession(any())).thenAnswer(call ->
                reply(CREATE, call.getArgument(0), Map.of(SESSION_HANDLE, new Variant<>(SESSION))));
        when(portal.SelectSources(any(), any())).thenAnswer(call -> {
            handlers.getFirst().handle(signal(OTHER, CANCELLED, Map.of()));
            handlers.getFirst().handle(signal(CREATE, ERROR, Map.of()));
            return reply(SELECT, call.getArgument(1), Map.of());
        });
        when(portal.Start(any(), anyString(), any())).thenAnswer(call -> reply(START, call.getArgument(2), result));
        when(portal.OpenPipeWireRemote(any(), any())).thenReturn(new FileDescriptor(12));
    }

    /** Release static mocks even when a test fails. */
    @AfterEach
    void cleanup() {
        os.close();
        builders.close();
    }

    /**
     * Verifies token uniqueness and returns a portal-selected path independent of the token.
     *
     * @param path actual request path
     * @param options request options
     * @param data results of the operation
     * @return request handle
     * @throws Exception if constructing a simulated signal fails
     */
    private DBusPath reply(String path, Map<String, Variant<?>> options, Map<String, Variant<?>> data) throws Exception {
        assertTrue(main.waitingWaylandToken);
        assertTrue(tokens.add(options.get(HANDLE_TOKEN).getValue()));
        handlers.getFirst().handle(signal(path, SUCCESS, data));
        return new DBusPath(path);
    }

    /**
     * Builds a response with the XDG request signature.
     *
     * @param path request path
     * @param code portal status
     * @param data response dictionary
     * @return simulated response signal
     * @throws Exception if the D-Bus message cannot be stubbed
     */
    private DBusSignal signal(String path, int code, Map<String, Variant<?>> data) throws Exception {
        DBusSignal signal = mock(DBusSignal.class);
        when(signal.getPath()).thenReturn(path);
        when(signal.getParameters()).thenReturn(new Object[]{new UInt32(code), data});
        return signal;
    }

    /**
     * Verifies early replies, unrelated cancellations, token rotation and the session lifetime.
     *
     * @param directory isolated profile directory
     * @throws Exception if the simulated bus or configuration write fails
     */
    @Test
    void matchesReturnedPathsAndKeepsOnlyTheSessionAlive(@TempDir Path directory) throws Exception {
        main.profileArg = "Cinema";
        main.config.setScreenCastRestoreToken("old");
        result.put(RESTORE_TOKEN, new Variant<>("replacement"));
        Path original = directory.resolve("1_Cinema.yaml");
        Path other = directory.resolve("1_Office.yaml");
        String settings = "captureMethod: AUTO\nscreenCastRestoreToken: old\ncustomField: retained\n";
        Files.writeString(original, settings);
        Files.writeString(other, settings);
        doAnswer(call -> {
            main.profileArg = "Office";
            main.config = new Configuration();
            return reply(START, call.getArgument(2), result);
        }).when(portal).Start(any(), anyString(), any());
        try (var singleton = mockStatic(MainSingleton.class); var paths = mockStatic(InstanceConfigurer.class)) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            paths.when(InstanceConfigurer::getConfigPath).thenReturn(directory.toString());
            try (var session = WaylandPortal.open(main, () -> false)) {
                assertEquals(3, tokens.size());
                verify(portal).SelectSources(eq(new DBusPath(SESSION)),
                        argThat(options -> "old".equals(options.get(RESTORE_TOKEN).getValue())));
                var saved = new YAMLMapper().readTree(original.toFile());
                assertEquals("replacement", saved.path("screenCastRestoreToken").asText());
                assertEquals("retained", saved.path("customField").asText());
                assertEquals("AUTO", saved.path("captureMethod").asText());
                assertEquals(settings, Files.readString(other));
                assertNull(main.config.getScreenCastRestoreToken());
                assertEquals(42, session.getDetails().streamId());
                assertEquals(12, session.getDetails().fileDescriptor().getIntFileDescriptor());
                assertFalse(main.waitingWaylandToken);
                verify(listener).close();
                verify(bus, never()).close();
                assertTrue(session.isValid());
                handlers.getLast().handle(mock(DBusSignal.class));
                assertFalse(session.isValid());
            }
        }
        verify(bus).close();
    }

    /**
     * Checks cancellation and errors release resources and never reach PipeWire.
     *
     * @param status portal response code
     * @throws Exception if a simulated bus operation fails
     */
    @ParameterizedTest
    @ValueSource(ints = {CANCELLED, ERROR})
    void distinguishesCancellationFromPortalFailure(int status) throws Exception {
        doAnswer(call -> {
            handlers.getFirst().handle(signal(START, status, Map.of()));
            return new DBusPath(START);
        }).when(portal).Start(any(), anyString(), any());
        var failure = assertThrows(RuntimeException.class, () -> WaylandPortal.open(main, () -> false));
        if (status == CANCELLED) assertInstanceOf(CancellationException.class, failure);
        else assertInstanceOf(WaylandPortal.Failure.class, failure);
        assertFalse(main.waitingWaylandToken);
        verify(listener).close();
        verify(bus).close();
        verify(portal, never()).OpenPipeWireRemote(any(), any());
    }

    /**
     * Checks an invalid success payload fails on the controller without hanging it.
     *
     * @throws Exception if bus cleanup fails
     */
    @Test
    void malformedStreamReleasesConnection() throws Exception {
        result.clear();
        assertThrows(WaylandPortal.Failure.class, () -> WaylandPortal.open(main, () -> false));
        verify(bus).close();
        assertFalse(main.waitingWaylandToken);
    }

    /** Checks that a disconnected bus makes an otherwise authorized session unusable. */
    @Test
    void disconnectedBusInvalidatesCachedStream() {
        main.headlessMode = false;
        main.guiManager = mock(GuiManager.class);
        main.config.setScreenCastRestoreToken("saved");
        try (var fx = mockStatic(Platform.class); var session = WaylandPortal.open(main, () -> false)) {
            fx.verifyNoInteractions();
            assertTrue(session.isValid());
            when(bus.isConnected()).thenReturn(false);
            assertFalse(session.isValid());
        }
    }

    /**
     * Verifies that an already active JavaFX thread never queues work and waits on itself.
     *
     * @throws InterruptedException if the test thread is interrupted
     */
    @Test
    void runsDirectlyOnFxThread() throws InterruptedException {
        main.headlessMode = false;
        main.guiManager = mock(GuiManager.class);
        try (var fx = mockStatic(Platform.class); var displays = mockConstruction(DisplayManager.class)) {
            fx.when(Platform::isFxApplicationThread).thenReturn(true);
            WaylandPortal.showChooseDisplayAlert(main, () -> false);
            verify(displays.constructed().getFirst()).displayNumber();
            fx.verify(() -> Platform.runLater(any()), never());
        }
    }

    /** Verifies that an absent signal cannot keep the capture controller waiting forever. */
    @Test
    void missingResponseTimesOut() {
        var session = new WaylandPortal();
        assertThrows(TimeoutException.class, () -> session.response(new LinkedBlockingQueue<>(),
                new DBusPath(CREATE), Duration.ZERO, () -> false));
    }

    /**
     * The first instance can target the center monitor. Show that monitor before Start.
     *
     * @param displays number of available monitors
     * @throws Exception if a simulated bus operation fails
     */
    @ParameterizedTest
    @ValueSource(ints = {1, 3})
    void dispatchesHintBeforeChooser(int displays) throws Exception {
        main.headlessMode = false;
        main.whoAmI = 1;
        main.config.setMonitorNumber(displays == 1 ? 0 : 1);
        main.guiManager = mock(GuiManager.class);
        try (var fx = mockStatic(Platform.class); var words = mockStatic(CommonUtility.class);
             var screens = mockConstruction(DisplayManager.class, (display, _) -> {
                 when(display.displayNumber()).thenReturn(displays);
                 when(display.getDisplayName(0)).thenReturn("Right");
                 when(display.getDisplayName(1)).thenReturn("Center");
             })) {
            words.when(() -> CommonUtility.getWord(anyString())).thenReturn("{0}");
            fx.when(() -> Platform.runLater(any())).thenAnswer(call -> {
                assertTrue(screens.constructed().isEmpty());
                call.getArgument(0, Runnable.class).run();
                return null;
            });
            try (var session = WaylandPortal.open(main, () -> false)) {
                assertTrue(session.isValid());
                fx.verify(() -> Platform.runLater(any()));
                var order = inOrder(main.guiManager, portal);
                if (displays == 1) {
                    verifyNoInteractions(main.guiManager);
                } else {
                    order.verify(main.guiManager)
                            .showAlert(anyString(), eq("Center"), eq("Center"), eq(Alert.AlertType.INFORMATION));
                }
                order.verify(portal).Start(any(), anyString(), any());
            }
        }
    }

    /**
     * Checks both Stop and shutdown invalidate a queued JavaFX task before portal Start.
     *
     * @param interrupt whether to interrupt the thread instead of signalling Stop
     * @throws Exception if the simulated bus cannot close
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void stopWhileWaitingNeverOpensChooser(boolean interrupt) throws Exception {
        main.headlessMode = false;
        main.guiManager = mock(GuiManager.class);
        AtomicBoolean stopped = new AtomicBoolean();
        AtomicReference<Runnable> queued = new AtomicReference<>();
        try (var fx = mockStatic(Platform.class)) {
            fx.when(() -> Platform.runLater(any())).thenAnswer(call -> {
                queued.set(call.getArgument(0));
                if (interrupt) Thread.currentThread().interrupt();
                else stopped.set(true);
                return null;
            });
            try {
                assertThrows(CancellationException.class, () -> WaylandPortal.open(main, stopped::get));
                assertEquals(interrupt, Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
            assertTrue(((Future<?>) queued.get()).isCancelled());
            verify(portal, never()).Start(any(), anyString(), any());
            verify(bus).close();
            assertFalse(main.waitingWaylandToken);
        }
    }
}
