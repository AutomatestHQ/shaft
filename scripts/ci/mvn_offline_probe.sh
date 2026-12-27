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

# Keep caller module scoping (-pl / -am / -f) without running the caller's test goal.
probe_scope=()
args=("$@")
i=0
while [[ $i -lt ${#args[@]} ]]; do
  case "${args[$i]}" in
    -pl|--projects|-f|--file)
      probe_scope+=("${args[$i]}")
      i=$((i + 1))
      if [[ $i -lt ${#args[@]} ]]; then
        probe_scope+=("${args[$i]}")
      fi
      ;;
    -am|--also-make|-amd|--also-make-dependents|-N|--non-recursive)
      probe_scope+=("${args[$i]}")
      ;;
  esac
  i=$((i + 1))
done

if mvn -o -q ${probe_scope[@]+"${probe_scope[@]}"} -DskipTests dependency:resolve dependency:resolve-plugins -DincludeScope=test >"$probe_err" 2>&1; then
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
