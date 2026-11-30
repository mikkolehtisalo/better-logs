#!/usr/bin/env bash
#
# End-to-end test runner for the Better Logs audit plugin.
#
#   1. builds the plugin jar
#   2. (re)starts the Graylog stack with the fresh jar
#   3. waits for Graylog to be ready
#   4. runs the audit integration tests (test/audit_harness.py)
#
# Intended to be run after a plugin change or a Graylog image bump, to confirm
# every audited event still fires. Exit code is non-zero if any test fails.
#
# Note: the very first boot on empty volumes stops at Graylog's one-time
# preflight setup wizard; this script detects that and tells you to complete it
# once. Subsequent boots (including Graylog version upgrades that keep the
# volumes) come up without preflight.
set -euo pipefail

cd "$(dirname "$0")/.."

CONTAINER="$(podman ps --format '{{.Names}}' | grep graylog | grep -v datanode | head -1 || true)"

echo "==> Building plugin"
./build.sh >/dev/null

echo "==> Starting stack"
podman-compose up -d >/dev/null 2>&1
# Plugins load at boot and the jar is bind-mounted, so restart Graylog to make
# sure the freshly built jar is the one under test.
podman-compose restart graylog >/dev/null 2>&1 || true

CONTAINER="$(podman ps --format '{{.Names}}' | grep graylog | grep -v datanode | head -1)"
export GRAYLOG_CONTAINER="${CONTAINER}"
echo "    graylog container: ${CONTAINER}"

echo "==> Waiting for Graylog to become ready"
ready=0
for _ in $(seq 1 120); do
    code="$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:9000/api/system/lbstatus" || true)"
    if [[ "${code}" == "200" ]]; then ready=1; break; fi
    if podman logs --since 10m "${CONTAINER}" 2>&1 | grep -q "Initial configuration is accessible"; then
        if ! podman logs --since 10m "${CONTAINER}" 2>&1 | grep -q "Graylog server up and running"; then
            echo "!!  Graylog is at the one-time preflight setup wizard." >&2
            echo "!!  Open http://127.0.0.1:9000 , complete initial setup once, then re-run." >&2
            exit 2
        fi
    fi
    sleep 5
done
if [[ "${ready}" != "1" ]]; then
    echo "!!  Graylog did not become ready in time." >&2
    exit 2
fi

echo "==> Running audit integration tests"
echo
python3 test/audit_harness.py
