package es.ulpgc.bigdata.worker;

import java.util.Locale;
import java.util.Map;

/**
 * Reads one environment variable with its default and its range. An invalid value is a
 * {@link ConfigException} that names the variable (plan §4.5): the worker does not start.
 */
public final class Env {

    private Env() {
    }

    /** @param byDefault null when the variable is required */
    public static String text(Map<String, String> env, String name, String byDefault) {
        String value = env.get(name);
        if (value != null && !value.isBlank()) {
            return value.trim();
        }
        if (byDefault == null) {
            throw new ConfigException(name, "not set");
        }
        return byDefault;
    }

    public static int number(Map<String, String> env, String name, int byDefault, int min, int max) {
        String value = text(env, name, Integer.toString(byDefault));
        try {
            int n = Integer.parseInt(value);
            if (n >= min && n <= max) {
                return n;
            }
        } catch (NumberFormatException e) {
            // the same message
        }
        throw new ConfigException(name, "'" + value + "' is not an integer from " + min + " to " + max);
    }

    /** {@code on} or {@code off}, in any case. */
    public static boolean onOff(Map<String, String> env, String name, boolean byDefault) {
        String value = text(env, name, byDefault ? "on" : "off").toLowerCase(Locale.ROOT);
        return switch (value) {
            case "on" -> true;
            case "off" -> false;
            default -> throw new ConfigException(name, "'" + value + "' is neither on nor off");
        };
    }
}
