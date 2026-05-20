#!/usr/bin/env bash
set -eu

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"

if [ -f "$SCRIPT_DIR/main.py" ]; then
  PROJECT_DIR="$SCRIPT_DIR"
  ENTRYPOINT="$PROJECT_DIR/main.py"
elif [ -f "$SCRIPT_DIR/hardware/main.py" ]; then
  PROJECT_DIR="$SCRIPT_DIR"
  ENTRYPOINT="$PROJECT_DIR/hardware/main.py"
else
  PROJECT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
  ENTRYPOINT="$PROJECT_DIR/main.py"
fi

cd "$PROJECT_DIR"

if [ -x "$PROJECT_DIR/.venv/bin/python" ]; then
  PYTHON_BIN="$PROJECT_DIR/.venv/bin/python"
else
  PYTHON_BIN="$(command -v python3)"
fi

export PYTHONUNBUFFERED=1
export AUTO_DRIVE_PWM="${AUTO_DRIVE_PWM:-40}"
export NAVIGATION_TURN_PWM="${NAVIGATION_TURN_PWM:-32}"

exec "$PYTHON_BIN" "$ENTRYPOINT"
