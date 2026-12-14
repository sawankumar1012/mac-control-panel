# Implementation Plan

Stream Deck–style touch panel: an old Redmi (Android 10) on Wi-Fi launches apps and runs
actions on the Mac. Priorities: reliability, instant response, zero runtime dependencies.

## Architecture

```
Android app (Kotlin + Compose)                     Mac agent (single Swift binary)
  discovers Mac via mDNS (_ctrlpanel._tcp)  <--->   advertises via Bonjour, port 8765
  POST /api/run {tile}                      ---->   NSWorkspace open/focus app, run action
  GET  /api/events (SSE)                    <----   running apps + heartbeat (push)
  GET  /api/state, /api/icon/{id}.png       <----   tiles, installed apps, icons
  PUT  /api/tiles                           ---->   save layout to config.json
```

- No npm/pip/Node/Python. Mac side uses only macOS frameworks (Foundation, AppKit, Network).
- Config, PIN and icon cache live in `~/Library/Application Support/ControlPanel/`.
- Auth: 6-digit PIN generated on first run; phone enters it once, sends `X-Token` header.
- The phone never sends shell commands; only tile ids / a fixed set of action kinds.

## Tile model

```json
{ "id": "t1", "type": "app",    "app": "com.apple.Safari" }
{ "id": "t2", "type": "action", "action": "volume_up" }
{ "id": "t3", "type": "action", "action": "open_url", "arg": "https://github.com", "label": "GitHub" }
```

Actions: `volume_up`, `volume_down`, `mute`, `play_pause`, `next_track`, `prev_track`,
`lock_screen`, `display_sleep`, `mission_control`, `open_url`, `open_path`,
`shortcut` (macOS Shortcuts by name), `keys` (e.g. `cmd+shift+a`).
Media keys and `keys` need a one-time Accessibility permission for the agent.

## Phase 1 — Mac agent (`mac/`) ✅
1. Minimal HTTP/1.1 server on `NWListener` (keep-alive, JSON, SSE) + Bonjour advertising.
2. App scan (/Applications, /System/Applications, Utilities, ~/Applications), id = bundle id.
3. Icons via `NSWorkspace.icon(forFile:)` → 192px PNG, cached on disk.
4. Launch/focus via `/usr/bin/open` (NSWorkspace loses focus from a background agent); running set via workspace notifications → SSE.
5. Actions (AppleScript volume, CGEvent media/keys, SACLockScreenImmediate, pmset, shortcuts CLI).
6. `build.sh`: compile with `swiftc -O`, install binary + launchd agent (RunAtLoad, KeepAlive).
7. Verify with curl.

## Phase 2 — Android app (`android/`) ✅
1. Compose project, minSdk 29, landscape, immersive fullscreen, keep screen on.
2. Discovery via `NsdManager`, manual IP fallback, PIN pairing; stored in SharedPreferences.
3. HttpURLConnection (no libs): keep-alive POSTs, SSE with auto-reconnect + heartbeat watchdog, reconnect on resume.
4. Grid: `HorizontalPager` pages sized to screen, press animation, haptics on touch-down,
   cyan/red flash for result, running dot, connection indicator.
5. Edit mode: add apps/actions from picker, remove, reorder (move left/right), saves via PUT.
6. Icon cache on disk so the grid paints instantly.
7. Install over wireless debugging (`adb pair` / `adb connect`).

## Phase 3 — Hardening ✅
- Optional start-on-boot, MIUI battery/autostart notes, DHCP-reservation note, README.

## Phase 4 — Open / Recent / Quick + windows ✅
Mac:
1. MRU order of running apps (activation notifications) + frontmost app in `running` event.
2. Recent (closed) apps: Spotlight `kMDItemLastUsedDate` merged with observed activations.
3. `POST /api/activate {app}`: focus directly if ≤1 window, else return the window list.
   `GET /api/windows?app=`, `POST /api/window {app, window}` (AX raise/unminimize),
   `POST /api/app-op {app, op: new_window|hide|quit}`.
4. Previews: `GET /api/preview/{windowId}.jpg` via ScreenCaptureKit one-shot, ≤640px JPEG, 5s cache.
5. Stable local code-signing identity so Accessibility / Screen Recording grants survive rebuilds.
Android:
6. 3 sections in the pager (Open · Recent · Quick) with an iOS-style segmented control.
7. iOS-like tiles: spring scale-down on press, overshoot on release, shake on error, no outlines.
8. Window sheet: spring bottom sheet, window cards with previews, New window / Hide / Quit.

## Phase 5 — TickTick + lock sync ✅
1. Mac agent talks to the TickTick Open API (personal API token, OAuth as fallback), polls every 45 s,
   applies complete/add/reschedule/delete optimistically. The token never leaves the Mac.
2. Tasks page with TickTick's layout: Today / Tomorrow / Next 7 Days / Inbox / lists, date sections,
   Postpone for overdue tasks, quick-add field, a Today tile with a badge on the Quick page.
3. Lock sync: Mac lock → phone `lockNow()`. Mac unlock → wake the phone and show the panel over the keyguard
   (dismiss it only when no PIN is set). On by default, with an Allow banner for device admin.

## Phase 6 — Publish ✅ (v1.0.0 → v1.0.2)
1. Agent packaged as `ControlPanel.app` with a stable local signing identity.
2. Release-signed APK (key kept outside the repo), GitHub Releases, README, architecture doc, MIT.
3. v1.0.1: the keyboard closes on an outside tap or page change.
4. v1.0.2: close a single window (swipe up or ✕), tap a task to open it in TickTick, collapsible
   task sidebar, velocity-based swipes, lock sync off releases device admin.

## Next ideas
- Drag-to-reorder on the Quick page (it currently uses Move ◀ ▶).
- Start on boot / kiosk mode for a fully dedicated panel.
- Now-playing tile (track, artwork, scrubber).
- Multiple Macs, and an iPad/iPhone client.

