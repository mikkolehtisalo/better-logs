package org.graylog.plugins.betterlogs.audit;

import com.google.common.eventbus.EventBus;
import com.google.common.eventbus.Subscribe;
import com.google.inject.Inject;
import org.graylog.grn.GRN;
import org.graylog.grn.GRNDescriptor;
import org.graylog.grn.GRNDescriptorService;
import org.graylog.security.events.EntitySharesUpdateEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Audits entity sharing changes — the mechanism behind "Share" on a stream (and
 * any other shareable entity: dashboards, saved searches, etc.).
 *
 * <p>Graylog's multi-tenancy works by granting users (or teams) a capability on
 * an entity. {@code EntitySharesService} applies those grants and then posts an
 * {@link EntitySharesUpdateEvent} on the server event bus. We subscribe to it.
 * The event is a clean diff:
 * <ul>
 *   <li>{@code creates()} — a grantee that had <em>no</em> access now has some.
 *       This is the important no-rights &rarr; rights transition.</li>
 *   <li>{@code deletes()} — a grantee's access was removed entirely
 *       (rights &rarr; no-rights).</li>
 *   <li>{@code updates()} — the capability changed, e.g. VIEW &rarr; MANAGE.</li>
 * </ul>
 * Each {@code Share} names the grantee (a user/team GRN) and the capability
 * ({@code VIEW} / {@code MANAGE} / {@code OWN}); the event names the acting user
 * and the target entity.
 *
 * <p>Subscribing this way (rather than via our {@code AuditEventSender}) gives
 * us the full before/after diff in one place. Handler exceptions are swallowed
 * by the event bus, but we still guard defensively.
 */
public class StreamShareAuditListener {
    private static final Logger LOG = LoggerFactory.getLogger(StreamShareAuditListener.class);

    private final GRNDescriptorService grnDescriptorService;
    private final AuditSink auditSink;

    @Inject
    public StreamShareAuditListener(EventBus serverEventBus,
                                    GRNDescriptorService grnDescriptorService,
                                    AuditSink auditSink) {
        this.grnDescriptorService = grnDescriptorService;
        this.auditSink = auditSink;
        // Register for events on the same bus EntitySharesService posts to.
        serverEventBus.register(this);
    }

    @Subscribe
    public void onEntitySharesUpdate(EntitySharesUpdateEvent event) {
        try {
            final String actor = event.user().getName();
            final GRN entity = event.entity();

            for (EntitySharesUpdateEvent.Share share : event.creates()) {
                emit("entity_share_grant", actor, entity, share).emit();
            }
            for (EntitySharesUpdateEvent.Share share : event.updates()) {
                emit("entity_share_update", actor, entity, share)
                        .field("former_capability",
                                share.formerCapability().map(Object::toString).orElse(null))
                        .emit();
            }
            for (EntitySharesUpdateEvent.Share share : event.deletes()) {
                emit("entity_share_revoke", actor, entity, share).emit();
            }
        } catch (Exception e) {
            // Never let audit logging interfere with the sharing operation.
            LOG.warn("Failed to audit-log entity shares update", e);
        }
    }

    /** Build the common fields shared by grant/update/revoke records. */
    private AuditSink.Event emit(String eventType, String actor, GRN entity,
                                 EntitySharesUpdateEvent.Share share) {
        final AuditSink.Event ev = auditSink.event(eventType).field("actor", actor);
        addGrn(ev, "entity", entity);
        addGrn(ev, "grantee", share.grantee());
        ev.field("capability", String.valueOf(share.capability()));
        return ev;
    }

    /**
     * Add {@code <prefix>_type}, {@code <prefix>_id} and (if resolvable)
     * {@code <prefix>_title} for a GRN. Title resolution hits the database via
     * the descriptor providers, so it is wrapped paranoidly: any failure
     * (missing entity, resolver error, blank title) simply omits the title and
     * keeps the always-available type/id.
     */
    private void addGrn(AuditSink.Event ev, String prefix, GRN grn) {
        if (grn == null) {
            ev.field(prefix + "_id", null);
            return;
        }
        ev.field(prefix + "_type", grn.type()).field(prefix + "_id", grn.entity());
        try {
            final GRNDescriptor descriptor = grnDescriptorService.getDescriptor(grn);
            if (descriptor != null) {
                final String title = descriptor.title();
                if (title != null && !title.isBlank()) {
                    ev.field(prefix + "_title", title);
                }
            }
        } catch (Exception e) {
            LOG.debug("Could not resolve GRN {}; omitting title", grn, e);
        }
    }
}
