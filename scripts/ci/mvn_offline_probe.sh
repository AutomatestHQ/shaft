#!/usr/bin/env bash
# Probe a pre-warmed Maven cache with -o, then fall back to an online retry (#8527).
set -euo pipefail

if [[ $# -lt 1 ]]; then
  echo "usage: mvn_offline_probe.sh <mvn args...>" >&2
  exit 2
fi

if mvn -o -q -DskipTests dependency:resolve dependency:resolve-plugins -DincludeScope=test >/dev/null 2>&1 \
  || mvn -o -q "$@" -DskipTests >/dev/null 2>&1; then
  exec mvn -o "$@"
fi

echo "Offline Maven cache incomplete; falling back to online retry." >&2
exec bash "$(dirname "$0")/build_retry.sh" 4 45 mvn "$@"
