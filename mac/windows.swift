// Running-app order, recent apps, per-window control (Accessibility) and window previews (ScreenCaptureKit).

import AppKit
import ApplicationServices
import CoreServices
import ImageIO
import ScreenCaptureKit
import UniformTypeIdentifiers

// MARK: - Running order + recent apps

/// Bundle ids of running apps, most recently activated first.
var mru: [String] = []
/// Activations observed by the agent (persisted), merged with Spotlight's last-used dates.
var lastUsed: [String: Date] = [:]
var spotlightUsed: [String: Date] = [:]
var spotlightAt = Date.distantPast
let recentURL = supportDir.appendingPathComponent("recent.json")

func loadRecent() {
    guard let d = try? Data(contentsOf: recentURL),
          let m = try? JSONDecoder().decode([String: Double].self, from: d) else { return }
    lastUsed = m.mapValues { Date(timeIntervalSince1970: $0) }
}

func noteActivated(_ id: String) {
    mru.removeAll { $0 == id }
    mru.insert(id, at: 0)
    lastUsed[id] = Date()
    try? JSONEncoder().encode(lastUsed.mapValues { $0.timeIntervalSince1970 }).write(to: recentURL, options: .atomic)
}

/// Running regular apps in MRU order. Apps outside the scanned folders are registered on the fly
/// so their names and icons resolve.
func runningOrdered() -> [String] {
    var ids: [String] = []
    for app in NSWorkspace.shared.runningApplications where app.activationPolicy == .regular {
        guard let id = app.bundleIdentifier else { continue }
        ids.append(id)
        if appsById[id] == nil, let url = app.bundleURL {
            let info = AppInfo(id: id, name: app.localizedName ?? url.deletingPathExtension().lastPathComponent, path: url.path)
            apps.append(info)
            appsById[id] = info
        }
    }
    let running = Set(ids)
    mru = mru.filter(running.contains)
    return mru + ids.filter { !mru.contains($0) }
}

func frontId() -> String { NSWorkspace.shared.frontmostApplication?.bundleIdentifier ?? "" }

func runningJSON() -> [String: Any] {
    let ids = runningOrdered()
    return ["apps": ids, "front": frontId(), "names": Dictionary(uniqueKeysWithValues: ids.map { ($0, appsById[$0]?.name ?? $0) })]
}

/// Recently used apps that are not running, newest first.
func recentIds(limit: Int = 28) -> [String] {
    if Date().timeIntervalSince(spotlightAt) > 120 {
        spotlightAt = Date()
        for a in apps {
            if let item = MDItemCreate(nil, a.path as CFString),
               let d = MDItemCopyAttribute(item, kMDItemLastUsedDate) as? Date {
                spotlightUsed[a.id] = d
            }
        }
    }
    var dates = spotlightUsed
    for (k, v) in lastUsed where v > dates[k] ?? .distantPast { dates[k] = v }
    let running = Set(runningIds())
    return dates.filter { !running.contains($0.key) && appsById[$0.key] != nil }
        .sorted { $0.value > $1.value }
        .prefix(limit)
        .map { $0.key }
}

// MARK: - Windows (Accessibility)

@_silgen_name("_AXUIElementGetWindow")
func _AXUIElementGetWindow(_ element: AXUIElement, _ id: UnsafeMutablePointer<CGWindowID>) -> AXError

struct WinInfo {
    let id: UInt32
    let title: String
    let minimized: Bool
    let element: AXUIElement
}

func axValue<T>(_ el: AXUIElement, _ attr: String) -> T? {
    var v: CFTypeRef?
    guard AXUIElementCopyAttributeValue(el, attr as CFString, &v) == .success else { return nil }
    return v as? T
}

/// Standard windows of a running app on the current Space (AX can't see other Spaces).
func appWindows(_ bundleId: String) -> [WinInfo] {
    guard axTrusted(prompt: false),
          let app = NSRunningApplication.runningApplications(withBundleIdentifier: bundleId).first else { return [] }
    let axApp = AXUIElementCreateApplication(app.processIdentifier)
    AXUIElementSetMessagingTimeout(axApp, 0.5)
    let wins: [AXUIElement] = axValue(axApp, kAXWindowsAttribute) ?? []
    return wins.compactMap { w in
        guard (axValue(w, kAXSubroleAttribute) as String?) == kAXStandardWindowSubrole else { return nil }
        var wid: CGWindowID = 0
        _ = _AXUIElementGetWindow(w, &wid)
        return WinInfo(id: wid, title: axValue(w, kAXTitleAttribute) ?? "",
                       minimized: axValue(w, kAXMinimizedAttribute) ?? false, element: w)
    }
}

func windowsJSON(_ wins: [WinInfo]) -> [[String: Any]] {
    wins.map { ["id": $0.id, "title": $0.title, "minimized": $0.minimized] }
}

/// Tap on an open app: focus it directly unless it has several windows, then let the phone choose.
func activate(_ id: String, done: @escaping ([String: Any]) -> Void) {
    let wins = appWindows(id)
    if wins.count > 1 { return done(["ok": true, "windows": windowsJSON(wins)]) }
    launchApp(id) { err in done(err.map { ["ok": false, "error": $0] } ?? ["ok": true]) }
}

func focusWindow(_ id: String, _ wid: UInt32, done: @escaping (String?) -> Void) {
    if let w = appWindows(id).first(where: { $0.id == wid }) {
        if w.minimized { AXUIElementSetAttributeValue(w.element, kAXMinimizedAttribute as CFString, kCFBooleanFalse) }
        AXUIElementSetAttributeValue(w.element, kAXMainAttribute as CFString, kCFBooleanTrue)
        AXUIElementPerformAction(w.element, kAXRaiseAction as CFString)
    }
    launchApp(id, done: done)  // activates the app with the raised window on top
}

/// Presses the window's own close button, like clicking the red traffic light.
func closeWindow(_ id: String, _ wid: UInt32) -> String? {
    guard let w = appWindows(id).first(where: { $0.id == wid }) else { return "Window not found" }
    guard let button: AXUIElement = axValue(w.element, kAXCloseButtonAttribute) else { return "This window can't be closed" }
    return AXUIElementPerformAction(button, kAXPressAction as CFString) == .success ? nil : "Could not close window"
}

func appOp(_ id: String, _ op: String, done: @escaping (String?) -> Void) {
    guard let app = NSRunningApplication.runningApplications(withBundleIdentifier: id).first else {
        return op == "new_window" ? launchApp(id, done: done) : done("App is not running")
    }
    switch op {
    case "hide": done(app.hide() ? nil : "Could not hide")
    case "quit": done(app.terminate() ? nil : "Could not quit")
    case "new_window":
        guard axTrusted(prompt: true) else { return done("Grant Accessibility to controlpanel") }
        launchApp(id) { err in
            if let err { return done(err) }
            // Give the activation a moment so Cmd+N lands in the right app.
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.25) { done(postKeys("cmd+n")) }
        }
    default: done("Unknown op")
    }
}

// MARK: - Previews (ScreenCaptureKit one-shot captures, only on request)

var previewCache: [UInt32: (data: Data, at: Date)] = [:]
let previewMaxPx: CGFloat = 640

func preview(_ wid: UInt32, done: @escaping (Data?) -> Void) {
    if let c = previewCache[wid], Date().timeIntervalSince(c.at) < 5 { return done(c.data) }
    guard CGPreflightScreenCaptureAccess() else { return done(nil) }
    SCShareableContent.getExcludingDesktopWindows(true, onScreenWindowsOnly: false) { content, _ in
        guard let win = content?.windows.first(where: { $0.windowID == wid }), win.frame.width > 1 else {
            return DispatchQueue.main.async { done(nil) }
        }
        let cfg = SCStreamConfiguration()
        let scale = min(1, previewMaxPx / max(win.frame.width, win.frame.height))
        cfg.width = Int(win.frame.width * scale)
        cfg.height = Int(win.frame.height * scale)
        cfg.showsCursor = false
        cfg.ignoreShadowsSingleWindow = true
        let filter = SCContentFilter(desktopIndependentWindow: win)
        SCScreenshotManager.captureImage(contentFilter: filter, configuration: cfg) { img, _ in
            let data = img.flatMap(jpeg)
            DispatchQueue.main.async {
                if let data { previewCache[wid] = (data, Date()) }
                done(data)
            }
        }
    }
}

func jpeg(_ img: CGImage) -> Data? {
    let out = NSMutableData()
    guard let dest = CGImageDestinationCreateWithData(out, UTType.jpeg.identifier as CFString, 1, nil) else { return nil }
    CGImageDestinationAddImage(dest, img, [kCGImageDestinationLossyCompressionQuality: 0.7] as CFDictionary)
    return CGImageDestinationFinalize(dest) ? out as Data : nil
}
