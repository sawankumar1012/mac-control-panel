#!/bin/bash
# Build the agent and (re)install it as a launchd agent that starts at login.
#   ./build.sh            build + install + restart
#   ./build.sh --no-install   build only (app at mac/build/ControlPanel.app)
set -euo pipefail
cd "$(dirname "$0")"

LABEL="com.sawan.controlpanel"
DEST="$HOME/Library/Application Support/ControlPanel"
PLIST="$HOME/Library/LaunchAgents/$LABEL.plist"

# Packaged as a background .app (LSUIElement): macOS privacy settings (Accessibility,
# Screen Recording) list and remember app bundles reliably, unlike bare executables.
APP=build/ControlPanel.app
rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS"
swiftc -O -swift-version 5 main.swift windows.swift ticktick.swift -o "$APP/Contents/MacOS/controlpanel"
cat > "$APP/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>CFBundleIdentifier</key><string>$LABEL</string>
  <key>CFBundleName</key><string>Control Panel</string>
  <key>CFBundleExecutable</key><string>controlpanel</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleVersion</key><string>1</string>
  <key>LSUIElement</key><true/>
</dict>
</plist>
PLIST
# Stable identity (./make-cert.sh) keeps Accessibility / Screen Recording grants across rebuilds.
if security find-certificate -c "ControlPanel Local" >/dev/null 2>&1; then
  codesign -s "ControlPanel Local" -f "$APP"
else
  echo "warning: no 'ControlPanel Local' identity (run ./make-cert.sh); signing ad-hoc"
  codesign -s - -f "$APP"
fi
echo "Built $APP"

[[ "${1:-}" == "--no-install" ]] && exit 0

mkdir -p "$DEST"
rm -rf "$DEST/ControlPanel.app" "$DEST/controlpanel"
cp -R "$APP" "$DEST/ControlPanel.app"
# Keep the short path working for `controlpanel pin`.
ln -s "$DEST/ControlPanel.app/Contents/MacOS/controlpanel" "$DEST/controlpanel"

cat > "$PLIST" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key><string>$LABEL</string>
  <key>ProgramArguments</key><array><string>$DEST/ControlPanel.app/Contents/MacOS/controlpanel</string></array>
  <key>RunAtLoad</key><true/>
  <key>KeepAlive</key><true/>
  <key>ProcessType</key><string>Interactive</string>
  <key>StandardErrorPath</key><string>$DEST/agent.log</string>
</dict>
</plist>
EOF

launchctl bootout "gui/$(id -u)/$LABEL" 2>/dev/null || true
# bootout is asynchronous; wait until the old instance is gone before bootstrapping.
for _ in $(seq 1 50); do launchctl print "gui/$(id -u)/$LABEL" &>/dev/null || break; sleep 0.1; done
launchctl bootstrap "gui/$(id -u)" "$PLIST"
echo "Installed and started $LABEL"
"$DEST/controlpanel" pin
