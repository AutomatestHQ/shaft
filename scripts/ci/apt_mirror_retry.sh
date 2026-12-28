#!/usr/bin/env bash
# Bounded retry with Ubuntu mirror fallback for apt-backed Playwright host dependency installs (#8663).
# On exit 124 (timeout) or apt transfer/dpkg lock errors, terminates stalled apt-get processes,
# recovers dpkg state, switches apt-mirrors.txt to fallback mirrors, and retries up to 3 attempts.
# Usage: apt_mirror_retry.sh <timeout-seconds> <command> [args...]
set -uo pipefail

timeout_s=${1:?usage: apt_mirror_retry.sh <timeout-seconds> <command> [args...]}
shift
if [ "$#" -lt 1 ]; then
  echo "apt-mirror-retry: missing command" >&2
  exit 2
fi
case "$timeout_s" in
  ''|*[!0-9]*|0)
    echo "apt-mirror-retry: timeout-seconds must be a positive integer: $timeout_s" >&2
    exit 2
    ;;
esac

max_attempts=3
sleep_s=${APT_RETRY_SLEEP_SECONDS:-10}
mirrors_file=${APT_MIRRORS_FILE:-/etc/apt/apt-mirrors.txt}
RETRYABLE='Failed to fetch|Temporary failure resolving|Connection timed out|Could not connect|Unable to connect|Unable to fetch some archives|503  Service Unavailable|502  Bad Gateway|504  Gateway Time-out|429  Too Many Requests|dpkg was interrupted|Unable to acquire the dpkg frontend lock|E: Sub-process /usr/bin/dpkg|Could not transfer artifact|status code: 429|HTTP/2 429'

backup=""
had_mirrors=0
log_file=$(mktemp)

write_mirrors() {
  local content=$1
  if [ -w "$mirrors_file" ] || { [ ! -e "$mirrors_file" ] && [ -w "$(dirname "$mirrors_file")" ]; }; then
    printf '%s\n' "$content" > "$mirrors_file"
  elif command -v sudo >/dev/null 2>&1; then
    printf '%s\n' "$content" | sudo -n tee "$mirrors_file" >/dev/null
  fi
}

cleanup() {
  if [ "$had_mirrors" -eq 1 ] && [ -n "$backup" ] && [ -f "$backup" ]; then
    if [ -w "$mirrors_file" ]; then
      cp "$backup" "$mirrors_file" || true
    elif command -v sudo >/dev/null 2>&1; then
      sudo -n cp "$backup" "$mirrors_file" || true
    fi
  elif [ "$had_mirrors" -eq 0 ] && [ -n "$backup" ] && [ -e "$mirrors_file" ]; then
    if [ -w "$(dirname "$mirrors_file")" ]; then
      rm -f "$mirrors_file" || true
    fi
  fi
  rm -f "$log_file" ${backup:+"$backup"}
}
trap cleanup EXIT

if [ -f "$mirrors_file" ]; then
  backup=$(mktemp)
  cp "$mirrors_file" "$backup"
  had_mirrors=1
fi

apply_fallback_mirrors() {
  local next_attempt=$1
  case "$next_attempt" in
    2)
      echo "apt-mirror-retry: switching ${mirrors_file} to archive.ubuntu.com fallback list." >&2
      write_mirrors $'http://archive.ubuntu.com/ubuntu/\nhttp://us.archive.ubuntu.com/ubuntu/\nhttp://mirrors.edge.kernel.org/ubuntu/'
      ;;
    3)
      echo "apt-mirror-retry: switching ${mirrors_file} to kernel.org fallback list." >&2
      write_mirrors $'http://mirrors.edge.kernel.org/ubuntu/\nhttp://archive.ubuntu.com/ubuntu/'
      ;;
  esac
}

recover_apt_state() {
  local rc=$1
  if [ -n "${APT_MIRRORS_FILE:-}" ]; then
    return 0
  fi
  if ! command -v sudo >/dev/null 2>&1; then
    return 0
  fi
  if [ "$rc" -eq 124 ]; then
    sudo -n pkill -TERM -x apt-get 2>/dev/null || true
    sleep 2
    sudo -n pkill -KILL -x apt-get 2>/dev/null || true
  fi
  sudo -n dpkg --configure -a 2>/dev/null || true
}

attempt=1
while :; do
  : > "$log_file"
  # Redirect to a regular file so an orphaned sudo apt-get cannot hold stdout open past timeout.
  timeout --kill-after=15 "$timeout_s" "$@" > "$log_file" 2>&1
  rc=$?
  cat "$log_file"

  if [ "$rc" -eq 0 ]; then
    exit 0
  fi

  if [ "$rc" -ne 124 ] && ! grep -Eq "$RETRYABLE" "$log_file"; then
    echo "apt-mirror-retry: attempt ${attempt} failed (exit ${rc}) with non-retryable error; not retrying." >&2
    exit "$rc"
  fi

  if [ "$attempt" -ge "$max_attempts" ]; then
    echo "apt-mirror-retry: failed after ${attempt} attempt(s) (exit ${rc})." >&2
    exit "$rc"
  fi

  recover_apt_state "$rc"
  next_attempt=$((attempt + 1))
  apply_fallback_mirrors "$next_attempt"
  if [ "$sleep_s" != "0" ]; then
    sleep "$sleep_s"
  fi
  attempt=$next_attempt
done
