package org.dpsoftware.gui.controllers.options;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.config.Constants;
import org.dpsoftware.utilities.CommonUtility;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class ImprovOptionsTest {

    /**
     * Creates provisioning values for validation tests.
     *
     * @param mode     Ethernet mode
     * @param ssid     Wi-Fi network name
     * @param password Wi-Fi password
     * @param mi       MISO pin
     * @param mo       MOSI pin
     * @param sck      clock pin
     * @param cs       chip select pin
     * @return request to validate
     */
    private static ImprovOptions.ProvisionRequest request(String mode, String ssid, String password,
                                                          String mi, String mo, String sck, String cs) {
        return new ImprovOptions.ProvisionRequest(ssid, password, false, "Glow Worm", "COM1", "115200",
                mode, "Gledopto-Ethernet", mi, mo, sck, cs, false, "", "", "", "");
    }

    /**
     * Checks how Ethernet mode selects the board or SPI controls.
     */
    @Test
    void ethernetModeControlsTheRequiredFields() {
        assertTrue(ImprovOptions.needsSpiPins("ETH_CUSTOM_SPI"));
        assertFalse(ImprovOptions.needsSpiPins("ETH_PREBUILT"));
        assertTrue(ImprovOptions.needsEthernetBoard("ETH_PREBUILT"));
    }

    /**
     * Checks the two validation rules shared by the GUI and web form.
     */
    @Test
    void wifiAndCustomSpiValidationMatchTheDialog() {
        ImprovOptions.ProvisionRequest noWifi = request("ETH_NO_ETH", "", "", "", "", "", "");
        assertEquals("fxml.mqtttab.improv.wifi.error", ImprovOptions.validationError(noWifi));

        ImprovOptions.ProvisionRequest missingPin = request("ETH_CUSTOM_SPI", "", "", "3", "10", "9", "");
        assertEquals("fxml.mqtttab.improv.eth.field.error", ImprovOptions.validationError(missingPin));
    }

    /**
     * Checks the request format accepted by the web provisioning endpoint.
     */
    @Test
    void provisioningRequestDeserializesFromJson() throws Exception {
        ImprovOptions.ProvisionRequest original = request("ETH_PREBUILT", "wifi", "password", "", "", "", "");
        byte[] json = CommonUtility.JSON_MAPPER.writeValueAsBytes(original);
        ImprovOptions.ProvisionRequest parsed = CommonUtility.JSON_MAPPER.readValue(json, ImprovOptions.ProvisionRequest.class);
        assertEquals(original, parsed);
    }

    /**
     * Captures a provisioning command without opening a physical serial port.
     *
     * @param request provisioning values
     * @return command lines including the header on the first line
     * @throws IOException if writing the command fails
     */
    private static String[] serialLines(ImprovOptions.ProvisionRequest request) throws IOException {
        var main = MainSingleton.getInstance();
        var previousOutput = main.output;
        var previousDevice = main.improvActive;
        var output = new ByteArrayOutputStream();
        try {
            main.output = output;
            ImprovOptions.sendEthernetConfig(request);
            return output.toString(StandardCharsets.US_ASCII).lines().toArray(String[]::new);
        } finally {
            main.output = previousOutput;
            main.improvActive = previousDevice;
        }
    }

    /**
     * Checks the exact field names sent by the browser's provisioning button.
     *
     * @throws IOException if the browser payload cannot be parsed
     */
    @Test
    void readsBrowserProvisioningPayload() throws IOException {
        String json = """
                {"ssid":"home","wifiPassword":"secret","deviceName":"Glow Worm","comPort":"COM4",
                 "baudRate":"115200","ethernetMode":"ETH_NO_ETH","ethernetBoard":"Gledopto-Ethernet",
                 "mi":"","mo":"","sck":"","cs":"","mqttEnabled":true,
                 "mqttHost":"broker","mqttPort":"1883","mqttUser":"user","mqttPassword":"mqtt-secret"}
                """;
        ImprovOptions.ProvisionRequest request = ImprovOptions.fromJson(CommonUtility.JSON_MAPPER.readTree(json));
        assertEquals("COM4", request.comPort());
        assertEquals("broker", request.mqttHost());
        assertTrue(request.mqttEnabled());
        assertFalse(request.wifiDisabled());
    }

    /**
     * Checks that only the marker and credentials change for Ethernet-only provisioning.
     *
     * @throws IOException if parsing or sending the request fails
     */
    @Test
    void ethernetOnlyKeepsBoardAndSpiFieldsInPlace() throws IOException {
        String json = """
                {"ssid":"home","wifiPassword":"secret","wifiDisabled":true,"deviceName":"Glow Worm",
                 "ethernetMode":"ETH_CUSTOM_SPI","mi":"3","mo":"10","sck":"9","cs":"4",
                 "mqttEnabled":true,"mqttHost":"broker","mqttPort":"1883","mqttUser":"user","mqttPassword":"pwd"}
                """;
        var payload = CommonUtility.JSON_MAPPER.readTree(json);
        String[] lines = serialLines(ImprovOptions.fromJson(payload));
        assertArrayEquals(new String[]{"DPSETHBREAKIMPROV:WIFI_OFF", "Glow Worm", "DHCP", "", "", Constants.OTA_PWD,
                "broker", "1883", "user", "pwd", "100", "3", "10", "9", "4"}, lines);

        var board = request("ETH_PREBUILT", "home", "secret", "", "", "", "");
        ObjectNode boardJson = CommonUtility.JSON_MAPPER.valueToTree(board);
        boardJson.put(Constants.WIFI_DISABLED, true);
        String[] expected = serialLines(board);
        assertEquals("DPSETHBREAKIMPROV", expected[0]);
        assertEquals("home", expected[3]);
        assertEquals("secret", expected[4]);
        assertEquals("9", expected[10]);
        expected[0] = "DPSETHBREAKIMPROV:WIFI_OFF";
        expected[3] = "";
        expected[4] = "";
        assertArrayEquals(expected, serialLines(ImprovOptions.fromJson(boardJson)));
    }

    /**
     * Ensures a stale Wi-Fi shutdown flag cannot bypass Wi-Fi validation without Ethernet.
     *
     * @throws IOException if the browser payload cannot be parsed
     */
    @Test
    void wifiCannotBeDisabledWithoutEthernet() throws IOException {
        var payload = CommonUtility.JSON_MAPPER.readTree("""
                {"ethernetMode":"ETH_NO_ETH","wifiDisabled":true}
                """);
        var request = ImprovOptions.fromJson(payload);
        assertFalse(request.wifiDisabled());
        assertEquals("fxml.mqtttab.improv.wifi.error", ImprovOptions.validationError(request));
    }
}
