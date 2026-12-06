package eu.aston.gitops.utils;

import java.time.Duration;

public class Period {

    private Period() {
    }

    /**
     * Parses a period such as 30s, 5m, 2h or 1d. A bare number is read as seconds.
     * Returns null for null/empty input, throws IllegalArgumentException for anything unparseable.
     */
    public static Duration parse(String value) {
        if (value == null) {
            return null;
        }
        String v = value.trim().toLowerCase();
        if (v.isEmpty()) {
            return null;
        }
        char unit = v.charAt(v.length() - 1);
        String number = Character.isDigit(unit) ? v : v.substring(0, v.length() - 1).trim();
        long amount;
        try {
            amount = Long.parseLong(number);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("invalid period " + value);
        }
        if (amount < 0) {
            throw new IllegalArgumentException("negative period " + value);
        }
        Duration d = switch (Character.isDigit(unit) ? 's' : unit) {
            case 's' -> Duration.ofSeconds(amount);
            case 'm' -> Duration.ofMinutes(amount);
            case 'h' -> Duration.ofHours(amount);
            case 'd' -> Duration.ofDays(amount);
            default -> throw new IllegalArgumentException("invalid period unit in " + value);
        };
        return d.isZero() ? null : d;
    }
}
