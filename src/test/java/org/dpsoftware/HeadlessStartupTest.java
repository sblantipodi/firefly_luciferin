/*
  HeadlessStartupTest.java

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

import com.fasterxml.jackson.databind.ObjectMapper;
import org.dpsoftware.config.Configuration;
import org.dpsoftware.config.InstanceConfigurer;
import org.dpsoftware.gui.GuiManager;
import org.dpsoftware.gui.GuiSingleton;
import org.dpsoftware.gui.LabelKey;
import org.dpsoftware.gui.elements.GlowWormDevice;
import org.dpsoftware.gui.trayicon.TrayIconHeadless;
import org.dpsoftware.managers.DisplayManager;
import org.dpsoftware.network.mcp.tools.GetDeviceTool;
import org.dpsoftware.utilities.CommonUtility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.awt.*;
import java.awt.geom.AffineTransform;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Verify startup routing and shared operations without starting the JavaFX toolkit.
 */
class HeadlessStartupTest {

    /**
     * Cover explicit headless launches, automatic detection and normal desktop startup.
     *
     * @return arguments, display availability and expected startup settings for each case
     */
    static Object[][] startupModes() {
        return new Object[][]{
                {new String[]{"-h"}, false, true, 1, LabelKey.DEFAULT},
                {new String[]{"2", "TV", "-h"}, false, true, 2, "TV"},
                {new String[0], true, true, 1, LabelKey.DEFAULT},
                {new String[0], false, false, 1, LabelKey.DEFAULT}
        };
    }

    /**
     * Verify that only desktop startup invokes the JavaFX launcher and that each mode
     * preserves the selected instance and profile.
     *
     * @param args      command-line arguments
     * @param noDisplay whether AWT reports a headless environment
     * @param headless  expected startup mode
     * @param instance  expected instance number
     * @param profile   expected profile name
     * @param directory isolated configuration directory
     * @throws Exception if startup or verification of the shared start method fails
     */
    @ParameterizedTest
    @MethodSource("startupModes")
    void onlyDesktopLaunchesJavaFx(String[] args, boolean noDisplay, boolean headless, int instance,
                                   String profile, @TempDir Path directory) throws Exception {
        MainSingleton main = new MainSingleton();
        String[] previousArgs = JavaFXStarter.startupArgs;
        try (var singleton = mockStatic(MainSingleton.class);
             var paths = mockStatic(InstanceConfigurer.class);
             var graphics = mockStatic(GraphicsEnvironment.class);
             var os = mockStatic(NativeExecutor.class);
             var utility = mockStatic(CommonUtility.class);
             var desktop = mockStatic(JavaFXStarter.class);
             var firefly = mockConstruction(FireflyLuciferin.class)) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            paths.when(InstanceConfigurer::getConfigPath).thenReturn(directory.toString());
            paths.when(InstanceConfigurer::getOldConfigPath).thenReturn(directory.resolve("old").toString());
            graphics.when(GraphicsEnvironment::isHeadless).thenReturn(noDisplay);
            FireflyLuciferin.main(args);
            assertEquals(headless, main.isHeadlessMode());
            assertEquals(instance, main.whoAmI);
            assertEquals(profile, main.profileArg);
            if (headless) {
                desktop.verifyNoInteractions();
                verify(firefly.constructed().getFirst()).start();
            } else {
                desktop.verify(() -> JavaFXStarter.launchDesktop(args));
                assertTrue(firefly.constructed().isEmpty());
            }
        } finally {
            JavaFXStarter.startupArgs = previousArgs;
        }
    }

    /**
     * Verify that the headless tray and MCP device lookup can use a device with an IP
     * address without constructing a JavaFX control.
     *
     * @throws Exception if tray initialization or the MCP device query fails
     */
    @Test
    void deviceDiscoveryAndMcpWorkWithoutToolkit() throws Exception {
        MainSingleton main = new MainSingleton();
        main.headlessMode = true;
        GlowWormDevice device = new GlowWormDevice();
        device.setDeviceName("Headless test");
        device.setDeviceIP("192.0.2.1");
        assertEquals(device.getDeviceIP(), device.deviceIPProperty().get());
        var devices = GuiSingleton.getInstance().deviceTableData;
        try (var singleton = mockStatic(MainSingleton.class)) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            assertInstanceOf(TrayIconHeadless.class, new GuiManager(true).trayIconManager);
            devices.add(device);
            ObjectMapper mapper = new ObjectMapper();
            var result = new GetDeviceTool(mapper).execute(mapper.createObjectNode());
            assertTrue(result.path("content").get(0).path("text").asText().contains(device.getDeviceName()));
        } finally {
            devices.remove(device);
        }
    }

    /**
     * Verify that headless capture can use an AWT monitor and selects USB when AWT
     * reports that the display is unavailable.
     */
    @Test
    void headlessUsesAwtMonitorsWhenPresentAndFallsBackToUsbWithoutDisplay() {
        MainSingleton main = new MainSingleton();
        main.headlessMode = true;
        Configuration config = new Configuration();
        config.setMonitorNumber(0);
        DisplayManager displays = new DisplayManager();
        DisplayMode mode = new DisplayMode(1920, 1080, 32, 60);
        Rectangle screen = new Rectangle(mode.getWidth(), mode.getHeight());
        try (var singleton = mockStatic(MainSingleton.class);
             var os = mockStatic(NativeExecutor.class);
             var graphics = mockStatic(GraphicsEnvironment.class)) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            GraphicsEnvironment environment = mock(GraphicsEnvironment.class);
            GraphicsDevice monitor = mock(GraphicsDevice.class);
            GraphicsConfiguration bounds = mock(GraphicsConfiguration.class);
            graphics.when(GraphicsEnvironment::getLocalGraphicsEnvironment).thenReturn(environment);
            when(environment.getScreenDevices()).thenReturn(new GraphicsDevice[]{monitor});
            when(monitor.getDisplayMode()).thenReturn(mode);
            when(monitor.getDefaultConfiguration()).thenReturn(bounds);
            when(bounds.getBounds()).thenReturn(screen);
            when(bounds.getDefaultTransform()).thenReturn(new AffineTransform());
            assertEquals(1, displays.displayNumber());
            assertEquals(1920, displays.getDisplayInfo(0).getWidth());
            assertFalse(config.isUsbCaptureSource());

            graphics.when(GraphicsEnvironment::isHeadless).thenReturn(true);
            assertEquals(0, displays.displayNumber());
            assertTrue(displays.getDisplayList().isEmpty());
            assertTrue(config.isUsbCaptureSource());
        }
    }
}
