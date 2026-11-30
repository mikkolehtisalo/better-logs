# Deploying on ECS Fargate — starting pointers (AWS CDK)

Handoff notes for building the IaC that (1) injects this plugin into the Graylog
Fargate container and (2) routes its audit output to a dedicated CloudWatch log
group. This is a **starting point**, not a finished design — items marked
"VERIFY" were not tested here.

Scope: the **plugin + audit-routing** bits only. Standing up Graylog itself on
ECS (Data Node + MongoDB + OpenSearch, secrets, networking, load balancer) is a
much larger job and out of scope here — but note Graylog 7.2 needs the Data Node
architecture, so this is a multi-service deployment, not a single task.

## Verified facts about the `graylog/graylog:7.2` image

Confirmed by inspecting the running container:

| Thing | Value |
|-------|-------|
| Plugin directory | `/usr/share/graylog/plugin/` |
| log4j2 config path | `/usr/share/graylog/config/log4j2.xml` |
| How it's loaded | entrypoint already passes `-Dlog4j.configurationFile=/usr/share/graylog/config/log4j2.xml` — **no env var needed**, just put the file there |
| `GRAYLOG_HOME` | `/usr/share/graylog` |
| Runtime user | `uid=1100(graylog) gid=1100` — audit file paths and shared volumes must be writable by this uid |
| Extra JVM opts | append via `GRAYLOG_SERVER_JAVA_OPTS` (entrypoint honors it) if ever needed |

## Task 1 — inject the plugin (and log4j2) via a custom image

Fargate has no host bind mounts, so **bake both files into a custom image**. The
cleanest shape:

```dockerfile
# Dockerfile (CDK asset). Base tag MUST match the plugin's graylog.version.
FROM graylog/graylog:7.2
COPY better-logs.jar       /usr/share/graylog/plugin/
COPY log4j2.xml            /usr/share/graylog/config/log4j2.xml
```

- Build `better-logs.jar` first with `./build.sh` (it lands in `dist/`), then put
  it in the Docker build context.
- **Version coupling (critical):** the `FROM` tag and the jar's `graylog.version`
  (in `pom.xml`) must be the same Graylog version. See [../CLAUDE.md](../CLAUDE.md).
- CDK: `ecs.ContainerImage.fromAsset(dir)` or `ecr_assets.DockerImageAsset` builds
  and pushes this image to ECR automatically.
- Smoke-test the custom image locally (it loads into the dev stack the same way)
  and run `./test/run-tests.sh` before shipping — that's the regression net for
  Graylog-version drift.

## Task 2 — the log4j2.xml to bake in

Do **not** ship a bare file — start from the **image's own**
`/usr/share/graylog/config/log4j2.xml` so you keep Graylog's existing appenders,
then add the audit appender + logger from
[../examples/log4j2-audit-snippet.xml](../examples/log4j2-audit-snippet.xml).

For the container, point the `RollingFile` at a path on the **shared volume**
(Task 3), writable by uid 1100, e.g. `/audit/audit.log`. Keep `additivity="false"`
so audit records do **not** also go to stdout (otherwise they land in the main
CloudWatch group too). `%m%n` layout keeps the file clean JSON Lines.

## Task 3 — separate the audit stream into its own CloudWatch log group

`awslogs` ships **all** container stdout to one group with no content split, so
separation has to happen before/outside it. Recommended pattern:

```
graylog container ──stdout──> awslogs driver ──> CloudWatch "graylog" group (noise)
graylog container ──file────> /audit/audit.log  (shared volume)
                                      │  (tailed)
fluent-bit sidecar ───────────────────┘──────────> CloudWatch "graylog-audit" group
```

CDK building blocks:

- `taskDefinition.addVolume({ name: 'audit' })` — a task-scoped (ephemeral)
  volume; mount it in **both** containers via `mountPoints` at `/audit`.
- Graylog container: `logging: ecs.LogDrivers.awsLogs({ logGroup: noiseGroup })`.
- A second container running **Fluent Bit** (`amazon/aws-for-fluent-bit`) that
  tails `/audit/audit.log` and writes to the audit group.
- Two `logs.LogGroup`s (pre-create them in CDK with an explicit retention rather
  than relying on auto-create).
- Alternative to the sidecar: use **FireLens** as the Graylog container's log
  driver and content-route records by their `event` JSON key — avoids the file,
  but couples routing to log parsing.

## VERIFY / decide (not tested here)

- **IAM:** the task role needs `logs:CreateLogStream` + `logs:PutLogEvents` on the
  audit group (and `logs:CreateLogGroup` only if you let Fluent Bit auto-create).
- **Fluent Bit config:** `tail` input `Path /audit/audit.log` → `cloudwatch_logs`
  output with `log_group_name`, `log_stream_prefix`, `auto_create_group`. Confirm
  tail follows rotation and ignores the `*.log.gz` rotated files (tail the active
  file only).
- **Fargate ephemeral storage** is task-scoped and non-durable — fine for a
  tail-and-ship pipeline (Fluent Bit must ship promptly), but the file is not a
  system of record; CloudWatch is.
- **File permissions:** confirm `/audit` is writable by uid 1100 (volume mounts
  default to root-owned; may need an init step or a Fluent Bit image that doesn't
  care, and Graylog must be able to create/write the file).
- **Rotation sizing:** with a sidecar shipping continuously you can keep the
  `RollingFile` small; just cap disk so ephemeral storage isn't exhausted.

## See also

- [CONFIGURATION.md](CONFIGURATION.md) — audit record format and routing concepts.
- [../examples/log4j2-audit-snippet.xml](../examples/log4j2-audit-snippet.xml) —
  the appender/logger to merge in.
- [../CLAUDE.md](../CLAUDE.md) — build method and the version-coupling rule.
