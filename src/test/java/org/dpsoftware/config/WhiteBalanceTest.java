package org.dpsoftware.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.junit.jupiter.api.Test;

import java.awt.*;

import static org.junit.jupiter.api.Assertions.*;

class WhiteBalanceTest {

    private final ObjectMapper yaml = new ObjectMapper(new YAMLFactory());

    /**
     * Checks neutral defaults for older and partial YAML profiles and verifies that saved gains round-trip.
     *
     * @throws Exception if the mapper cannot read or write the profile
     */
    @Test
    void existingProfilesAndUnspecifiedChannelsUseNeutralGains() throws Exception {
        assertEquals(WhiteBalance.NEUTRAL, yaml.readValue("{}", Configuration.class).getWhiteBalance());
        assertEquals(WhiteBalance.NEUTRAL, yaml.readValue("whiteBalance: null", Configuration.class).getWhiteBalance());
        Configuration config = yaml.readValue("whiteBalance: {green: 92}", Configuration.class);

        assertEquals(new WhiteBalance(100, 92, 100), config.getWhiteBalance());
        assertEquals(config.getWhiteBalance(), yaml.readValue(yaml.writeValueAsString(config), Configuration.class).getWhiteBalance());
    }

    /**
     * Checks that the highlight flag survives a profile round trip alongside the channel gains.
     *
     * @throws Exception if the mapper cannot read or write the profile
     */
    @Test
    void highlightModeRoundTripsWithTheWhiteBalance() throws Exception {
        Configuration config = yaml.readValue("whiteBalance: {green: 92, highlightsOnly: true}", Configuration.class);
        assertEquals(new WhiteBalance(100, 92, 100, true), config.getWhiteBalance());
        assertEquals(config.getWhiteBalance(), yaml.readValue(yaml.writeValueAsString(config), Configuration.class).getWhiteBalance());
    }

    /**
     * Checks the threshold, an intermediate value, and the full-intensity endpoint independently per channel.
     */
    @Test
    void highlightsStartAboveEightyPercentAndPreserveAlpha() {
        WhiteBalance highlights = new WhiteBalance(90, 92, 80, true);
        assertEquals(new Color(204, 100, 0), highlights.apply(new Color(204, 100, 0)));
        assertEquals(new Color(204, 220, 204, 37), highlights.apply(new Color(204, 230, 255, 37)));
        assertEquals(new Color(230, 235, 204), highlights.apply(Color.WHITE));
        assertEquals(new Color(77, 255, 255), new WhiteBalance(30, 100, 100, true).apply(Color.WHITE, 1.1));
    }

    /**
     * Verifies the post-gamma threshold, repeated sends, and the neutral fast path in highlight mode.
     */
    @Test
    void highlightFramesUseTheCaptureGammaWithoutMutatingTheSource() {
        Color[] source = {new Color(0, 156, 0), new Color(0, 202, 0), Color.WHITE};
        WhiteBalance balance = new WhiteBalance(100, 92, 100, true);
        Color[] expected = {new Color(0, 156, 0), new Color(0, 193, 0), new Color(255, 235, 255)};
        assertArrayEquals(expected, balance.apply(source, 2.2));
        assertArrayEquals(expected, balance.apply(source, 2.2));
        assertEquals(new Color(0, 202, 0), balance.apply(source, 1.0)[1]);
        assertSame(source, new WhiteBalance(100, 100, 100, true).apply(source, 2.2));
        assertEquals(new Color(0, 171, 0), new WhiteBalance(100, 0, 100, true).apply(new Color(0, 171, 0), 1.8));
    }

    /**
     * Checks that repeated correction starts from the original frame and that neutral gains reuse it.
     */
    @Test
    void repeatedSendsCorrectAllLedsWithoutChangingTheOriginalFrame() {
        Color[] original = {Color.WHITE, new Color(50, 100, 200), Color.BLACK};
        Color[] expected = {new Color(255, 235, 255), new Color(50, 92, 200), Color.BLACK};
        WhiteBalance correction = new WhiteBalance(100, 92, 100);

        assertArrayEquals(expected, correction.apply(original));
        assertArrayEquals(expected, correction.apply(original));
        assertArrayEquals(new Color[]{Color.WHITE, new Color(50, 100, 200), Color.BLACK}, original);
        assertSame(original, WhiteBalance.NEUTRAL.apply(original));
    }
}
