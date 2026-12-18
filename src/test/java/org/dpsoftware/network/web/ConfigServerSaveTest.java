/*
  ConfigServerSaveTest.java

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
package org.dpsoftware.network.web;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.NativeExecutor;
import org.dpsoftware.config.Configuration;
import org.dpsoftware.config.Enums;
import org.dpsoftware.config.WhiteBalance;
import org.dpsoftware.managers.PipelineManager;
import org.dpsoftware.managers.StorageManager;
import org.dpsoftware.utilities.CommonUtility;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.ResourceBundle;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Tests persistence and restart decisions for the web settings endpoint.
 */
class ConfigServerSaveTest {

    /**
     * Verify the HTTP response, persistence, and restart behavior for each save scenario.
     *
     * @param payload      JSON settings sent with the request
     * @param allowRestart whether the request permits an application restart
     * @param capturing    whether capture is active before the save
     * @param status       expected HTTP response status
     * @param restart      whether an application restart is expected
     * @throws Exception if the test cannot invoke the handler or read its response
     */
    @ParameterizedTest
    @CsvSource({
            "'{}', false, true, 200, false",
            "'{\"brightness\": 50, \"toggleLed\": false}', false, true, 200, false",
            "'{\"colorCorrection\": {\"RED.hue\": 12, \"green\": 92}}', false, true, 200, false",
            "'{\"ledStartOffset\": 1}', false, true, 200, false",
            "'{\"ledStartOffset\": 1}', false, false, 200, false",
            "'{\"language\": \"it\"}', false, true, 409, false",
            "'{\"language\": \"it\"}', true, true, 200, true"
    })
    void savesAndRestartsAccordingToTheChangedSettings(String payload, boolean allowRestart, boolean capturing,
                                                       int status, boolean restart) throws Exception {
        Configuration saved = new Configuration();
        saved.setLanguage("en");
        saved.setOutputDevice("AUTO");
        saved.setBrightness(255);
        saved.setTopLed(6);
        saved.setLeftLed(6);
        saved.setRightLed(6);
        saved.setBottomLeftLed(6);
        saved.setBottomRightLed(6);
        MainSingleton main = new MainSingleton();
        Configuration running = (Configuration) saved.clone();
        running.setOutputDevice("Glow Worm");
        running.setLedMatrix(new LinkedHashMap<>());
        main.config = running;
        main.RUNNING = capturing;
        main.restartNeeded = true;
        main.bundle = ResourceBundle.getBundle("messagebundle", Locale.ENGLISH);
        try (var singleton = mockStatic(MainSingleton.class);
             var nativeExecutor = mockStatic(NativeExecutor.class);
             var pipeline = mockStatic(PipelineManager.class);
             var storage = mockConstruction(StorageManager.class,
                     (manager, context) -> when(manager.readProfileInUseConfig()).thenReturn(saved))) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            var server = new ConfigServer();
            var exchange = mock(HttpExchange.class);
            var response = new ByteArrayOutputStream();
            String query = allowRestart ? "" : "?allowRestart=false&request=1";
            when(exchange.getRequestURI()).thenReturn(URI.create("/setConfig" + query));
            when(exchange.getRequestBody()).thenReturn(new ByteArrayInputStream(payload.getBytes(StandardCharsets.UTF_8)));
            when(exchange.getResponseHeaders()).thenReturn(new Headers());
            when(exchange.getResponseBody()).thenReturn(response);

            var handler = ConfigServer.class.getDeclaredMethod("handleSetConfig", HttpExchange.class);
            handler.setAccessible(true);
            handler.invoke(server, exchange);

            verify(exchange).sendResponseHeaders(eq(status), anyLong());
            var manager = storage.constructed().getFirst();
            verify(manager, times(status == 200 ? 1 : 0)).writeConfig(any(Configuration.class), isNull(), eq(true));
            nativeExecutor.verify(NativeExecutor::restartNativeInstanceWithCurrentProfile, times(restart ? 1 : 0));
            boolean offsetChanged = payload.contains("ledStartOffset");
            pipeline.verify(() -> PipelineManager.restartCapture(any(Runnable.class)), times(offsetChanged && capturing ? 1 : 0));
            pipeline.verify(PipelineManager::refreshCaptureLedState, times(offsetChanged && !capturing ? 1 : 0));
            assertTrue(main.restartNeeded);
            if (status == 200 && !restart) {
                var config = CommonUtility.JSON_MAPPER.readTree(response.toByteArray()).path("config");
                assertEquals("AUTO", config.path("outputDevice").asText());
                assertEquals("Glow Worm", main.config.getOutputDevice());
                assertSame(running.getLedMatrix(), main.config.getLedMatrix());
                assertEquals(main.config.getBrightness(), config.path("brightness").asInt());
                assertEquals(main.config.isToggleLed(), config.path("toggleLed").asBoolean());
                if (payload.contains("brightness")) {
                    assertEquals(127, main.config.getBrightness());
                    assertFalse(main.config.isToggleLed());
                }
                if (payload.contains(WebFieldNames.COLOR_CORRECTION)) {
                    var values = config.path(WebFieldNames.COLOR_CORRECTION);
                    assertEquals(12, values.path("RED.hue").asInt());
                    assertEquals(92, values.path("green").asInt());
                    assertEquals(12.0f, main.config.getHueMap().get(Enums.ColorEnum.RED).getHue());
                    assertEquals(new WhiteBalance(100, 92, 100), main.config.getWhiteBalance());
                }
            } else {
                assertSame(running, main.config);
            }
        }
    }

    /**
     * Checks that live dithering updates only the running configuration and rejects non-boolean edits.
     *
     * @param value        JSON token sent as the new setting
     * @param initialState dithering setting before the request
     * @param status       expected HTTP response status
     * @param enabled      expected dithering state after the request
     * @throws Exception if the test cannot invoke the HTTP handler
     */
    @ParameterizedTest
    @CsvSource({"true, false, 200, true", "false, true, 200, false", "1, false, 400, false", "null, true, 400, true"})
    void appliesLiveDitheringWithoutSavingOrRestarting(String value, boolean initialState, int status, boolean enabled) throws Exception {
        MainSingleton main = new MainSingleton();
        Configuration config = new Configuration();
        config.setDithering(initialState);
        main.config = config;
        main.RUNNING = true;
        try (var singleton = mockStatic(MainSingleton.class);
             var pipeline = mockStatic(PipelineManager.class);
             var storage = mockConstruction(StorageManager.class)) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            var exchange = mock(HttpExchange.class);
            var payload = CommonUtility.JSON_MAPPER.createObjectNode();
            payload.put(WebFieldNames.COMBO_NAME, WebFieldNames.DITHERING);
            payload.set(WebFieldNames.VALUE, CommonUtility.JSON_MAPPER.readTree(value));
            when(exchange.getRequestBody()).thenReturn(new ByteArrayInputStream(
                    CommonUtility.JSON_MAPPER.writeValueAsBytes(payload)));
            when(exchange.getResponseHeaders()).thenReturn(new Headers());
            when(exchange.getResponseBody()).thenReturn(new ByteArrayOutputStream());
            var server = new ConfigServer();
            var handler = ConfigServer.class.getDeclaredMethod("handleComboChange", HttpExchange.class);
            handler.setAccessible(true);

            handler.invoke(server, exchange);

            verify(exchange).sendResponseHeaders(eq(status), anyLong());
            verifyNoInteractions(storage.constructed().getFirst());
            pipeline.verifyNoInteractions();
            assertSame(config, main.config);
            assertEquals(enabled, config.isDithering());
        }
    }

    /**
     * Checks that live preview accepts a full hue turn and applies gamma and white balance before RGBW extraction.
     *
     * @param hue            reference hue angle selected in the web interface
     * @param redHue         adjustment applied to the red sector
     * @param beforeRed      expected red reference component
     * @param beforeGreen    expected green reference component
     * @param white          expected white LED component
     * @param displayedGreen expected green preview component including the white LED
     * @throws Exception if the handler or its response cannot be read
     */
    @ParameterizedTest
    @CsvSource({"0, 0, 255, 0, 11, 11", "120, 0, 0, 255, 12, 124",
            "350, 20, 255, 0, 12, 21", "360, 0, 255, 0, 11, 11"})
    void previewsLiveCalibrationWithoutWritingTheProfile(int hue, int redHue, int beforeRed, int beforeGreen,
                                                         int white, int displayedGreen) throws Exception {
        MainSingleton main = new MainSingleton();
        main.config = new Configuration();
        main.config.setColorMode(2);
        main.config.setBrightness(255);
        main.config.setEnableAutomaticGamma(false);
        main.config.setGamma(2.2);
        try (var singleton = mockStatic(MainSingleton.class);
             var storage = mockConstruction(StorageManager.class)) {
            singleton.when(MainSingleton::getInstance).thenReturn(main);
            var exchange = mock(HttpExchange.class);
            var response = new ByteArrayOutputStream();
            String payload = """
                    {"comboName":"colorCorrection","value":{"hue":%d,"edits":
                      {"green":92,"RED.hue":%d,"RED.saturation":-0.5,"GREEN.saturation":-0.5}}}
                    """.formatted(hue, redHue);
            when(exchange.getRequestBody()).thenReturn(new ByteArrayInputStream(payload.getBytes(StandardCharsets.UTF_8)));
            when(exchange.getResponseHeaders()).thenReturn(new Headers());
            when(exchange.getResponseBody()).thenReturn(response);
            var server = new ConfigServer();
            var handler = ConfigServer.class.getDeclaredMethod("handleComboChange", HttpExchange.class);
            handler.setAccessible(true);

            handler.invoke(server, exchange);

            verify(exchange).sendResponseHeaders(eq(200), anyLong());
            verifyNoInteractions(storage.constructed().getFirst());
            var preview = CommonUtility.JSON_MAPPER.readTree(response.toByteArray());
            assertEquals(beforeRed, preview.path("before").path(0).asInt());
            assertEquals(beforeGreen, preview.path("before").path(1).asInt());
            assertEquals(white, preview.path("after").path(3).asInt());
            assertEquals(displayedGreen, preview.path("display").path(1).asInt());
            assertTrue(preview.path("rgbw").asBoolean());
            assertEquals(new WhiteBalance(100, 92, 100), main.config.getWhiteBalance());
        }
    }
}
