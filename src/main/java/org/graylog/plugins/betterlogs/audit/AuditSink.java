package org.graylog.plugins.betterlogs.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Single emission point for audit records. All the capture hooks build an event
 * here instead of logging free text, so the output format and destination live
 * in one place.
 *
 * <p>Records are emitted as one JSON object per line on a dedicated logger named
 * {@value #AUDIT_LOGGER_NAME}. That logger is the seam operators use to route
 * audit records independently of Graylog's noisy main log — see the log4j2.xml
 * examples shipped with the plugin. Out of the box (no log4j2 change) the logger
 * is additive, so records also appear on the console, which is convenient for
 * development and the integration tests.
 *
 * <p>Each record is self-contained: it carries its own {@code timestamp} and
 * {@code event} type, so it survives being shipped to a file or a log group
 * without depending on the surrounding log framing.
 *
 * <p>Emission never throws: serialization failures are logged to the plugin's
 * own logger and swallowed, so a malformed field can never disturb the Graylog
 * operation that produced the event.
 */
@Singleton
public class AuditSink {
    /** Dedicated logger operators target in log4j2.xml to separate audit output. */
    public static final String AUDIT_LOGGER_NAME = "graylog-audit";

    private static final Logger AUDIT = LoggerFactory.getLogger(AUDIT_LOGGER_NAME);
    private static final Logger LOG = LoggerFactory.getLogger(AuditSink.class);

    private final ObjectMapper objectMapper;

    @Inject
    public AuditSink() {
        // A plain mapper: our records are maps of strings/numbers/lists, so no
        // custom modules are needed and the output is predictable.
        this.objectMapper = new ObjectMapper();
    }

    /** Start building an audit record of the given event type. */
    public Event event(String type) {
        return new Event(type);
    }

    /** A single audit record under construction. Not thread-safe; use once. */
    public final class Event {
        private final Map<String, Object> fields = new LinkedHashMap<>();

        private Event(String type) {
            fields.put("timestamp", Instant.now().toString());
            fields.put("event", type);
        }

        /** Add a field. Null values are kept so the schema stays stable. */
        public Event field(String key, Object value) {
            fields.put(key, value);
            return this;
        }

        /** Serialize and write the record. Never throws. */
        public void emit() {
            try {
                AUDIT.info(objectMapper.writeValueAsString(fields));
            } catch (Exception e) {
                LOG.warn("better-logs: failed to emit audit record {}", fields, e);
            }
        }
    }
}
