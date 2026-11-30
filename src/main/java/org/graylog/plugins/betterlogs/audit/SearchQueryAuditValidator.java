package org.graylog.plugins.betterlogs.audit;

import com.google.inject.Inject;
import org.graylog.plugins.views.search.Query;
import org.graylog.plugins.views.search.Search;
import org.graylog.plugins.views.search.engine.BackendQuery;
import org.graylog.plugins.views.search.engine.validation.SearchValidator;
import org.graylog.plugins.views.search.errors.SearchError;
import org.graylog.plugins.views.search.permissions.SearchUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.Set;

/**
 * Captures user searches by piggy-backing on the pluggable search-validation
 * framework.
 *
 * <p>Every search in the Views engine — the message search page and dashboard
 * widgets, run synchronously or as a polled async job — goes through
 * {@code SearchExecutor.prepareAndExecuteSearchJob()}, which calls
 * {@code SearchValidation.validate(Search, SearchUser)} exactly once before the
 * query is handed to the backend. Graylog collects all
 * {@link SearchValidator}s from a Guice multibinder and runs them there, so
 * contributing one is a clean way to observe (and, if we wanted, veto) every
 * search. We only observe: we log and always return "no errors".
 *
 * <p>At this point we have the {@link SearchUser} (hence the username) and the
 * fully normalized {@link Search}, where each {@link Query} carries its Lucene
 * query string, the selected streams, and the time range. The native
 * OpenSearch/Elasticsearch JSON is generated later, inside the query backend,
 * and is not available here — see the class comment in the module for why
 * capturing that is a separate, harder hook.
 *
 * <p>Validators run inside the search execution path, so this code must never
 * throw: an exception here would fail the user's search. Everything is wrapped
 * defensively.
 */
public class SearchQueryAuditValidator implements SearchValidator {
    private static final Logger LOG = LoggerFactory.getLogger(SearchQueryAuditValidator.class);

    private final AuditSink auditSink;

    @Inject
    public SearchQueryAuditValidator(AuditSink auditSink) {
        this.auditSink = auditSink;
    }

    @Override
    public Set<SearchError> validate(Search search, SearchUser searchUser) {
        try {
            final String username = searchUser.username();
            for (Query query : search.queries()) {
                try {
                    logQuery(username, query);
                } catch (Exception e) {
                    // One malformed query must not drop the others.
                    LOG.warn("Failed to audit-log a query", e);
                }
            }
        } catch (Exception e) {
            // Never let audit logging break a search.
            LOG.warn("Failed to audit-log search", e);
        }
        return Collections.emptySet();
    }

    @Override
    public Set<SearchError> validate(Query query, SearchUser searchUser) {
        // Graylog's executor validates at the Search level (the overload above),
        // so this per-query overload is a no-op to avoid double logging.
        return Collections.emptySet();
    }

    private void logQuery(String username, Query query) {
        final BackendQuery backendQuery = query.query();
        final String lucene = backendQuery == null ? "" : backendQuery.queryString();
        auditSink.event("search_query")
                .field("actor", username)
                .field("query", lucene)
                .field("streams", query.usedStreamIds())
                .field("timerange", String.valueOf(query.timerange()))
                .emit();
    }
}
