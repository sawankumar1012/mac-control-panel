// ControlPanel Mac agent — tiny HTTP + SSE server that launches apps and runs actions.
// Only system frameworks; build with ./build.sh. Everything runs on the main queue.

import AppKit
import CoreGraphics
import Foundation
import Network

// MARK: - Paths, logging

let home = FileManager.default.homeDirectoryForCurrentUser
let supportDir = home.appendingPathComponent("Library/Application Support/ControlPanel")
let iconDir = supportDir.appendingPathComponent("icons")
let configURL = supportDir.appendingPathComponent("config.json")
let port: UInt16 = 8765
let serviceType = "_ctrlpanel._tcp"

func log(_ s: String) {
    let ts = ISO8601DateFormatter().string(from: Date())
    FileHandle.standardError.write("[\(ts)] \(s)\n".data(using: .utf8)!)
}

// MARK: - Config

struct Tile: Codable {
    var id: String
    var type: String          // "app" | "action"
    var app: String?          // bundle id
    var action: String?       // see allowedActions
    var arg: String?          // url / path / shortcut name / key combo
    var label: String?
}

struct Config: Codable {
    var pin: String
    var tiles: [Tile]
}

let allowedActions: Set<String> = [
    "volume_up", "volume_down", "mute", "play_pause", "next_track", "prev_track",
    "lock_screen", "display_sleep", "mission_control",
    "open_url", "open_path", "shortcut", "keys",
    "tasks_today",  // handled on the phone (jumps to the Tasks page)
]

func newId() -> String { "t" + String(UInt32.random(in: 0...UInt32.max), radix: 16) }

var config = Config(pin: "", tiles: [])

func saveConfig() {
    let enc = JSONEncoder()
    enc.outputFormatting = [.prettyPrinted, .sortedKeys]
    try? enc.encode(config).write(to: configURL, options: .atomic)
}

func loadConfig() {
    try? FileManager.default.createDirectory(at: iconDir, withIntermediateDirectories: true)
    if let data = try? Data(contentsOf: configURL), let c = try? JSONDecoder().decode(Config.self, from: data) {
        config = c
        return
    }
    config.pin = String(format: "%06d", Int.random(in: 0...999_999))
    config.tiles = defaultTiles()
    saveConfig()
}

func defaultTiles() -> [Tile] {
    let preferred = [
        "com.apple.finder", "com.apple.Safari", "com.google.Chrome", "com.brave.Browser",
        "com.todesktop.230313mzl4w4u92", "com.microsoft.VSCode", "com.anthropic.claudefordesktop",
        "com.apple.Terminal", "com.google.android.studio", "com.tinyspeck.slackmacgap",
        "ru.keepcoder.Telegram", "com.hnc.Discord", "com.apple.mail", "com.apple.Notes",
        "com.postmanlabs.mac", "com.apple.systempreferences",
    ]
    var tiles = preferred.filter { appsById[$0] != nil }.prefix(12).map {
        Tile(id: newId(), type: "app", app: $0)
    }
    for a in ["play_pause", "prev_track", "next_track", "volume_down", "volume_up", "mute", "mission_control", "lock_screen"] {
        tiles.append(Tile(id: newId(), type: "action", action: a))
    }
    return tiles
}

// MARK: - Installed apps

struct AppInfo { let id: String; let name: String; let path: String }

var apps: [AppInfo] = []
var appsById: [String: AppInfo] = [:]

func scanApps() {
    let fm = FileManager.default
    let dirs = ["/Applications", "/Applications/Utilities", "/System/Applications",
                "/System/Applications/Utilities", home.appendingPathComponent("Applications").path]
    var paths = ["/System/Library/CoreServices/Finder.app"]
    for d in dirs {
        for name in (try? fm.contentsOfDirectory(atPath: d)) ?? [] where name.hasSuffix(".app") {
            paths.append(d + "/" + name)
        }
    }
    var found: [AppInfo] = []
    var seen = Set<String>()
    for p in paths {
        guard let id = Bundle(path: p)?.bundleIdentifier, !seen.contains(id) else { continue }
        seen.insert(id)
        let name = fm.displayName(atPath: p).replacingOccurrences(of: ".app", with: "")
        found.append(AppInfo(id: id, name: name, path: p))
    }
    apps = found.sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    appsById = Dictionary(uniqueKeysWithValues: apps.map { ($0.id, $0) })
}

// MARK: - Screen lock

var macLocked = false

func readLocked() -> Bool {
    (CGSessionCopyCurrentDictionary() as? [String: Any])?["CGSSessionScreenIsLocked"] as? Bool ?? false
}

func setLocked(_ v: Bool) {
    guard v != macLocked else { return }
    macLocked = v
    log(v ? "Mac locked" : "Mac unlocked")
    broadcast("locked", ["locked": v])
}

func runningIds() -> [String] {
    NSWorkspace.shared.runningApplications
        .filter { $0.activationPolicy == .regular }
        .compactMap { $0.bundleIdentifier }
}

// MARK: - Icons

func iconPNG(_ id: String) -> Data? {
    let safe = id.replacingOccurrences(of: "/", with: "_")
    let file = iconDir.appendingPathComponent(safe + ".png")
    if let d = try? Data(contentsOf: file) { return d }
    guard let app = appsById[id] else { return nil }
    let img = NSWorkspace.shared.icon(forFile: app.path)
    let size = 192
    guard let rep = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: size, pixelsHigh: size,
                                     bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false,
                                     colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0) else { return nil }
    NSGraphicsContext.saveGraphicsState()
    NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: rep)
    img.draw(in: NSRect(x: 0, y: 0, width: size, height: size))
    NSGraphicsContext.restoreGraphicsState()
    guard let png = rep.representation(using: .png, properties: [:]) else { return nil }
    try? png.write(to: file, options: .atomic)
    return png
}

// MARK: - Actions

func axTrusted(prompt: Bool) -> Bool {
    let opts = [kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String: prompt] as CFDictionary
    return AXIsProcessTrustedWithOptions(opts)
}

// NX_KEYTYPE_* values from IOKit/hidsystem/ev_keymap.h
func postSystemKey(_ key: Int) {
    for down in [true, false] {
        let flags = NSEvent.ModifierFlags(rawValue: down ? 0xa00 : 0xb00)
        let data1 = (key << 16) | ((down ? 0xa : 0xb) << 8)
        let ev = NSEvent.otherEvent(with: .systemDefined, location: .zero, modifierFlags: flags,
                                    timestamp: 0, windowNumber: 0, context: nil, subtype: 8,
                                    data1: data1, data2: -1)
        ev?.cgEvent?.post(tap: .cghidEventTap)
    }
}

let keyCodes: [String: CGKeyCode] = [
    "a": 0, "s": 1, "d": 2, "f": 3, "h": 4, "g": 5, "z": 6, "x": 7, "c": 8, "v": 9, "b": 11,
    "q": 12, "w": 13, "e": 14, "r": 15, "y": 16, "t": 17, "1": 18, "2": 19, "3": 20, "4": 21,
    "6": 22, "5": 23, "=": 24, "9": 25, "7": 26, "-": 27, "8": 28, "0": 29, "]": 30, "o": 31,
    "u": 32, "[": 33, "i": 34, "p": 35, "return": 36, "enter": 36, "l": 37, "j": 38, "'": 39,
    "k": 40, ";": 41, "\\": 42, ",": 43, "/": 44, "n": 45, "m": 46, ".": 47, "tab": 48,
    "space": 49, "`": 50, "delete": 51, "backspace": 51, "escape": 53, "esc": 53,
    "f1": 122, "f2": 120, "f3": 99, "f4": 118, "f5": 96, "f6": 97, "f7": 98, "f8": 100,
    "f9": 101, "f10": 109, "f11": 103, "f12": 111, "home": 115, "pageup": 116,
    "forwarddelete": 117, "end": 119, "pagedown": 121, "left": 123, "right": 124,
    "down": 125, "up": 126,
]

func postKeys(_ combo: String) -> String? {
    var flags: CGEventFlags = []
    var code: CGKeyCode?
    for part in combo.lowercased().split(separator: "+").map({ $0.trimmingCharacters(in: .whitespaces) }) {
        switch part {
        case "cmd", "command": flags.insert(.maskCommand)
        case "shift": flags.insert(.maskShift)
        case "alt", "opt", "option": flags.insert(.maskAlternate)
        case "ctrl", "control": flags.insert(.maskControl)
        case "fn": flags.insert(.maskSecondaryFn)
        default:
            guard let c = keyCodes[part] else { return "Unknown key '\(part)'" }
            code = c
        }
    }
    guard let key = code else { return "No key in '\(combo)'" }
    for down in [true, false] {
        let ev = CGEvent(keyboardEventSource: nil, virtualKey: key, keyDown: down)
        ev?.flags = flags
        ev?.post(tap: .cghidEventTap)
    }
    return nil
}

func appleScript(_ src: String) -> String? {
    var err: NSDictionary?
    NSAppleScript(source: src)?.executeAndReturnError(&err)
    return err.map { "\($0[NSAppleScript.errorMessage] ?? "AppleScript error")" }
}

func runProcess(_ path: String, _ args: [String]) -> String? {
    let p = Process()
    p.executableURL = URL(fileURLWithPath: path)
    p.arguments = args
    do { try p.run() } catch { return error.localizedDescription }
    return nil
}

func lockScreen() -> String? {
    typealias Fn = @convention(c) () -> Int32
    if let h = dlopen("/System/Library/PrivateFrameworks/login.framework/Versions/Current/login", RTLD_NOW),
       let sym = dlsym(h, "SACLockScreenImmediate") {
        _ = unsafeBitCast(sym, to: Fn.self)()
        return nil
    }
    return postKeys("ctrl+cmd+q")
}

func launchApp(_ id: String, done: @escaping (String?) -> Void) {
    guard let url = appsById[id].map({ URL(fileURLWithPath: $0.path) })
            ?? NSWorkspace.shared.urlForApplication(withBundleIdentifier: id) else {
        return done("App not found: \(id)")
    }
    // /usr/bin/open instead of NSWorkspace.openApplication: from a background agent the latter
    // launches the app but macOS hands focus back to the previous app on cold launch.
    let p = Process()
    p.executableURL = URL(fileURLWithPath: "/usr/bin/open")
    p.arguments = [url.path]
    let errPipe = Pipe()
    p.standardError = errPipe
    p.terminationHandler = { proc in
        let msg = String(decoding: errPipe.fileHandleForReading.readDataToEndOfFile(), as: UTF8.self)
        DispatchQueue.main.async { done(proc.terminationStatus == 0 ? nil : msg.isEmpty ? "open failed" : msg) }
    }
    do { try p.run() } catch { done(error.localizedDescription) }
}

func runAction(_ action: String, arg: String?) -> String? {
    let needsAX: Set<String> = ["play_pause", "next_track", "prev_track", "keys"]
    if needsAX.contains(action) && !axTrusted(prompt: true) {
        return "Grant Accessibility to controlpanel in System Settings → Privacy & Security"
    }
    let ax = axTrusted(prompt: false)
    switch action {
    case "volume_up":
        if ax { postSystemKey(0); return nil }
        return appleScript("set volume output volume ((output volume of (get volume settings)) + 6)")
    case "volume_down":
        if ax { postSystemKey(1); return nil }
        return appleScript("set volume output volume ((output volume of (get volume settings)) - 6)")
    case "mute":
        if ax { postSystemKey(7); return nil }
        return appleScript("set volume output muted (not (output muted of (get volume settings)))")
    case "play_pause": postSystemKey(16); return nil
    case "next_track": postSystemKey(17); return nil
    case "prev_track": postSystemKey(18); return nil
    case "lock_screen": return lockScreen()
    case "display_sleep": return runProcess("/usr/bin/pmset", ["displaysleepnow"])
    case "mission_control": return runProcess("/usr/bin/open", ["-a", "Mission Control"])
    case "open_url":
        guard let s = arg, let u = URL(string: s), u.scheme != nil else { return "Invalid URL" }
        return NSWorkspace.shared.open(u) ? nil : "Could not open URL"
    case "open_path":
        guard let s = arg, !s.isEmpty else { return "Missing path" }
        let path = (s as NSString).expandingTildeInPath
        guard FileManager.default.fileExists(atPath: path) else { return "Path not found" }
        return NSWorkspace.shared.open(URL(fileURLWithPath: path)) ? nil : "Could not open path"
    case "shortcut":
        guard let s = arg, !s.isEmpty else { return "Missing shortcut name" }
        return runProcess("/usr/bin/shortcuts", ["run", s])
    case "keys":
        guard let s = arg, !s.isEmpty else { return "Missing key combo" }
        return postKeys(s)
    case "tasks_today": return nil
    default: return "Unknown action"
    }
}

// MARK: - HTTP

struct Request {
    let method: String
    let path: String
    let query: [String: String]
    let headers: [String: String]
    let body: Data
}

func json(_ obj: Any) -> Data {
    (try? JSONSerialization.data(withJSONObject: obj)) ?? Data("{}".utf8)
}

let statusText = [200: "OK", 204: "No Content", 400: "Bad Request", 401: "Unauthorized", 404: "Not Found"]

final class Conn {
    let c: NWConnection
    var buf: [UInt8] = []
    var isSSE = false
    var closed = false

    init(_ c: NWConnection) { self.c = c }

    func receive() {
        c.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self] data, _, done, err in
            guard let self else { return }
            if let d = data, !d.isEmpty { self.buf.append(contentsOf: d); self.process() }
            if done || err != nil { self.close(); return }
            self.receive()
        }
    }

    func close() {
        if closed { return }
        closed = true
        sseClients.removeAll { $0 === self }
        c.cancel()
    }

    func process() {
        while !isSSE {
            guard let end = findHeaderEnd() else {
                if buf.count > 64 * 1024 { close() }
                return
            }
            let head = String(decoding: buf[0..<end], as: UTF8.self)
            var lines = head.components(separatedBy: "\r\n")
            let parts = lines.removeFirst().split(separator: " ")
            guard parts.count >= 2 else { close(); return }
            var headers: [String: String] = [:]
            for l in lines {
                if let i = l.firstIndex(of: ":") {
                    headers[l[..<i].lowercased()] = l[l.index(after: i)...].trimmingCharacters(in: .whitespaces)
                }
            }
            let len = Int(headers["content-length"] ?? "0") ?? 0
            guard len <= 1_000_000 else { close(); return }
            guard buf.count >= end + 4 + len else { return }
            let body = Data(buf[(end + 4)..<(end + 4 + len)])
            buf.removeFirst(end + 4 + len)

            let target = String(parts[1])
            let comps = URLComponents(string: target)
            var query: [String: String] = [:]
            for q in comps?.queryItems ?? [] { query[q.name] = q.value ?? "" }
            handle(Request(method: String(parts[0]), path: comps?.path ?? target, query: query,
                           headers: headers, body: body), self)
        }
    }

    func findHeaderEnd() -> Int? {
        guard buf.count >= 4 else { return nil }
        for i in 0...(buf.count - 4) where buf[i] == 13 && buf[i + 1] == 10 && buf[i + 2] == 13 && buf[i + 3] == 10 {
            return i
        }
        return nil
    }

    func send(_ status: Int, _ body: Data = Data(), type: String = "application/json", cache: Bool = false) {
        var head = "HTTP/1.1 \(status) \(statusText[status] ?? "")\r\n"
        head += "Content-Type: \(type)\r\nContent-Length: \(body.count)\r\nConnection: keep-alive\r\n"
        head += cache ? "Cache-Control: max-age=86400\r\n" : "Cache-Control: no-store\r\n"
        head += "\r\n"
        write(Data(head.utf8) + body)
    }

    func startSSE() {
        isSSE = true
        write(Data("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-store\r\nConnection: keep-alive\r\n\r\n".utf8))
        sseClients.append(self)
    }

    func event(_ name: String, _ obj: Any) {
        write(Data("event: \(name)\ndata: ".utf8) + json(obj) + Data("\n\n".utf8))
    }

    func write(_ d: Data) {
        if closed { return }
        c.send(content: d, completion: .contentProcessed { [weak self] err in
            if err != nil { self?.close() }
        })
    }
}

var connections: [ObjectIdentifier: Conn] = [:]
var sseClients: [Conn] = []

func broadcast(_ name: String, _ obj: Any) {
    for c in sseClients { c.event(name, obj) }
}

func tileJSON(_ t: Tile) -> [String: Any] {
    var d: [String: Any] = ["id": t.id, "type": t.type]
    if let v = t.app { d["app"] = v; d["name"] = appsById[v]?.name ?? v }
    if let v = t.action { d["action"] = v }
    if let v = t.arg { d["arg"] = v }
    if let v = t.label { d["label"] = v }
    return d
}

func stateJSON() -> [String: Any] {
    let running = runningOrdered()  // first: registers apps outside the scanned folders
    return [
        "name": Host.current().localizedName ?? "Mac",
        "tiles": config.tiles.map(tileJSON),
        "apps": apps.map { ["id": $0.id, "name": $0.name] },
        "running": running,
        "front": frontId(),
        "recent": recentIds(),
        "actions": allowedActions.sorted(),
        "locked": macLocked,
        "tasks": ttPayload(),
    ]
}

func validate(_ tiles: [Tile]) -> String? {
    var ids = Set<String>()
    for t in tiles {
        if ids.contains(t.id) { return "Duplicate tile id \(t.id)" }
        ids.insert(t.id)
        switch t.type {
        case "app": if t.app?.isEmpty ?? true { return "App tile without app" }
        case "action": if !allowedActions.contains(t.action ?? "") { return "Unknown action \(t.action ?? "")" }
        default: return "Unknown tile type \(t.type)"
        }
    }
    return nil
}

func jsonBody(_ r: Request) -> [String: Any] {
    (try? JSONSerialization.jsonObject(with: r.body)) as? [String: Any] ?? [:]
}

func okJSON(_ err: String?) -> [String: Any] { err.map { ["ok": false, "error": $0] } ?? ["ok": true] }

/// TickTick OAuth pages are served only to the Mac itself (its browser), never to the LAN.
func isLocal(_ c: Conn) -> Bool {
    if case .hostPort(let host, _) = c.c.endpoint {
        let h = "\(host)"
        return h.hasPrefix("127.") || h == "::1" || h.hasSuffix("%lo0") || h.contains("::ffff:127.")
    }
    return false
}

func page(_ title: String, _ body: String, redirect: String? = nil) -> Data {
    let meta = redirect.map { "<meta http-equiv=\"refresh\" content=\"0;url=\($0)\">" } ?? ""
    return Data("""
    <!doctype html><meta charset="utf-8">\(meta)<title>\(title)</title>
    <body style="font:16px -apple-system;background:#000;color:#fff;display:grid;place-items:center;height:90vh">
    <div style="text-align:center"><h2>\(title)</h2><p style="color:#8e8e93">\(body)</p></div>
    """.utf8)
}

func handleTickTickPage(_ r: Request, _ c: Conn) {
    guard isLocal(c) else { return c.send(404) }
    switch r.path {
    case "/ticktick/login":
        guard let url = ttLoginURL() else {
            return c.send(200, page("TickTick not configured", "Add client_id / client_secret to ticktick.json"), type: "text/html")
        }
        c.send(200, page("Redirecting to TickTick…", "", redirect: url), type: "text/html")
    case "/ticktick/callback":
        guard r.query["state"] == ttOAuthState, let code = r.query["code"] else {
            return c.send(400, page("Login failed", "Invalid or expired login link. Try again from the phone."), type: "text/html")
        }
        ttExchange(code: code) { err in
            c.send(200, err == nil ? page("TickTick connected ✓", "You can close this tab.")
                                   : page("Login failed", err!), type: "text/html")
        }
    default: c.send(404)
    }
}

func handle(_ r: Request, _ c: Conn) {
    if r.path.hasPrefix("/ticktick/") { return handleTickTickPage(r, c) }
    if r.method == "GET" && r.path == "/api/ping" {
        return c.send(200, json(["ok": true, "name": Host.current().localizedName ?? "Mac", "version": 1]))
    }
    let token = r.headers["x-token"] ?? r.query["token"]
    guard token == config.pin else { return c.send(401, json(["ok": false, "error": "Bad PIN"])) }

    switch (r.method, r.path) {
    case ("GET", "/api/state"):
        c.send(200, json(stateJSON()))

    case ("GET", "/api/events"):
        c.startSSE()
        c.event("running", runningJSON())
        c.event("locked", ["locked": macLocked])
        c.event("tasks", ttPayload())

    case ("GET", let p) where p.hasPrefix("/api/icon/") && p.hasSuffix(".png"):
        let id = String(p.dropFirst("/api/icon/".count).dropLast(4))
        if let png = iconPNG(id) { c.send(200, png, type: "image/png", cache: true) } else { c.send(404) }

    case ("POST", "/api/run"):
        let body = (try? JSONSerialization.jsonObject(with: r.body)) as? [String: Any] ?? [:]
        var tile: Tile?
        if let id = body["tile"] as? String { tile = config.tiles.first { $0.id == id } }
        else if let app = body["app"] as? String { tile = Tile(id: "", type: "app", app: app) }
        guard let t = tile else { return c.send(404, json(["ok": false, "error": "Unknown tile"])) }
        let reply: (String?) -> Void = { err in
            if let err { log("run \(t.app ?? t.action ?? "?") failed: \(err)") }
            let res: [String: Any] = err.map { ["ok": false, "error": $0] } ?? ["ok": true]
            c.send(200, json(res))
        }
        if t.type == "app" { launchApp(t.app!, done: reply) } else { reply(runAction(t.action!, arg: t.arg)) }

    case ("PUT", "/api/tiles"):
        struct Body: Decodable { var tiles: [Tile] }
        guard let b = try? JSONDecoder().decode(Body.self, from: r.body) else {
            return c.send(400, json(["ok": false, "error": "Invalid JSON"]))
        }
        if let err = validate(b.tiles) { return c.send(400, json(["ok": false, "error": err])) }
        config.tiles = b.tiles
        saveConfig()
        c.send(200, json(["ok": true]))
        broadcast("tiles", config.tiles.map(tileJSON))

    case ("POST", "/api/activate"):
        guard let app = jsonBody(r)["app"] as? String else { return c.send(400) }
        activate(app) { c.send(200, json($0)) }

    case ("GET", "/api/windows"):
        c.send(200, json(["windows": windowsJSON(appWindows(r.query["app"] ?? ""))]))

    case ("POST", "/api/window"):
        let b = jsonBody(r)
        guard let app = b["app"] as? String, let wid = (b["window"] as? NSNumber)?.uint32Value else { return c.send(400) }
        if (b["op"] as? String) == "close" {
            let err = closeWindow(app, wid)
            // Give the app a moment to tear the window down, then return what's left.
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) {
                var res = okJSON(err)
                res["windows"] = windowsJSON(appWindows(app))
                c.send(200, json(res))
            }
            return
        }
        focusWindow(app, wid) { c.send(200, json(okJSON($0))) }

    case ("POST", "/api/app-op"):
        let b = jsonBody(r)
        guard let app = b["app"] as? String, let op = b["op"] as? String else { return c.send(400) }
        appOp(app, op) { c.send(200, json(okJSON($0))) }

    case ("GET", let p) where p.hasPrefix("/api/preview/") && p.hasSuffix(".jpg"):
        guard let wid = UInt32(p.dropFirst("/api/preview/".count).dropLast(4)) else { return c.send(400) }
        preview(wid) { data in
            if let data { c.send(200, data, type: "image/jpeg") } else { c.send(404) }
        }

    case ("GET", "/api/tasks"):
        c.send(200, json(ttPayload()))

    case ("POST", "/api/tasks/connect"):
        NSWorkspace.shared.open(URL(string: "http://localhost:\(port)/ticktick/login")!)
        c.send(200, json(["ok": ttConfig() != nil, "error": ttConfig() == nil ? "Add your TickTick keys to ticktick.json on the Mac" : ""]))

    case ("POST", "/api/tasks/refresh"):
        ttSync()
        c.send(200, json(["ok": true]))

    case ("POST", let p) where p.hasPrefix("/api/tasks/"):
        let b = jsonBody(r)
        let reply: (String?) -> Void = { c.send(200, json(okJSON($0))) }
        let id = b["id"] as? String ?? ""
        switch p {
        case "/api/tasks/complete": ttComplete(id, done: reply)
        case "/api/tasks/delete": ttDelete(id, done: reply)
        case "/api/tasks/open": ttOpen(id, done: reply)
        case "/api/tasks/reschedule": ttReschedule(id, to: b["to"] as? String ?? "", done: reply)
        case "/api/tasks/add":
            let title = (b["title"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            guard !title.isEmpty else { return reply("Empty title") }
            ttAdd(title: title, projectId: b["projectId"] as? String, due: b["due"] as? String ?? "none", done: reply)
        default: c.send(404)
        }

    case ("POST", "/api/rescan"):
        scanApps()
        c.send(200, json(stateJSON()))

    default:
        c.send(404, json(["ok": false, "error": "Not found"]))
    }
}

// MARK: - Main

func localIPs() -> [String] {
    var out: [String] = []
    var ifaddr: UnsafeMutablePointer<ifaddrs>?
    guard getifaddrs(&ifaddr) == 0, let first = ifaddr else { return out }
    defer { freeifaddrs(ifaddr) }
    for p in sequence(first: first, next: { $0.pointee.ifa_next }) {
        let a = p.pointee
        guard a.ifa_addr.pointee.sa_family == UInt8(AF_INET) else { continue }
        let name = String(cString: a.ifa_name)
        guard name.hasPrefix("en") else { continue }
        var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
        getnameinfo(a.ifa_addr, socklen_t(a.ifa_addr.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST)
        out.append(String(cString: host))
    }
    return out
}

// Connects to the window server (ScreenCaptureKit asserts without it); no Dock icon, never active.
let nsApp = NSApplication.shared
nsApp.setActivationPolicy(.prohibited)

scanApps()
loadConfig()
loadRecent()
if let id = NSWorkspace.shared.frontmostApplication?.bundleIdentifier { mru = [id] }

if CommandLine.arguments.dropFirst().first == "pin" {
    print("PIN: \(config.pin)")
    print("Mac IPs: \(localIPs().joined(separator: ", "))  port \(port)")
    exit(0)
}

let listener: NWListener
do {
    let params = NWParameters.tcp
    params.allowLocalEndpointReuse = true
    listener = try NWListener(using: params, on: NWEndpoint.Port(rawValue: port)!)
} catch {
    log("Cannot listen on \(port): \(error)")
    exit(1)
}
listener.service = NWListener.Service(name: Host.current().localizedName ?? "Mac", type: serviceType)
listener.stateUpdateHandler = { st in
    switch st {
    case .ready: log("Listening on \(localIPs().joined(separator: ", ")):\(port) — PIN \(config.pin)")
    case .failed(let e): log("Listener failed: \(e)"); exit(1)  // launchd restarts us
    default: break
    }
}
listener.newConnectionHandler = { nc in
    let conn = Conn(nc)
    let key = ObjectIdentifier(conn)
    connections[key] = conn
    nc.stateUpdateHandler = { st in
        switch st {
        case .failed, .cancelled: conn.close(); connections[key] = nil
        default: break
        }
    }
    conn.c.start(queue: .main)
    conn.receive()
}
listener.start(queue: .main)

if !axTrusted(prompt: true) { log("Accessibility not granted — window list / media keys disabled") }
if !CGPreflightScreenCaptureAccess() {
    _ = CGRequestScreenCaptureAccess()
    log("Screen Recording not granted — window previews disabled")
}

let nc = NSWorkspace.shared.notificationCenter
for name in [NSWorkspace.didLaunchApplicationNotification, NSWorkspace.didTerminateApplicationNotification] {
    nc.addObserver(forName: name, object: nil, queue: .main) { _ in
        broadcast("running", runningJSON())
        broadcast("recent", recentIds())
    }
}
nc.addObserver(forName: NSWorkspace.didActivateApplicationNotification, object: nil, queue: .main) { note in
    let app = note.userInfo?[NSWorkspace.applicationUserInfoKey] as? NSRunningApplication
    if let id = app?.bundleIdentifier { noteActivated(id) }
    broadcast("running", runningJSON())
}

macLocked = readLocked()
let dnc = DistributedNotificationCenter.default()
dnc.addObserver(forName: .init("com.apple.screenIsLocked"), object: nil, queue: .main) { _ in setLocked(true) }
dnc.addObserver(forName: .init("com.apple.screenIsUnlocked"), object: nil, queue: .main) { _ in setLocked(false) }

ttLoadToken()
ttSync()
// TickTick has no push; poll it. Cheap: one request per list every 45s.
Timer.scheduledTimer(withTimeInterval: 45, repeats: true) { _ in ttSync() }
// Pick up a token pasted into ticktick.json without restarting the agent.
Timer.scheduledTimer(withTimeInterval: 3, repeats: true) { _ in
    if ttToken == nil { ttLoadToken(); if ttToken != nil { log("TickTick token loaded"); ttSync() } else { ttPublish() } }
}

// Heartbeat lets the phone detect a dead connection within seconds.
Timer.scheduledTimer(withTimeInterval: 5, repeats: true) { _ in
    broadcast("ping", ["t": Int(Date().timeIntervalSince1970)])
}

nsApp.run()
