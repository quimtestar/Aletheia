#!/usr/bin/env bash
#
# Builds the web server here and deploys it to the machine where it runs:
# copies the installation over SSH (rsync, only what changed) and restarts
# its systemd service.
#
# Usage: ./deploy.sh [--dry-run]
#
# Settings, from the environment or from deploy.env next to this script
# (git-ignored; see deploy.env.sample):
#
#   ALETHEIA_DEPLOY_HOST     SSH destination ([user@]host)              required
#   ALETHEIA_DEPLOY_DIR      installation directory there; relative
#                            paths are relative to the user's home      required
#   ALETHEIA_DEPLOY_SERVICE  systemd service to restart (default: aletheia-webserver)
#   ALETHEIA_DEPLOY_CHECK_ON_TARGET  URL to check after restarting, fetched
#                            on the target itself, e.g.
#                            http://127.0.0.1:8580/api/v1/client: the server
#                            directly, past any proxy and its password  optional
#   ALETHEIA_DEPLOY_CHECK    URL to check after restarting, fetched from
#                            here, e.g. https://host/aletheia/api/v1/client
#                            (credentials, if needed, in the URL)       optional
#   ALETHEIA_DEPLOY_CHECK_TIMEOUT  seconds to wait for an answer, while the
#                            server starts (default: 120)
#
# On the target, once:
#   - the installation directory writable by the SSH user;
#   - that user allowed to restart the service without a password, with a
#     sudoers rule (sudo visudo -f /etc/sudoers.d/aletheia-webserver):
#       <user> ALL=(root) NOPASSWD: /usr/bin/systemctl restart aletheia-webserver
#
# Properties files (*.properties) in the installation directory are left
# alone, as is everything else not part of the build.

set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

dry_run=false
case "${1:-}" in
  "") ;;
  -n|--dry-run) dry_run=true ;;
  -h|--help) sed -n '3,/^$/{s/^# \{0,1\}//;p}' "$0"; exit 0 ;;
  *) echo "Unknown option: $1 (see --help)" >&2; exit 2 ;;
esac

if [[ -f "$here/deploy.env" ]]; then
  # shellcheck source=/dev/null
  source "$here/deploy.env"
fi

host="${ALETHEIA_DEPLOY_HOST:?Set ALETHEIA_DEPLOY_HOST (in deploy.env or the environment)}"
dir="${ALETHEIA_DEPLOY_DIR:?Set ALETHEIA_DEPLOY_DIR (in deploy.env or the environment)}"
service="${ALETHEIA_DEPLOY_SERVICE:-aletheia-webserver}"
check="${ALETHEIA_DEPLOY_CHECK:-}"
check_on_target="${ALETHEIA_DEPLOY_CHECK_ON_TARGET:-}"
check_timeout="${ALETHEIA_DEPLOY_CHECK_TIMEOUT:-120}"

step() { printf '\n\033[1m== %s\033[0m\n' "$*"; }

step "Building ($(git -C "$here" describe --always --dirty 2>/dev/null || echo 'unknown revision'))"
"$here/gradlew" -p "$here" -q installDist

src="$here/build/install/aletheia-webserver/"
[[ -x "$src/bin/aletheia-webserver" ]] || { echo "Build output not found in $src" >&2; exit 1; }

step "Copying to $host:$dir"
rsync_opts=(-az --delete --itemize-changes --exclude '*.properties')
$dry_run && rsync_opts+=(--dry-run)
# The target directory must exist (and be the right one): no mkdir here, so a
# typo doesn't create a stray installation.
ssh "$host" "test -d $(printf '%q' "$dir")" \
  || { echo "No directory '$dir' on $host" >&2; exit 1; }
rsync "${rsync_opts[@]}" "$src" "$host:$dir/"

if $dry_run; then
  step "Dry run: nothing copied, $service not restarted"
  exit 0
fi

step "Restarting $service"
ssh "$host" "sudo -n systemctl restart $(printf '%q' "$service")" || {
  echo "Could not restart $service: is the sudoers rule in place? (see --help)" >&2
  exit 1
}

# Waits until a URL answers 2xx: prints a dot per try, and how long it took.
# Plain sh, as it also runs on the target. Arguments: url, timeout (s).
wait_for() {
  cat <<'SH'
url="$1"; timeout="$2"; start=$(date +%s); status=""
while [ $(( $(date +%s) - start )) -lt "$timeout" ]; do
  status=$(curl -sS --max-time 5 -o /dev/null -w '%{http_code}' "$url" 2>/dev/null || true)
  case "$status" in 2*) echo "OK, answering after $(( $(date +%s) - start )) s"; exit 0 ;; esac
  printf '.'
  sleep 2
done
echo
echo "No answer from $url after $timeout s (last status: ${status:-none})." >&2
exit 1
SH
}

show_log() {
  echo "The service's latest log:" >&2
  ssh "$host" "journalctl -u $(printf '%q' "$service") -n 30 --no-pager" >&2 || true
}

# Until the server has started, it doesn't answer (and a proxy in front of it
# answers 502).
if [[ -n "$check_on_target" ]]; then
  step "Waiting for $check_on_target on $host (up to $check_timeout s)"
  ssh "$host" sh -s -- "$(printf '%q' "$check_on_target")" "$check_timeout" < <(wait_for) \
    || { show_log; exit 1; }
fi

if [[ -n "$check" ]]; then
  # Not echoing the URL: it may hold credentials.
  step "Waiting for the check URL (up to $check_timeout s)"
  sh -s -- "$check" "$check_timeout" < <(wait_for) || { show_log; exit 1; }
fi

step "Done"
