# Development

How to build the plugin and run it against a local Graylog for development.

## Requirements

- **Podman** (rootless is fine). No JDK or Maven on the host — the build runs in
  a container.
- Graylog 7.2 is compiled for **Java 21**, so the build uses a JDK 21 image. The
  `graylog.version` property in `pom.xml` must match the Graylog server you
  deploy into.

## Project layout

```
pom.xml                 Maven build (self-contained, no Graylog parent POM)
build.sh                Builds the jar inside a Maven + JDK 21 container
docker-compose.yml      Graylog 7.2 + Data Node + MongoDB test stack
.env                    Local secrets for the stack (generated, git-ignored)
examples/               log4j2.xml routing snippet
test/                   Integration-test harness
src/main/java/org/graylog/plugins/betterlogs/
    BetterLogsPlugin.java       ServiceLoader entry point
    BetterLogsMetaData.java     Name/version/author shown in the UI
    BetterLogsModule.java       Guice module — wires up the hooks
    audit/
        AuditSink.java              JSON emission -> the "graylog-audit" logger
        AuditLogEventSender.java    Sessions + role changes (AuditEventSender)
        SearchQueryAuditValidator.java  Searches (SearchValidator multibinder)
        StreamShareAuditListener.java   Sharing (EventBus @Subscribe)
src/main/resources/META-INF/services/org.graylog2.plugin.Plugin
```

## Build

```bash
./build.sh          # compiles in a container, outputs dist/better-logs.jar
./build.sh clean    # also clears target/ and the cached Maven dependencies
```

Downloaded dependencies are cached in a Podman named volume (`better-logs-m2`),
so repeat builds are fast. The finished jar lands at `dist/better-logs.jar`,
which is the path `docker-compose.yml` mounts into Graylog.

## Run Graylog with the plugin

1. **Secrets** — `.env` is generated with a random password secret and the admin
   password set to `admin`. To regenerate:

   ```bash
   SECRET=$(head -c 48 /dev/urandom | od -An -tx1 | tr -d ' \n')
   SHA=$(printf admin | sha256sum | cut -d' ' -f1)
   printf 'GRAYLOG_PASSWORD_SECRET=%s\nGRAYLOG_ROOT_PASSWORD_SHA2=%s\n' "$SECRET" "$SHA" > .env
   ```

2. **Host kernel setting (needs elevated rights)** — the Data Node runs
   OpenSearch, which requires a raised memory-map limit on the host:

   ```bash
   sudo sysctl -w vm.max_map_count=262144
   # persist across reboots:
   echo 'vm.max_map_count=262144' | sudo tee /etc/sysctl.d/99-graylog.conf
   ```

3. **Build, then start the stack:**

   ```bash
   ./build.sh
   podman-compose up -d
   ```

4. Open <http://127.0.0.1:9000/> and log in as **admin** / **admin**. First boot
   takes a couple of minutes while the Data Node initializes, and stops once at a
   **preflight setup wizard** — complete it in the browser that first time.
   Subsequent boots (including Graylog version bumps that keep the volumes) come
   up without preflight.

Verify the plugin loaded:

```bash
podman-compose logs graylog | grep -i "better logs"   # -> "Better Logs plugin loaded."
```

### After changing plugin code

```bash
./build.sh && podman-compose restart graylog
```

The jar is mounted read-only into the running container, so a rebuild + restart
is all that's needed — no image rebuild.

### Stop / clean up

```bash
podman-compose down          # stop containers, keep data volumes
podman-compose down -v       # also delete MongoDB / Data Node / Graylog data
```

## Testing

`test/run-tests.sh` is the regression safety net — run it after a plugin change
or a **Graylog image bump** to confirm every audited event still fires:

```bash
./test/run-tests.sh
```

It builds the plugin, restarts Graylog with the fresh jar, waits for readiness,
then runs `test/audit_harness.py`, which drives a real action through the REST
API for each hook and asserts the matching JSON audit record appears:

| Test | Action | Asserted record (`event`) |
|------|--------|---------------------------|
| `session_create` | log in | `session_create` |
| `user_roles_update` | create a user with a role | `user_roles_update` |
| `search_query` | run a Views search | `search_query` |
| `stream_share` | share + unshare a stream | `entity_share_grant` / `entity_share_revoke` |

Exit code is non-zero if any check fails. Because the plugin hooks Graylog
*internal* seams, these tests are what turn a silent audit-coverage regression on
upgrade into a loud, visible failure.

Run just the assertions against an already-running stack:

```bash
python3 test/audit_harness.py
```

Env overrides: `GRAYLOG_URL`, `GRAYLOG_USER`, `GRAYLOG_PASS`, `GRAYLOG_CONTAINER`.

> The harness reads audit records from the container's stdout, which works
> because the test stack uses Graylog's default (additive) logging. If you apply
> the `additivity="false"` routing from [CONFIGURATION.md](CONFIGURATION.md) to
> the *test* stack, records go to the file only and the harness would need to be
> pointed at that file instead.

## Notes on Podman privileges

- **Build** and **`podman-compose up`** work rootless.
- `sudo sysctl -w vm.max_map_count=262144` is the one step that needs elevated
  rights — without it the Data Node / OpenSearch container fails to start.
- The compose file sets `memlock` ulimits to unlimited for the Data Node. If
  rootless Podman refuses them, lower your rootless limits or run the stack under
  `sudo podman-compose`.
