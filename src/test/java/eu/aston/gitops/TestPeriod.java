package eu.aston.gitops;

import eu.aston.gitops.utils.Period;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.time.Duration;

public class TestPeriod {

    @Test
    public void testUnits() {
        Assertions.assertEquals(Duration.ofSeconds(30), Period.parse("30s"));
        Assertions.assertEquals(Duration.ofMinutes(5), Period.parse("5m"));
        Assertions.assertEquals(Duration.ofHours(2), Period.parse("2h"));
        Assertions.assertEquals(Duration.ofDays(1), Period.parse("1d"));
    }

    @Test
    public void testBareNumberIsSeconds() {
        Assertions.assertEquals(Duration.ofSeconds(90), Period.parse("90"));
    }

    @Test
    public void testWhitespaceAndCase() {
        Assertions.assertEquals(Duration.ofMinutes(5), Period.parse("  5M "));
    }

    @Test
    public void testOff() {
        Assertions.assertNull(Period.parse(null), "null is off");
        Assertions.assertNull(Period.parse(""), "empty is off");
        Assertions.assertNull(Period.parse("0"), "zero is off");
        Assertions.assertNull(Period.parse("0m"), "zero is off");
    }

    @Test
    public void testInvalid() {
        Assertions.assertThrows(IllegalArgumentException.class, () -> Period.parse("abc"));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Period.parse("5x"));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Period.parse("-5m"));
    }
}
