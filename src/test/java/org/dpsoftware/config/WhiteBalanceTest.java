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
