# Configuration — audit output and routing

## Audit record format

Every captured event is emitted as a **single JSON record per line** on a
dedicated logger named **`graylog-audit`**. Each record is self-contained
(carries its own `timestamp` and `event` type):

```json
{"timestamp":"2026-11-30T18:07:40.123Z","event":"session_create","actor":"admin","session_id":"f0bd8dda-…"}
{"timestamp":"…","event":"user_roles_update","actor":"admin","target_user":"auditee","roles":["reader","pipelines manager"]}
{"timestamp":"…","event":"search_query","actor":"admin","query":"source:firewall","streams":["000…001"],"timerange":"RelativeRange{…}"}
{"timestamp":"…","event":"entity_share_grant","actor":"admin","entity_type":"stream","entity_id":"000…001","entity_title":"Default Stream","grantee_type":"user","grantee_id":"6b0…","grantee_title":"Audit Ee","capability":"VIEW"}
```

Event types: `session_create`, `user_roles_update`, `search_query`,
`entity_share_grant`, `entity_share_update`, `entity_share_revoke`.

## Routing

The plugin only *produces* the `graylog-audit` stream; **where it goes is
controlled by Graylog's own `log4j2.xml`**, so the same jar works everywhere —
only the log config differs per environment. Out of the box (no config change)
the records also appear on the console, which is handy for development.

Add the appender + logger from
[../examples/log4j2-audit-snippet.xml](../examples/log4j2-audit-snippet.xml) to
Graylog's `log4j2.xml`:

- on-prem (deb/rpm): `/etc/graylog/server/log4j2.xml`
- docker / ECS image: mount a custom `log4j2.xml` and point Graylog at it with
  `-Dlog4j.configurationFile=/path/to/log4j2.xml` (e.g. via
  `GRAYLOG_SERVER_JAVA_OPTS`)

`additivity="false"` keeps audit records out of the noisy main log, and the
`%m%n` layout makes the output clean JSON Lines.

### On-premises (no containers)

Route `graylog-audit` to a `RollingFile` appender at a path Graylog can write
(e.g. `/var/lib/graylog-server/audit/audit.log`). That file *is* your audit log.

### ECS Fargate (Graylog stdout already going to CloudWatch)

The `awslogs` driver sends *all* container stdout to one log group with no
content split, so you cannot separate audit records at that layer. Instead:

- Route `graylog-audit` to the same `RollingFile` on the task storage, and run a
  **Fluent Bit / CloudWatch agent sidecar** that tails `audit.log` and ships it
  to a dedicated **audit log group**. Graylog's own stdout noise keeps flowing to
  its existing group, untouched.
- Alternative: use **FireLens** as the container log driver and match the JSON
  audit records by their `event` key to route them to the audit group.
