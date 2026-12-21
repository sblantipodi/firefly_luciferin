/*
  JavaFXStarter.java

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

import javafx.application.Application;
import javafx.application.Platform;
import javafx.stage.Stage;
import org.dpsoftware.config.Constants;
import org.dpsoftware.config.InstanceConfigurer;

import javax.swing.*;
import java.util.Objects;

/**
 * The packaged entry point must be a plain Java class so the JVM does not
 * launch JavaFX before Firefly has checked the arguments and display availability.
 */
public class JavaFXStarter {

    static String[] startupArgs = null;

    /**
     * Set the log directory before loading Firefly and selecting the startup mode.
     *
     * @param args command-line arguments forwarded to {@link FireflyLuciferin#main(String[])}
     * @throws Exception if application startup fails
     */
    static void main(String... args) throws Exception {
        // Don't log in this class, log is not initialized yet.
        System.setProperty(Constants.LUCIFERIN_PLACEHOLDER, InstanceConfigurer.getConfigPath());
        FireflyLuciferin.main(Objects.requireNonNull(args));
    }

    /**
     * Launch the JavaFX application for a desktop session and wait for it to exit.
     *
     * @param args command-line arguments passed to JavaFX
     * @throws IllegalStateException if JavaFX has already launched an application in this JVM
     */
    static void launchDesktop(String[] args) {
        Application.launch(DesktopApplication.class, args);
    }

    /**
     * Desktop startup runs on the JavaFX thread, including first-run settings.
     */
    public static final class DesktopApplication extends Application {
        /**
         * Initialize desktop services and start Firefly on the JavaFX application thread.
         * Closing the last window leaves the tray and background services active.
         *
         * @param stage primary stage supplied by JavaFX, unused because Firefly manages its own windows
         * @throws Exception if desktop initialization or application startup fails
         */
        @Override
        public void start(Stage stage) throws Exception {
            // Tray operation must not depend on opening the settings window first.
            Platform.setImplicitExit(false);
            MainSingleton.getInstance().hostServices = getHostServices();
            FireflyLuciferin firefly = new FireflyLuciferin();
            if (!NativeExecutor.isLinux()) {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            }
            firefly.start();
        }
    }

}
