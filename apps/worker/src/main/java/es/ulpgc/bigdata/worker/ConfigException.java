package es.ulpgc.bigdata.worker;

/** An invalid or missing setting. The message always names the environment variable. */
public final class ConfigException extends RuntimeException {

    private final String variable;

    public ConfigException(String variable, String problem) {
        super(variable + ": " + problem);
        this.variable = variable;
    }

    public String variable() {
        return variable;
    }
}
