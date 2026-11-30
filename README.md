# Better Logs — Graylog audit plugin

A Graylog plugin that produces a proper **audit trail** for security-relevant
actions and emits it as **structured JSON**, routable to its own file or log
group. It exists because Graylog OSS auditing is inadequate and Enterprise isn't
always an option.

Built for **Graylog 7.2** (Java 21).

## Features

Each event is emitted as a one-line JSON record (actor, target, and context)
with names resolved where possible:

- **Session creation** — every login, regardless of method (internal
  username/password, access tokens, and trusted-header / `REMOTE_USER`).
- **Role assignment changes** — who changed whose roles, and to what.
- **Log searches** — who searched for what: the Lucene query, selected streams,
  and time range.
- **Stream / entity sharing** — grant, change, and revoke of access, including
  the access level (`VIEW` / `MANAGE` / `OWN`); also covers dashboards, saved
  searches, etc.

Plus:

- **Structured JSON** on a dedicated `graylog-audit` logger, so audit output can
  be separated from Graylog's noisy main log and shipped to a file (on-prem) or
  a dedicated log group (e.g. CloudWatch on ECS) — see
  [docs/CONFIGURATION.md](docs/CONFIGURATION.md).
- **Safe by design** — the hooks run inside Graylog's own login/search/sharing
  code paths and are wrapped so they can never throw into them; audit failures
  degrade gracefully instead of disrupting Graylog.

## Quickstart

1. **Build** the plugin jar (no local JDK/Maven needed — the build runs in a
   container; see [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)):

   ```bash
   ./build.sh          # -> dist/better-logs.jar
   ```

2. **Install** — copy the jar into Graylog's plugin directory and restart
   Graylog:

   ```bash
   cp dist/better-logs.jar /usr/share/graylog/plugin/    # or your GRAYLOG_PLUGIN_DIR
   # then restart the Graylog server
   ```

   It appears under **System → Nodes → *node* → Plugins** once loaded.

3. **Route the audit output** — records are written as JSON on the
   `graylog-audit` logger. To send them to a dedicated file or log group, add the
   appender from [examples/log4j2-audit-snippet.xml](examples/log4j2-audit-snippet.xml)
   to Graylog's `log4j2.xml`. Full guidance (on-prem file, ECS/CloudWatch) is in
   [docs/CONFIGURATION.md](docs/CONFIGURATION.md).

## Documentation

- **[docs/CONFIGURATION.md](docs/CONFIGURATION.md)** — audit record format and
  how to route it per environment.
- **[docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)** — building, the local Podman
  test stack, and the integration-test harness.
- **[docs/DEPLOYMENT-ECS.md](docs/DEPLOYMENT-ECS.md)** — pointers for deploying on
  AWS ECS Fargate with CDK (plugin injection + audit routing to CloudWatch).

## License

Copyright © 2026 Mikko Lehtisalo.

Licensed under the **Server Side Public License, v1 (SSPL)** — see
[LICENSE](LICENSE). This matches Graylog's own license: the plugin links against
SSPL-licensed `graylog2-server`, which has no linking exception, so a derivative
plugin inherits SSPL. (This is the same license other third-party Graylog plugins
use.)
