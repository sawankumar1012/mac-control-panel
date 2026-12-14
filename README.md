# Mac Control Panel

**Turn a spare Android phone into a Stream Deck–style touch panel for your Mac.** Tap an icon and the
app opens on your Mac. It works over your home Wi-Fi with no cable and no cloud, and the response is instant.

![Open apps on the panel](docs/screenshots/open-apps.png)

- **Mac side:** one native Swift agent (~300 KB). It uses no Node, Python or npm, only frameworks built into macOS.
- **Phone side:** a small native Android app (Kotlin + Jetpack Compose, under 2 MB) that runs on Android 10+.
- **Fast:** the Mac handles a tap in about 25 ms (focusing an open app) to 50 ms (launching one). Over Wi-Fi it feels instant.

## Features

| Page | What it does |
|---|---|
| **Tasks** | Your **TickTick** to-dos with TickTick's own layout: Today, Tomorrow, Next 7 Days, Inbox and your lists, grouped into Overdue, Today, Tomorrow and so on. Tap to complete, swipe left for Tomorrow / Next Week / Delete, type to quick-add, tap a task to open it in the TickTick Mac app, and collapse the sidebar (☰) for a distraction-free list. |
| **Open** | Apps running on the Mac, most recently used first. Tap to bring one to the front, or long-press for its window sheet. If it has **several windows**, a sheet slides up with a **live preview of each window**. Tap one to bring it forward, or **swipe it up to close just that window**. The sheet also has *New Window / Hide / Quit App*. |
| **Recent** | Apps you used recently but closed. Tap to relaunch. |
| **Quick** | Your own deck of apps and actions: volume, play/pause, next/previous, lock, display sleep, Mission Control, open a URL or folder, run a **Shortcut**, send a **key combo** (e.g. `cmd+shift+a`), and a **Today** tile with a badge showing tasks due today (tap it to jump to Tasks). Edit mode works like the iOS home screen: tiles jiggle, tap **−** to remove one. |

Also included:

- **Lock sync:** lock the Mac and the phone screen turns off. Unlock it and the panel comes back on.
- **Finds the Mac automatically** through Bonjour. If your router blocks Bonjour, it scans the local network instead. It reconnects by itself after Wi-Fi drops, the Mac sleeping, or the Mac's IP changing.
- **iOS-style feel:** icons spring and dim when pressed, a failed tap shakes like a wrong passcode, there's haptic feedback on touch, and a segmented control follows your swipes.
- **Full-screen landscape** with the screen kept awake while the panel is open.

### Gestures

| Where | Gesture | Does |
|---|---|---|
| Any page | Swipe left/right, or tap the segmented control | Switch between Tasks · Open · Recent · Quick |
| Open | Tap an app | Bring it to the front (shows the window sheet if it has several windows) |
| Open | Long-press an app | Window sheet, even for one window |
| Window sheet | Tap a window | Bring that exact window to the front |
| Window sheet | Swipe a window **up**, or tap ✕ | Close just that window |
| Window sheet | Drag the sheet down, or tap outside | Dismiss |
| Tasks | Tap the checkbox | Complete |
| Tasks | Tap the task | Open it in the TickTick Mac app |
| Tasks | Swipe a task **left** | Tomorrow · Next Week · Delete |
| Tasks | ☰ | Collapse or expand the lists sidebar |
| Tasks | *Overdue* → Postpone | Move every overdue task to today |
| Quick | Edit | Jiggle mode: − removes, tap to select, then Move ◀ ▶ |

## How it works

```
Android phone (Kotlin/Compose)                  Mac (Swift agent, launchd)
  finds the Mac via Bonjour or a subnet scan ─▶  advertises _ctrlpanel._tcp on port 8765
  tap  ─▶ POST /api/run, /api/activate      ─▶  opens/focuses apps, raises windows (Accessibility)
  live ◀─ Server-Sent Events                 ◀─  running apps, recent apps, lock state, tasks, heartbeat
  previews ◀─ GET /api/preview/{window}.jpg  ◀─  one-off ScreenCaptureKit snapshot (≤640 px JPEG)
                                                 TickTick Open API (token stays on the Mac)
```

Everything stays on your local network. The phone pairs with a 6-digit PIN and can only trigger the
fixed set of actions above, never arbitrary shell commands. See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for the
protocol and design decisions.

## Requirements

- **Mac:** macOS 14 Sonoma or later, plus Xcode or the Command Line Tools (`xcode-select --install`).
- **Phone:** Android 10 or later, on the **same Wi-Fi** as the Mac.

## Install

### 1. Mac agent (built from source, about 1 minute)

```bash
git clone https://github.com/sawankumar1012/mac-control-panel.git
cd mac-control-panel/mac
./make-cert.sh   # one-time: local signing identity so macOS permissions survive rebuilds
./build.sh       # builds ControlPanel.app, installs it and starts it at login
```

`build.sh` prints your **PIN**. To see it again later, run:

```bash
~/Library/Application\ Support/ControlPanel/controlpanel pin
```

Then grant the permissions in **System Settings → Privacy & Security**:

| Permission | Needed for | How |
|---|---|---|
| **Accessibility** | Window lists, raising or closing a specific window, media keys, key combos | Click **+** and add `~/Library/Application Support/ControlPanel/ControlPanel.app` |
| **Screen & System Audio Recording** | Window previews (optional) | Same app, same way |

> In Finder, press **⌘⇧G** and paste `~/Library/Application Support/ControlPanel` to find the app.

### 2. Android app

1. Download **`mac-control-panel-<version>.apk`** from the [latest release](https://github.com/sawankumar1012/mac-control-panel/releases/latest).
2. Open it on the phone and allow installing from your browser or file manager.
3. Open **Control Panel**. Your Mac should appear under *Found on Wi-Fi*. Tap it, enter the PIN, and tap **Connect**.

### 3. Optional extras

**Lock sync.** Tap **Allow** on the banner and approve *device admin*. This permission is used **only** to turn the screen off.
The panel then wakes on top of the lock screen when the Mac unlocks. If the phone has no PIN, the lock screen is
dismissed as well.

**TickTick.** In TickTick, go to **Settings → Account → API Token** and copy your token. Then paste it into the file on the Mac:

```bash
open -e ~/Library/Application\ Support/ControlPanel/ticktick.json
```
```json
{ "token": "YOUR_TICKTICK_API_TOKEN", "host": "ticktick.com" }
```

Use `"host": "dida365.com"` for Dida365. The agent picks the file up within 3 seconds, with no restart needed.

**Xiaomi / MIUI / HyperOS phones.** Go to App info → **Autostart: on**, **Battery saver: No restrictions**, and
**Other permissions → Show on lock screen: allow**. Without these, MIUI may kill the app while the screen is off.

## Tips for a dedicated panel

- Keep the phone on a charger, with brightness low.
- In Developer options, turn off *Pointer location* and *Show taps* if you ever enabled them.
- Give the Mac a fixed IP in your router (a DHCP reservation). This is optional, because the app finds the Mac again if its IP changes.

## Troubleshooting

| Symptom | Fix |
|---|---|
| Stuck on "Searching…" | Your router may block Bonjour. Wait a few seconds for the network scan, or type the Mac's IP (System Settings → Wi-Fi → Details). Check that both devices are on the same network and not a guest network. |
| A tile shakes and says "Grant Accessibility…" | Add `ControlPanel.app` under Accessibility, then run `launchctl kickstart -k gui/$(id -u)/com.sawan.controlpanel` |
| No window previews | Grant Screen Recording, then restart the agent with the command above |
| Phone doesn't wake when the Mac unlocks | Apply the MIUI settings above, and keep the panel open in the foreground when you lock the Mac |
| Tapping a task opens TickTick but not that task | Update the TickTick Mac app. Task links use `ticktick://<host>/webapp/#p/<list>/tasks/<id>` |
| Logs | `tail -f ~/Library/Application\ Support/ControlPanel/agent.log` |

## Updating

- **Mac:** `git pull && cd mac && ./build.sh`. Permissions are kept, because the signing identity stays the same.
- **Phone:** install the newer APK from [Releases](https://github.com/sawankumar1012/mac-control-panel/releases/latest) over the existing app. Pairing and settings are kept.

## Uninstall

- **Mac:** `./mac/uninstall.sh`
- **Phone:** in the app, open Quick → **Edit** → **Lock sync: Off** (this releases device admin), then uninstall.

## Project layout

```
mac/       Swift agent: HTTP + SSE server, app/window control, previews, TickTick, lock events
android/   Android app: Compose UI, discovery, live connection, lock sync
docs/      Architecture notes, implementation plan, screenshots
```

Build the Android app yourself with `cd android && ./gradlew assembleRelease`. It needs JDK 17 and the Android SDK.

## Security notes

- The agent accepts connections only on your local network, and every call needs the PIN. HTTP on the LAN is **not encrypted**, so use this on a home network you trust.
- The TickTick token and the PIN are stored in `~/Library/Application Support/ControlPanel/`, readable only by your user. They are never sent to the phone.
- The phone can run only the fixed set of actions listed above. Key combos are sent as keystrokes, not shell commands.

## License

[MIT](LICENSE) © Sawan Kumar
