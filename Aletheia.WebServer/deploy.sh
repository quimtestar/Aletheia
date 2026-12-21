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
#   ALETHEIA_DEPLOY_CHECK    URL to check after restarting, e.g.
#                            https://host/aletheia/api/v1/client        optional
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

if [[ -n "$check" ]]; then
  step "Checking $check"
  for _ in $(seq 30); do
    if curl -fsS --max-time 5 -o /dev/null "$check"; then
      echo "OK"
      exit 0
    fi
    sleep 1
  done
  echo "No answer from $check after 30 s; see: ssh $host journalctl -u $service -n 50" >&2
  exit 1
fi

step "Done"
