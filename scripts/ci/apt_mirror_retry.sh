#!/usr/bin/env bash
# Bounded retry with Ubuntu mirror fallback for apt-backed Playwright host dependency installs (#8663).
# On exit 124/137 (timeout/SIGKILL) or apt transfer/dpkg lock errors, terminates stalled apt processes,
# recovers dpkg state with a bounded noninteractive timeout, switches apt-mirrors.txt to fallback
# mirrors when referenced by /etc/apt/sources.list*, and retries up to 3 attempts.
# Usage: apt_mirror_retry.sh <timeout-seconds> <command> [args...]
set -uo pipefail

timeout_s=${1:?usage: apt_mirror_retry.sh <timeout-seconds> <command> [args...]}
shift
if [ "$#" -lt 1 ]; then
  echo "apt-mirror-retry: missing command" >&2
  exit 2
fi
case "$timeout_s" in
  ''|*[!0-9]*)
    echo "apt-mirror-retry: timeout-seconds must be a positive integer: $timeout_s" >&2
    exit 2
    ;;
esac
if [ "$((10#$timeout_s))" -le 0 ]; then
  echo "apt-mirror-retry: timeout-seconds must be a positive integer: $timeout_s" >&2
  exit 2
fi

sleep_s=${APT_RETRY_SLEEP_SECONDS:-10}
case "$sleep_s" in
  ''|*[!0-9]*)
    echo "apt-mirror-retry: APT_RETRY_SLEEP_SECONDS must be a non-negative integer: $sleep_s" >&2
    exit 2
    ;;
esac

max_attempts=3
mirrors_file=${APT_MIRRORS_FILE:-/etc/apt/apt-mirrors.txt}
skip_recovery=${APT_RETRY_SKIP_RECOVERY:-0}
RETRYABLE='Failed to fetch|Temporary failure resolving|Connection timed out|Could not connect|Unable to connect|Unable to fetch some archives|503  Service Unavailable|502  Bad Gateway|504  Gateway Time-out|429  Too Many Requests|dpkg was interrupted|Unable to acquire the dpkg frontend lock'
LOCK_ERR='dpkg was interrupted|Unable to acquire the dpkg frontend lock'

backup=""
had_mirrors=0
current_log=""
mutated_mirrors=0

sources_list=${APT_SOURCES_LIST:-/etc/apt/sources.list}
sources_dir=${APT_SOURCES_DIR:-/etc/apt/sources.list.d}

can_mutate_mirrors() {
  if [ -n "${APT_MIRRORS_FILE:-}" ] && [ -z "${APT_SOURCES_LIST:-}" ] && [ -z "${APT_SOURCES_DIR:-}" ]; then
    return 0
  fi
  grep -Eq '^[^#]*apt-mirrors\.txt([[:space:]]|$)' "$sources_list" "$sources_dir"/*.list "$sources_dir"/*.sources 2>/dev/null
}

write_mirrors() {
  local content=$1
  if [ -w "$mirrors_file" ] || { [ ! -e "$mirrors_file" ] && [ -w "$(dirname "$mirrors_file")" ]; }; then
    printf '%s\n' "$content" > "$mirrors_file"
  elif command -v sudo >/dev/null 2>&1; then
    printf '%s\n' "$content" | sudo -n tee "$mirrors_file" >/dev/null
  else
    return 1
  fi
}

active_child=""
cleanup() {
  trap '' INT TERM
  if [ "$mutated_mirrors" -eq 1 ]; then
    if [ "$had_mirrors" -eq 1 ] && [ -n "$backup" ] && [ -f "$backup" ]; then
      if [ -w "$mirrors_file" ]; then
        cp "$backup" "$mirrors_file" || true
      elif command -v sudo >/dev/null 2>&1; then
        sudo -n install -m 0644 -o root -g root "$backup" "$mirrors_file" || true
      fi
    elif [ "$had_mirrors" -eq 0 ] && [ -e "$mirrors_file" ]; then
      if [ -w "$(dirname "$mirrors_file")" ]; then
        rm -f "$mirrors_file" || true
      elif command -v sudo >/dev/null 2>&1; then
        sudo -n rm -f "$mirrors_file" || true
      fi
    fi
  fi
  [ -n "$current_log" ] && rm -f "$current_log"
  [ -n "$backup" ] && rm -f "$backup"
}
forward_signal() {
  local code=$1
  trap '' INT TERM
  if [ -n "$active_child" ]; then
    # Always send TERM: non-interactive bash leaves SIGINT ignored in background jobs.
    kill -TERM "$active_child" 2>/dev/null || true
    wait "$active_child" 2>/dev/null || true
    active_child=""
  fi
  exit "$code"
}
trap cleanup EXIT
trap 'forward_signal 130' INT
trap 'forward_signal 143' TERM

if [ -f "$mirrors_file" ]; then
  trap '' INT TERM
  tmp_backup=$(mktemp) || { echo "apt-mirror-retry: mktemp failed" >&2; exit 1; }
  backup=$tmp_backup
  trap 'forward_signal 130' INT
  trap 'forward_signal 143' TERM
  if cp "$mirrors_file" "$backup"; then
    had_mirrors=1
  else
    echo "apt-mirror-retry: failed to back up ${mirrors_file}" >&2
    exit 1
  fi
fi

apply_fallback_mirrors() {
  local next_attempt=$1
  if ! can_mutate_mirrors; then
    echo "apt-mirror-retry: sources.list does not reference apt-mirrors.txt; keeping current mirrors." >&2
    return 0
  fi
  local payload=""
  case "$next_attempt" in
    2)
      payload=$'http://archive.ubuntu.com/ubuntu/\nhttp://us.archive.ubuntu.com/ubuntu/\nhttp://mirrors.edge.kernel.org/ubuntu/'
      ;;
    3)
      payload=$'http://mirrors.edge.kernel.org/ubuntu/\nhttp://archive.ubuntu.com/ubuntu/'
      ;;
  esac
  if [ -n "$payload" ] && write_mirrors "$payload"; then
    mutated_mirrors=1
    echo "apt-mirror-retry: switched ${mirrors_file} for attempt ${next_attempt}." >&2
  else
    echo "apt-mirror-retry: warning: failed to update ${mirrors_file} for attempt ${next_attempt}." >&2
  fi
}

recover_apt_state() {
  local rc=$1
  local log_path=$2
  if [ "$skip_recovery" = "1" ]; then
    return 0
  fi
  if ! command -v sudo >/dev/null 2>&1; then
    return 0
  fi
  if [ "$rc" -eq 124 ] || [ "$rc" -eq 137 ] || grep -Eq "$LOCK_ERR" "$log_path"; then
    sudo -n pkill -TERM -x apt-get 2>/dev/null || true
    sudo -n pkill -TERM -x apt 2>/dev/null || true
    local still_running=1
    local i
    for i in 1 2 3 4 5 6; do
      if ! pgrep -x apt-get >/dev/null 2>&1 && ! pgrep -x apt >/dev/null 2>&1; then
        still_running=0
        break
      fi
      if [ "$i" -lt 6 ]; then
        sleep 1
      fi
    done
    if [ "$still_running" -eq 1 ]; then
      sudo -n pkill -KILL -x apt-get 2>/dev/null || true
      sudo -n pkill -KILL -x apt 2>/dev/null || true
    fi
  fi
  timeout --kill-after=10 60 sudo -n env DEBIAN_FRONTEND=noninteractive dpkg --configure -a --force-confdef --force-confold 2>/dev/null || true
}

attempt=1
while :; do
  attempt_log=$(mktemp) || { echo "apt-mirror-retry: mktemp failed" >&2; exit 1; }
  current_log=$attempt_log
  # Fresh file per attempt prevents an orphaned sudo apt-get fd from corrupting the next attempt's log or holding stdout open.
  # Run in background + wait so INT/TERM traps fire immediately and forward TERM to timeout.
  timeout --kill-after=15 "$timeout_s" "$@" > "$attempt_log" 2>&1 &
  active_child=$!
  wait "$active_child"
  rc=$?
  active_child=""
  cat "$attempt_log"

  if [ "$rc" -eq 0 ]; then
    exit 0
  fi

  if [ "$rc" -ne 124 ] && [ "$rc" -ne 137 ] && ! grep -Eq "$RETRYABLE" "$attempt_log"; then
    echo "apt-mirror-retry: attempt ${attempt} failed (exit ${rc}) with non-retryable error; not retrying." >&2
    exit "$rc"
  fi

  if [ "$attempt" -ge "$max_attempts" ]; then
    echo "apt-mirror-retry: failed after ${attempt} attempt(s) (exit ${rc})." >&2
    exit "$rc"
  fi

  recover_apt_state "$rc" "$attempt_log"
  rm -f "$attempt_log"
  current_log=""
  next_attempt=$((attempt + 1))
  apply_fallback_mirrors "$next_attempt"
  if [ "$((10#$sleep_s))" -gt 0 ]; then
    sleep "$sleep_s"
  fi
  attempt=$next_attempt
done
