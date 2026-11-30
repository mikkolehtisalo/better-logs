package org.graylog.plugins.betterlogs;

import org.graylog2.plugin.Plugin;
import org.graylog2.plugin.PluginMetaData;
import org.graylog2.plugin.PluginModule;

import java.util.Collection;
import java.util.Collections;

/**
 * Entry point for the plugin. Graylog discovers this class via the
 * {@code java.util.ServiceLoader} file at
 * {@code META-INF/services/org.graylog2.plugin.Plugin} and asks it for the
 * plugin's metadata and Guice modules.
 */
public class BetterLogsPlugin implements Plugin {
    @Override
    public PluginMetaData metadata() {
        return new BetterLogsMetaData();
    }

    @Override
    public Collection<PluginModule> modules() {
        return Collections.singletonList(new BetterLogsModule());
    }
}
