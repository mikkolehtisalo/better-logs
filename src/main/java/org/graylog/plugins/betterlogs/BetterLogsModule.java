package org.graylog.plugins.betterlogs;

import com.google.inject.Scopes;
import com.google.inject.multibindings.Multibinder;
import com.google.inject.multibindings.OptionalBinder;
import org.graylog.plugins.betterlogs.audit.AuditLogEventSender;
import org.graylog.plugins.betterlogs.audit.SearchQueryAuditValidator;
import org.graylog.plugins.betterlogs.audit.StreamShareAuditListener;
import org.graylog.plugins.views.search.engine.validation.SearchValidator;
import org.graylog2.audit.AuditEventSender;
import org.graylog2.plugin.PluginConfigBean;
import org.graylog2.plugin.PluginModule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.Set;

/**
 * Guice module for the plugin. This is where you wire up the components the
 * plugin contributes to Graylog: message inputs, outputs, REST resources,
 * periodicals, alarm callbacks, etc.
 *
 * For this hello-world it contributes nothing yet — it just logs on load so you
 * can confirm in the server log that the plugin was discovered and installed.
 */
public class BetterLogsModule extends PluginModule {
    private static final Logger LOG = LoggerFactory.getLogger(BetterLogsModule.class);

    @Override
    public Set<? extends PluginConfigBean> getConfigBeans() {
        return Collections.emptySet();
    }

    @Override
    protected void configure() {
        LOG.info("Better Logs plugin loaded.");

        // Override Graylog's default (no-op) AuditEventSender so every audit
        // event in the server is routed to our AuditLogEventSender. Graylog
        // binds NullAuditEventSender via OptionalBinder.setDefault(), which lets
        // us replace it here with setBinding().
        OptionalBinder.newOptionalBinder(binder(), AuditEventSender.class)
                .setBinding()
                .to(AuditLogEventSender.class)
                .in(Scopes.SINGLETON);

        // Capture user searches. Graylog runs every SearchValidator (collected
        // from this multibinder) once per search execution, with the user and
        // the full query available. We add ours alongside Graylog's built-in
        // validators to observe — not block — searches.
        Multibinder.newSetBinder(binder(), SearchValidator.class)
                .addBinding()
                .to(SearchQueryAuditValidator.class)
                .in(Scopes.SINGLETON);

        // Audit entity sharing (stream shares etc.). The listener registers
        // itself on the server event bus in its constructor, so it must be
        // eagerly instantiated.
        bind(StreamShareAuditListener.class).asEagerSingleton();
    }
}
