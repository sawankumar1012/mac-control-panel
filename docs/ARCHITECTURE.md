# Architecture

## Goals

1. **Reliable on any home network.** Don't depend on mDNS, and recover by itself from Wi-Fi drops, Mac sleep and IP changes.
2. **Instant response.** Every tap is one small HTTP request over a kept-alive connection.
3. **Zero runtime dependencies.** The Mac side uses only Apple frameworks. The Android side uses only Compose plus the platform's own HTTP and JSON.

## Mac agent (`mac/`)

A single Swift program packaged as a background `ControlPanel.app` (`LSUIElement`, never shows in the Dock),
started by a launchd agent (`RunAtLoad`, `KeepAlive`).

| File | Responsibility |
|---|---|
| `main.swift` | HTTP/1.1 + SSE server on `Network.framework` (`NWListener`, port 8765), Bonjour advertising, app scan and icons, tiles config, actions, lock-state observer |
| `windows.swift` | Most-recently-used order, recent apps (Spotlight `kMDItemLastUsedDate` plus observed activations), window list, raise and close through the Accessibility API, ScreenCaptureKit previews |
| `ticktick.swift` | TickTick Open API client (personal token or OAuth), 45 s polling, optimistic mutations, task deep links |

Design decisions:

- **Opening apps uses `/usr/bin/open`, not `NSWorkspace.openApplication`.** When a background agent cold-launches an app with the latter, macOS hands focus back to the previous app.
- **The app bundle has a stable signature** (`make-cert.sh` creates a local self-signed identity). Privacy permissions (Accessibility, Screen Recording) are tied to the code signature. Ad-hoc signing changes it on every build and would reset the permissions each time.
- **`NSApplication.shared` is initialised** even though there is no UI. ScreenCaptureKit asserts unless the process has a window-server connection.
- **Previews are on-demand snapshots**, never a stream: one `SCScreenshotManager` capture per window when the sheet opens, scaled to at most 640 px, JPEG quality 0.7, cached for 5 s. That costs about 20–200 ms of CPU per window.
- **Closing a window** presses its `kAXCloseButtonAttribute`, the red traffic light. The app keeps running and still owns any "save changes?" dialog.
- **Window identity** comes from the private `_AXUIElementGetWindow`, which maps an Accessibility window to its `CGWindowID` so previews and raising refer to the same window. Accessibility can't see windows on other Spaces.

### HTTP API

All `/api/*` routes except `/api/ping` need the header `X-Token: <PIN>`.

| Method | Path | Body / query | Purpose |
|---|---|---|---|
| GET | `/api/ping` | | Discovery probe → `{ok, name}` |
| GET | `/api/state` | | Tiles, installed apps, running, front, recent, locked, tasks |
| GET | `/api/events` | | SSE stream: `running`, `recent`, `tiles`, `locked`, `tasks`, `ping` (every 5 s) |
| GET | `/api/icon/{bundleId}.png` | | 192 px app icon (cached on disk) |
| POST | `/api/run` | `{tile}` or `{app}` | Run a Quick tile or open/focus an app |
| POST | `/api/activate` | `{app}` | Focus the app, or return `{windows}` when it has more than one |
| GET | `/api/windows` | `?app=` | Window list `[{id, title, minimized}]` |
| POST | `/api/window` | `{app, window, op?}` | Raise or unminimize one window and activate the app. With `op: "close"`, press that window's close button and return the remaining `{windows}` |
| POST | `/api/app-op` | `{app, op}` | `new_window`, `hide`, `quit` |
| GET | `/api/preview/{windowId}.jpg` | | Window snapshot (404 without Screen Recording) |
| PUT | `/api/tiles` | `{tiles}` | Save the Quick layout (validated against the allowed actions) |
| GET/POST | `/api/tasks`, `/api/tasks/{complete,add,reschedule,delete,open,refresh,connect}` | `{id}`, `{title, projectId?, due}`, `{id, to}` | TickTick. `open` launches the Mac app on that task via `ticktick://<host>/webapp/#p/<projectId>/tasks/<id>` |
| GET | `/ticktick/login`, `/ticktick/callback` | | OAuth pages, **served only to localhost** |

State lives in `~/Library/Application Support/ControlPanel/`: `config.json` (PIN and tiles), `recent.json`,
`ticktick.json`, `ticktick-token.json`, `icons/` and `agent.log`.

## Android app (`android/`)

| File | Responsibility |
|---|---|
| `Controller.kt` | All state and networking: pairing, SSE loop with backoff and 12 s heartbeat watchdog, subnet-scan fallback, commands, icon cache, lock sync |
| `Discovery.kt` | `NsdManager` mDNS discovery (with a multicast lock) |
| `ScreenSync.kt` | Device admin (`lockNow`), wake lock to turn the screen on, foreground `LinkService` that keeps the link alive with the screen off |
| `Ui.kt` | Pager (Tasks · Open · Recent · Quick), tiles, motion helpers (`bouncy`, `shakeOn`, `jiggle`), window sheet, editor |
| `TasksUi.kt` | TickTick-style task board: smart lists, date sections, collapsible sidebar, swipe rows |

Reliability details:

- **Discovery:** mDNS first. Many ISP routers drop multicast between Wi-Fi clients, so the app also probes every address on its /24 subnet on port 8765 (64 in parallel, about 3 s for the whole subnet).
- **Wi-Fi latency:** while the panel is visible, the app holds a `WIFI_MODE_FULL_LOW_LATENCY` lock. This keeps the phone's Wi-Fi out of power-save, which otherwise adds 100 ms or more per tap.
- **Idempotent retries:** opening or focusing an app is retried once, which covers a stale keep-alive socket. Non-idempotent actions such as volume are never retried.
- **Gestures:** custom pointer handling claims a drag only in the direction it owns. Task rows take leftward drags and window cards take upward drags, so other drags fall through to the pager or the sheet. While a drag is in progress, the offset follows the finger directly (no per-event animations). On release, a `VelocityTracker` decides whether to open, close or dismiss, and a spring settles from the finger's velocity. Past the ends, movement rubber-bands instead of stopping hard.
- **Lock sync off** stops `LinkService` and calls `removeActiveAdmin`, so the app can be uninstalled without visiting Settings.
- **Lock sync:** the Mac sends `locked` events from `com.apple.screenIsLocked` and `com.apple.screenIsUnlocked`. The phone calls `lockNow()` only if the panel was on screen, and wakes only if *it* did the locking. On wake the activity (`showWhenLocked`) appears over the keyguard. The keyguard is dismissed only when the phone has no PIN set, so it never triggers a password prompt.
