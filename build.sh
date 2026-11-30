#!/usr/bin/env bash
#
# Builds the plugin jar inside a Maven+JDK17 container, so no JDK or Maven needs
# to be installed on the host. The finished jar is copied to ./dist/ where the
# run stack (docker-compose.yml) bind-mounts it into the Graylog container.
#
# Usage:
#   ./build.sh            # build the plugin jar
#   ./build.sh clean      # also wipe target/ and the local maven cache volume
#
set -euo pipefail

cd "$(dirname "$0")"

MAVEN_IMAGE="docker.io/library/maven:3.9-eclipse-temurin-21"
M2_VOLUME="better-logs-m2"          # named volume caches downloaded dependencies
ARTIFACT="better-logs-1.0.0.jar"    # must match <finalName>-<packaging> in pom.xml

if [[ "${1:-}" == "clean" ]]; then
    echo "==> Cleaning target/ and maven cache volume"
    rm -rf target dist
    podman volume rm "${M2_VOLUME}" >/dev/null 2>&1 || true
fi

echo "==> Building plugin jar with ${MAVEN_IMAGE}"
podman run --rm \
    -v "$(pwd):/project:rw" \
    -v "${M2_VOLUME}:/root/.m2:rw" \
    -w /project \
    "${MAVEN_IMAGE}" \
    mvn --batch-mode clean package

echo "==> Collecting artifact into ./dist/"
mkdir -p dist
cp "target/${ARTIFACT}" "dist/better-logs.jar"

echo
echo "==> Done. Plugin jar:"
ls -lh dist/better-logs.jar
