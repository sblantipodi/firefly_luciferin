/*
  WaylandPortal.java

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

import javafx.application.Platform;
import javafx.scene.control.Alert;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.NativeExecutor;
import org.dpsoftware.config.Configuration;
import org.dpsoftware.config.Constants;
import org.dpsoftware.gui.LabelKey;
import org.dpsoftware.managers.DisplayManager;
import org.dpsoftware.managers.PipelineManager.XdgStreamDetails;
import org.dpsoftware.managers.StorageManager;
import org.dpsoftware.utilities.CommonUtility;
import org.freedesktop.dbus.DBusPath;
import org.freedesktop.dbus.connections.impl.DBusConnection;
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder;
import org.freedesktop.dbus.exceptions.DBusException;
import org.freedesktop.dbus.matchrules.DBusMatchRuleBuilder;
import org.freedesktop.dbus.messages.DBusSignal;
import org.freedesktop.dbus.messages.constants.MessageTypes;
import org.freedesktop.dbus.types.UInt32;
import org.freedesktop.dbus.types.Variant;

import java.io.IOException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * Owns one XDG ScreenCast session. The dedicated bus connection keeps the PipeWire
 * descriptor alive while GStreamer reuses it across capture method probes.
 */
@Slf4j
final class WaylandPortal implements AutoCloseable {
    private static final String DESKTOP = "org.freedesktop.portal.Desktop";
    private static final String DESKTOP_PATH = "/org/freedesktop/portal/desktop";
    private static final String REQUEST = "org.freedesktop.portal.Request";
    private static final String RESPONSE = "Response";
    private static final String SESSION = "org.freedesktop.portal.Session";
    private static final String CLOSED = "Closed";
    private static final String HANDLE_TOKEN = "handle_token";
    private static final String SESSION_TOKEN = "session_handle_token";
    private static final String SESSION_HANDLE = "session_handle";
    private static final String RESTORE_TOKEN = "restore_token";
    private static final String STREAMS = "streams";
    private static final String MULTIPLE = "multiple";
    private static final String TYPES = "types";
    private static final String PERSIST_MODE = "persist_mode";
    private static final int MONITOR_OR_WINDOW = 1 | 2;
    private static final int PERSIST_UNTIL_REVOKED = 2;
    private static final int SUCCESS = 0;
    private static final int CANCELLED = 1;
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration CHOOSER_TIMEOUT = Duration.ofMinutes(5);
    private static final long POLL_MILLIS = 250;

    private DBusConnection connection;
    private volatile boolean closed;
    @Getter
    private XdgStreamDetails details;

    /** Portal failures are independent of the selected GStreamer backend. */
    static final class Failure extends IllegalStateException {
        /**
         * Wraps an unsuccessful portal handshake.
         *
         * @param cause transport, timeout or protocol error
         */
        Failure(Exception cause) {
            super("Cannot acquire the Wayland capture stream", cause);
        }
    }

    /**
     * Opens a dedicated session and releases all resources if acquisition fails.
     *
     * @param main application state owning the capture configuration
     * @param stopped whether this capture attempt was superseded
     * @return the live session, owned by the capture controller
     * @throws CancellationException if the user cancelled, capture stopped or the worker was interrupted
     * @throws Failure if the portal could not provide a usable stream
     */
    static WaylandPortal open(MainSingleton main, BooleanSupplier stopped) {
        WaylandPortal portal = new WaylandPortal();
        main.waitingWaylandToken = true;
        try {
            checkPending(stopped);
            portal.connection = DBusConnectionBuilder.forSessionBus().withShared(false).build();
            portal.details = portal.start(main, stopped);
            return portal;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Wayland capture interrupted");
        } catch (CancellationException e) {
            throw e;
        } catch (Exception e) {
            throw new Failure(e);
        } finally {
            main.waitingWaylandToken = false;
            if (portal.details == null) {
                portal.close();
            }
        }
    }

    /**
     * Subscribes before issuing requests so even a response preceding the method
     * return is matched against the actual path returned by the portal.
     *
     * @param main application configuration and GUI
     * @param stopped whether this capture attempt was superseded
     * @return authorized stream ID and PipeWire descriptor
     * @throws Exception on cancellation, timeout or transport and protocol failures
     */
    private XdgStreamDetails start(MainSingleton main, BooleanSupplier stopped) throws Exception {
        Configuration config = main.config;
        String profile = main.profileArg;
        DbusScreenCast portal = connection.getRemoteObject(DESKTOP, DESKTOP_PATH, DbusScreenCast.class);
        var responses = new LinkedBlockingQueue<DBusSignal>();
        var rule = DBusMatchRuleBuilder.create().withType(MessageTypes.SIGNAL)
                .withInterface(REQUEST).withMember(RESPONSE).build();
        try (var listener = connection.addGenericSigHandler(rule, responses::offer)) {
            checkPending(stopped);
            DBusPath create = portal.CreateSession(Map.of(HANDLE_TOKEN, token(), SESSION_TOKEN, token()));
            var created = response(responses, create, REQUEST_TIMEOUT, stopped);
            DBusPath session = new DBusPath((String) ((Variant<?>) created.get(SESSION_HANDLE)).getValue());
            var sessionRule = DBusMatchRuleBuilder.create().withType(MessageTypes.SIGNAL)
                    .withInterface(SESSION).withMember(CLOSED).withPath(session.getPath()).build();
            // The session listener lives until the dedicated connection is closed.
            connection.addGenericSigHandler(sessionRule, signal -> closed = true);

            Map<String, Variant<?>> options = new HashMap<>();
            options.put(HANDLE_TOKEN, token());
            options.put(MULTIPLE, new Variant<>(false));
            options.put(TYPES, new Variant<>(new UInt32(MONITOR_OR_WINDOW)));
            options.put(PERSIST_MODE, new Variant<>(new UInt32(PERSIST_UNTIL_REVOKED)));
            String restoreToken = config.getScreenCastRestoreToken();
            boolean restore = restoreToken != null && !restoreToken.isEmpty();
            if (restore) {
                options.put(RESTORE_TOKEN, new Variant<>(restoreToken));
            }
            checkPending(stopped);
            response(responses, portal.SelectSources(session, options), REQUEST_TIMEOUT, stopped);
            if (!restore && NativeExecutor.isWayland()) {
                showChooseDisplayAlert(main, stopped);
            }
            checkPending(stopped);
            DBusPath start = portal.Start(session, "", Map.of(HANDLE_TOKEN, token()));
            var result = response(responses, start, CHOOSER_TIMEOUT, stopped);
            var streams = (List<?>) ((Variant<?>) result.get(STREAMS)).getValue();
            var streamId = (UInt32) ((Object[]) streams.getFirst())[0];
            checkPending(stopped);
            if (result.get(RESTORE_TOKEN) instanceof Variant<?> returned && returned.getValue() instanceof String token
                    && !token.isBlank() && Objects.equals(restoreToken, config.getScreenCastRestoreToken())) {
                saveToken(config, profile, token);
            }
            checkPending(stopped);
            var descriptor = portal.OpenPipeWireRemote(session, Map.of());
            if (descriptor == null || descriptor.getIntFileDescriptor() < 0 || !isValid()) {
                throw new IOException("Wayland session closed before capture started");
            }
            return new XdgStreamDetails(streamId.intValue(), descriptor);
        }
    }

    /**
     * Generates a unique D-Bus object path component.
     *
     * @return a token for one request or session
     */
    private static Variant<String> token() {
        return new Variant<>("luciferin_" + UUID.randomUUID().toString().replace("-", ""));
    }

    /**
     * Waits for the matching response on the controller, leaving D-Bus callbacks non-blocking.
     *
     * @param signals queued request responses
     * @param request path returned by the current portal call
     * @param timeout maximum wait, including unrelated signals
     * @param stopped whether capture was stopped during the request
     * @return the successful response dictionary
     * @throws InterruptedException if the controller is interrupted
     * @throws TimeoutException if no matching signal arrives in time
     * @throws DBusException if the signal cannot be decoded
     * @throws IOException if the response is malformed, the session ended or the portal refused the request
     * @throws CancellationException if capture or the portal prompt was cancelled
     */
    Map<?, ?> response(BlockingQueue<DBusSignal> signals, DBusPath request, Duration timeout,
                      BooleanSupplier stopped) throws InterruptedException, TimeoutException, DBusException, IOException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            checkPending(stopped);
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new TimeoutException("Timed out waiting for Wayland portal " + request);
            }
            DBusSignal signal = signals.poll(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(POLL_MILLIS)), TimeUnit.NANOSECONDS);
            if (signal == null) {
                if (!isValid()) {
                    throw new IOException("Wayland portal session closed");
                }
                continue;
            }
            if (!request.getPath().equals(signal.getPath())) {
                continue;
            }
            Object[] args = signal.getParameters();
            if (args.length != 2 || !(args[0] instanceof UInt32 code) || !(args[1] instanceof Map<?, ?> result)) {
                throw new IOException("Invalid Wayland portal response");
            }
            return switch (code.intValue()) {
                case SUCCESS -> result;
                case CANCELLED -> throw new CancellationException("Wayland screen selection cancelled");
                default -> throw new IOException("Wayland portal response " + code);
            };
        }
    }

    /**
     * Prevents stopped requests from opening a chooser or starting a pipeline.
     *
     * @param stopped whether this request has been superseded
     * @throws InterruptedException if the capture thread was interrupted
     * @throws CancellationException if capture has stopped
     */
    private static void checkPending(BooleanSupplier stopped) throws InterruptedException {
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
        if (stopped.getAsBoolean()) {
            throw new CancellationException("Wayland capture stopped");
        }
    }

    /**
     * Shows the optional monitor hint on JavaFX before the compositor opens its chooser.
     * Only the time waiting for JavaFX to dispatch the task is bounded.
     *
     * @param main current application and display index
     * @param stopped whether capture was stopped while waiting
     * @throws InterruptedException if the controller is interrupted
     * @throws CancellationException if capture is stopped
     */
    static void showChooseDisplayAlert(MainSingleton main, BooleanSupplier stopped) throws InterruptedException {
        if (main.isHeadlessMode() || main.guiManager == null) {
            return;
        }
        Runnable hint = () -> {
            DisplayManager displays = new DisplayManager();
            if (displays.displayNumber() > 1) {
                String name = displays.getDisplayName(main.config.getMonitorNumber());
                main.guiManager.showAlert(Constants.FIREFLY_LUCIFERIN,
                        CommonUtility.getWord(LabelKey.WAYLAND_SCREEN_REC_PERMISSION).replace("{0}", name),
                        CommonUtility.getWord(LabelKey.WAYLAND_SCREEN_REC_PERMISSION_CONTEXT).replace("{0}", name),
                        Alert.AlertType.INFORMATION);
            }
        };
        checkPending(stopped);
        AtomicBoolean dispatched = new AtomicBoolean();
        FutureTask<Void> task = new FutureTask<>(() -> {
            dispatched.set(true);
            if (!stopped.getAsBoolean()) {
                hint.run();
            }
            return null;
        });
        try {
            if (Platform.isFxApplicationThread()) {
                task.run();
            } else {
                try {
                    Platform.runLater(task);
                } catch (IllegalStateException e) {
                    log.warn("JavaFX is unavailable for the Wayland screen selection hint", e);
                    return;
                }
            }
            long deadline = System.nanoTime() + REQUEST_TIMEOUT.toNanos();
            while (true) {
                checkPending(stopped);
                try {
                    task.get(POLL_MILLIS, TimeUnit.MILLISECONDS);
                    return;
                } catch (TimeoutException e) {
                    if (!dispatched.get() && System.nanoTime() >= deadline) {
                        log.warn("JavaFX did not dispatch the Wayland screen selection hint");
                        return;
                    }
                }
            }
        } catch (ExecutionException e) {
            log.warn("Cannot show the Wayland screen selection hint", e.getCause());
        } finally {
            task.cancel(false);
        }
    }

    /**
     * Persists the replacement token supplied by the portal for the next acquisition.
     *
     * @param config configuration that requested the stream
     * @param profile profile at the start of the request
     * @param token replacement restore token
     */
    private static void saveToken(Configuration config, String profile, String token) {
        if (!Objects.equals(token, config.getScreenCastRestoreToken())) {
            config.setScreenCastRestoreToken(token);
            try {
                new StorageManager().writeScreenCastRestoreToken(profile, token);
            } catch (IOException e) {
                log.error("Cannot save the Wayland restore token", e);
            }
        }
    }

    /**
     * Checks for session revocation or loss of the dedicated D-Bus connection.
     *
     * @return whether the session can still supply the cached stream
     */
    boolean isValid() {
        DBusConnection bus = connection;
        return !closed && bus != null && bus.isConnected();
    }

    /** Disconnects the session owner, releasing its listener and junixsocket's received descriptors. */
    @Override
    public void close() {
        closed = true;
        if (connection != null) {
            try {
                connection.close();
            } catch (IOException e) {
                log.warn("Cannot close Wayland portal connection", e);
            } finally {
                connection = null;
            }
        }
    }
}
