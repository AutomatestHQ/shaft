#!/usr/bin/env bash
# Probe a pre-warmed Maven cache with -o once, preserving diagnostic tail on fallback (#8527).
set -euo pipefail

if [[ $# -lt 1 ]]; then
  echo "usage: mvn_offline_probe.sh <mvn args...>" >&2
  exit 2
fi

probe_err="$(mktemp "${TMPDIR:-/tmp}/mvn-offline-probe.XXXXXX")"
cleanup() { rm -f "$probe_err"; }
trap cleanup EXIT

if mvn -o -q -DskipTests dependency:resolve dependency:resolve-plugins -DincludeScope=test >"$probe_err" 2>&1; then
  rm -f "$probe_err"
  trap - EXIT
  exec mvn -o "$@"
fi

echo "Offline Maven cache incomplete; falling back to online retry." >&2
if [[ -s "$probe_err" ]]; then
  tail -n 20 "$probe_err" >&2 || true
fi
rm -f "$probe_err"
trap - EXIT
exec bash "$(dirname "$0")/build_retry.sh" 4 45 mvn "$@"
