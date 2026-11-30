# CLAUDE.md

Guidance for AI agents working in this repo. Keep it accurate; update it when the
facts below change.

## What this is

A Graylog **audit** plugin: it hooks Graylog's internals to emit a JSON audit
trail (logins, role changes, searches, stream sharing). See [README.md](README.md)
for features and [docs/](docs/) for usage/dev detail.

## Build — do NOT run `mvn` or `javac` directly

There is **no JDK or Maven on the host** (only a JRE). All builds run in a
container via:

```bash
./build.sh          # -> dist/better-logs.jar   (containerized Maven + JDK 21)
./build.sh clean    # also clears the cached Maven deps
```

Graylog 7.2 is compiled for **Java 21** (class file v65) — building with JDK 17
fails. Dependencies are cached in the `better-logs-m2` Podman volume.

## Critical invariant — never throw into Graylog

The hooks run **synchronously inside Graylog's own code paths**: `AuditLogEventSender`
inside login (`SessionCreator`) and user updates, `SearchQueryAuditValidator`
inside search execution, `StreamShareAuditListener` on the event bus. An
exception there can break logins/searches/sharing. Every hook is wrapped
defensively and `AuditSink.emit()` never throws. **Preserve this** in any edit —
Priority 1 is "don't break Graylog," Priority 2 is "keep auditing."

## This plugin rides on Graylog INTERNAL APIs

The hooks use internal seams (`AuditEventSender` + untyped context-map keys,
`SearchValidator`, `EntitySharesUpdateEvent`, `AuditActor` URN format), not the
documented plugin SPI. They have **no cross-version stability guarantee**. When
adding or verifying a hook, confirm the real signatures/behavior by decompiling
the cached server jar — this is the core workflow of this repo:

```bash
podman run --rm -v better-logs-m2:/m2:ro \
  docker.io/library/maven:3.9-eclipse-temurin-21 \
  javap -p -c -classpath /m2/repository/org/graylog2/graylog2-server/7.2.2/graylog2-server-7.2.2.jar \
  org.graylog2.audit.AuditEventSender          # <- fqcn to inspect
```

When the exact context-map keys or behavior are unclear, prefer confirming
empirically (trigger the action, read the container log) over guessing.

## Version coupling

`graylog.version` in `pom.xml` must match the target Graylog server, and the
build JDK and `docker-compose.yml` image tags track it. On any Graylog version
bump: update the version, rebuild, and **run the harness** (below) — it is the
safety net that turns silent internal-API drift into a failing test.

## Architecture (where the four captures live)

All four emit through one seam, `audit/AuditSink.java`, which writes JSON to the
dedicated `graylog-audit` logger (routing is operator-side via `log4j2.xml`).
They attach via three different Guice mechanisms, wired in `BetterLogsModule`:

- `AuditLogEventSender` — overrides `AuditEventSender` via `OptionalBinder`
  (sessions + role changes).
- `SearchQueryAuditValidator` — a `SearchValidator` added to a `Multibinder`
  (searches).
- `StreamShareAuditListener` — `@Subscribe` on the server `EventBus` (sharing).

## Test / iterate

```bash
./test/run-tests.sh          # build + (re)deploy + assert all audit events fire
./build.sh && podman-compose restart graylog   # quick iterate (jar is bind-mounted)
```

The stack needs `sudo sysctl -w vm.max_map_count=262144` once, and the first-ever
boot stops at a one-time preflight wizard (see docs/DEVELOPMENT.md).

## Deploying this plugin on AWS ECS Fargate

If the task is CDK/ECS IaC for injecting the plugin + routing audit output to
CloudWatch, start from [docs/DEPLOYMENT-ECS.md](docs/DEPLOYMENT-ECS.md) — it has
the verified image paths (plugin dir, log4j2 location, runtime uid) and the
sidecar routing pattern, with the unverified bits flagged.
