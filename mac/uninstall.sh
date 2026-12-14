#!/bin/bash
# Stop and remove the Mac agent. Pass --all to also delete config, PIN, icons and TickTick token.
set -euo pipefail
LABEL="com.sawan.controlpanel"
DEST="$HOME/Library/Application Support/ControlPanel"
launchctl bootout "gui/$(id -u)/$LABEL" 2>/dev/null || true
rm -f "$HOME/Library/LaunchAgents/$LABEL.plist"
rm -rf "$DEST/ControlPanel.app" "$DEST/controlpanel"
if [[ "${1:-}" == "--all" ]]; then rm -rf "$DEST"; echo "Removed agent and all data"; else echo "Removed agent (data kept in $DEST)"; fi
echo "Also remove Control Panel from System Settings → Privacy & Security → Accessibility / Screen Recording."
