#!/usr/bin/env bash
set -eu

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
SERVICE_NAMES=("smartcar.service" "mediamtx.service")
SERVICE_DST_DIR="/etc/systemd/system"

run_root() {
  if [ "$(id -u)" -eq 0 ]; then
    "$@"
  else
    sudo "$@"
  fi
}

for SERVICE_NAME in "${SERVICE_NAMES[@]}"; do
  SERVICE_SRC="$SCRIPT_DIR/$SERVICE_NAME"
  SERVICE_DST="$SERVICE_DST_DIR/$SERVICE_NAME"

  if [ ! -f "$SERVICE_SRC" ]; then
    echo "missing service file: $SERVICE_SRC" >&2
    exit 1
  fi

  run_root install -m 644 "$SERVICE_SRC" "$SERVICE_DST"
done

run_root systemctl daemon-reload
run_root systemctl enable --now smartcar.service mediamtx.service
run_root systemctl status smartcar.service mediamtx.service --no-pager
