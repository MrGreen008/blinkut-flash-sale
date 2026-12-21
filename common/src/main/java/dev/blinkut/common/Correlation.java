package dev.blinkut.common;

import java.util.UUID;
import org.slf4j.MDC;

public final class Correlation {
    public static final String HEADER = "X-Correlation-ID";
    public static final String KEY = "correlation_id";

    private Correlation() {}

    public static UUID parse(String supplied) {
        if (supplied != null) {
            try { return UUID.fromString(supplied); }
            catch (IllegalArgumentException ignored) { }
        }
        return UUID.randomUUID();
    }

    public static UUID current() {
        return parse(MDC.get(KEY));
    }

    public static Scope use(UUID id) {
        var previous = MDC.get(KEY);
        MDC.put(KEY, id.toString());
        return () -> {
            if (previous == null) MDC.remove(KEY);
            else MDC.put(KEY, previous);
        };
    }

    public interface Scope extends AutoCloseable {
        @Override void close();
    }
}
