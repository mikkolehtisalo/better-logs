package org.graylog.plugins.betterlogs;

import org.graylog2.plugin.PluginMetaData;
import org.graylog2.plugin.ServerStatus;
import org.graylog2.plugin.Version;

import java.net.URI;
import java.util.Collections;
import java.util.Set;

/**
 * Describes the plugin to Graylog. The metadata is what shows up under
 * "System / Nodes" and the plugins list in the Graylog web interface.
 */
public class BetterLogsMetaData implements PluginMetaData {
    private static final String PLUGIN_PROPERTIES =
            "org.graylog.plugins.better-logs/graylog-plugin.properties";

    @Override
    public String getUniqueId() {
        return "org.graylog.plugins.betterlogs.BetterLogsPlugin";
    }

    @Override
    public String getName() {
        return "Better Logs";
    }

    @Override
    public String getAuthor() {
        return "Mikko Lehtisalo";
    }

    @Override
    public URI getURL() {
        return URI.create("https://github.com/mikkolehtisalo/better-logs");
    }

    @Override
    public Version getVersion() {
        return Version.from(1, 0, 0);
    }

    @Override
    public String getDescription() {
        return "Audit trail for security-relevant actions (logins, role changes, "
                + "searches, stream sharing), emitted as structured JSON.";
    }

    @Override
    public Version getRequiredVersion() {
        // Minimum Graylog server version this plugin can run against.
        return Version.from(7, 2, 0);
    }

    @Override
    public Set<ServerStatus.Capability> getRequiredCapabilities() {
        return Collections.emptySet();
    }
}
