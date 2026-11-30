package org.graylog.plugins.betterlogs.audit;

import com.google.inject.Inject;
import org.graylog2.audit.AuditActor;
import org.graylog2.audit.AuditEventSender;
import org.graylog2.audit.AuditEventType;
import org.graylog2.audit.AuditEventTypes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Custom {@link AuditEventSender} that emits audit records to the server log.
 *
 * <p>Graylog OSS binds {@link org.graylog2.audit.NullAuditEventSender} as the
 * default audit sink (it discards everything). We override that binding (see
 * {@code BetterLogsModule}) so every audit event in the server flows through
 * here instead. All audit events — REST-annotated actions, session create and
 * delete, etc. — are routed to this single sender.
 *
 * <p>For now we only act on session creation. {@code SessionCreator} is the one
 * place that emits {@link AuditEventTypes#SESSION_CREATE}, and the only caller
 * of it is {@code SessionsResource} (the {@code POST /system/sessions}
 * endpoint). Every authentication type funnels through there — internal
 * username/password, access tokens, and trusted-header ({@code REMOTE_USER})
 * logins alike — so hooking the session-create event catches them all without
 * caring how the user authenticated.
 *
 * <p>The event carries everything we need: the username is the audit actor
 * ({@code urn:graylog:user:<name>}) and the session id is in the context map
 * under {@code session_id}.
 *
 * <p><b>Safety:</b> this sender is invoked synchronously from Graylog's own code
 * paths — {@code SessionCreator} during login, {@code UsersResource} during user
 * updates, and the REST audit filter for every {@code @AuditEvent} endpoint. An
 * exception thrown here would propagate into those operations and fail them, so
 * everything is wrapped defensively: we never throw back into the caller.
 */
public class AuditLogEventSender implements AuditEventSender {
    private static final Logger LOG = LoggerFactory.getLogger(AuditLogEventSender.class);

    /** Prefix that {@code AuditActor.user(name)} puts in front of the username. */
    private static final String USER_URN_PREFIX = "urn:graylog:user:";

    /** Context key SessionCreator uses for the Shiro session id. */
    private static final String CONTEXT_SESSION_ID = "session_id";

    /** Context keys UsersResource.setUserRoles() uses for the user_roles:update event. */
    private static final String CONTEXT_ROLES = "roles";
    private static final String CONTEXT_USERNAME = "userName";

    private final AuditSink auditSink;

    @Inject
    public AuditLogEventSender(AuditSink auditSink) {
        this.auditSink = auditSink;
    }

    @Override
    public void success(AuditActor actor, AuditEventType type) {
        handle(actor, type, Map.of());
    }

    @Override
    public void success(AuditActor actor, AuditEventType type, Map<String, Object> context) {
        handle(actor, type, context);
    }

    @Override
    public void failure(AuditActor actor, AuditEventType type) {
        // Failures (e.g. invalid credentials on session create) are ignored for now.
    }

    @Override
    public void failure(AuditActor actor, AuditEventType type, Map<String, Object> context) {
        // Failures (e.g. invalid credentials on session create) are ignored for now.
    }

    private void handle(AuditActor actor, AuditEventType type, Map<String, Object> context) {
        try {
            final String typeString = (type == null) ? null : type.toTypeString();
            if (typeString == null) {
                return;
            }
            final Map<String, Object> ctx = (context == null) ? Map.of() : context;
            switch (typeString) {
                case AuditEventTypes.SESSION_CREATE ->
                        auditSink.event("session_create")
                                .field("actor", username(actor))
                                .field("session_id", required(ctx, CONTEXT_SESSION_ID, typeString))
                                .emit();

                // UsersResource.setUserRoles() fires this whenever a user's role set
                // changes via user-create or user-edit (the path the web UI uses).
                // "roles" is the full resulting role set, not just the added role.
                // The dedicated PUT /roles/{role}/members/{user} endpoint is NOT
                // audited by Graylog OSS, so role changes made only through that API
                // are not captured here.
                case AuditEventTypes.USER_ROLES_UPDATE ->
                        auditSink.event("user_roles_update")
                                .field("actor", username(actor))
                                .field("target_user", required(ctx, CONTEXT_USERNAME, typeString))
                                .field("roles", roleList(required(ctx, CONTEXT_ROLES, typeString)))
                                .emit();

                default -> {
                    // Other audit events are not handled yet.
                }
            }
        } catch (Exception e) {
            // MUST NOT propagate: we run inside login / user-update / REST audit.
            LOG.warn("better-logs: failed to process audit event; audit line may be missing", e);
        }
    }

    /**
     * Reads a context value we expect Graylog to populate. If it is missing, the
     * audit context shape has likely drifted in a Graylog update — we emit a
     * WARN so the gap is visible rather than silently logging {@code null}, and
     * still return what we have so the line is not lost entirely.
     */
    private Object required(Map<String, Object> context, String key, String typeString) {
        final Object value = context.get(key);
        if (value == null) {
            LOG.warn("better-logs: audit event '{}' is missing expected context key '{}' "
                            + "(Graylog's audit context may have changed); keys present: {}",
                    typeString, key, context.keySet());
        }
        return value;
    }

    /** Graylog gives the role set as a comma-joined string; split it for JSON. */
    private Object roleList(Object roles) {
        if (roles instanceof String s) {
            return s.isBlank() ? List.of() : Arrays.asList(s.split("\\s*,\\s*"));
        }
        return roles; // null or an already-structured value: pass through
    }

    private String username(AuditActor actor) {
        final String urn = (actor == null) ? null : actor.urn();
        if (urn == null) {
            return null;
        }
        if (urn.startsWith(USER_URN_PREFIX)) {
            return urn.substring(USER_URN_PREFIX.length());
        }
        // URN format drifted (or a non-user actor): return it verbatim so the
        // value is still recognizable in the log rather than silently wrong.
        return urn;
    }
}
