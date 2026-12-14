// TickTick via the official Open API (OAuth). The agent owns the token, polls TickTick,
// and pushes open tasks to the phone over SSE; the phone sends complete/add/reschedule/delete.

import AppKit
import Foundation

/// Either a personal API token (TickTick → Settings → Account → API token), used directly,
/// or an OAuth app's client_id / client_secret for the browser sign-in flow.
struct TTConfig: Decodable {
    let token: String?
    let client_id: String?
    let client_secret: String?
    let host: String?

    var personalToken: String? { token.flatMap { $0.isEmpty || $0.hasPrefix("PASTE") ? nil : $0 } }
    var hasOAuth: Bool { !(client_id ?? "").isEmpty && !(client_id ?? "").hasPrefix("PASTE") }
}

let ttConfigURL = supportDir.appendingPathComponent("ticktick.json")
let ttTokenURL = supportDir.appendingPathComponent("ticktick-token.json")
let ttRedirect = "http://localhost:\(port)/ticktick/callback"
let ttScope = "tasks:read tasks:write"

var ttToken: String?
var ttRejected: String?  // token TickTick refused; not retried until ticktick.json changes
var ttLists: [[String: Any]] = []
var ttTasks: [String: [String: Any]] = [:]  // task id -> raw TickTick task (open tasks only)
var ttLastPayload = Data()
var ttSyncing = false
var ttOAuthState = UUID().uuidString

func ttConfig() -> TTConfig? {
    guard let d = try? Data(contentsOf: ttConfigURL), let c = try? JSONDecoder().decode(TTConfig.self, from: d),
          c.personalToken != nil || c.hasOAuth else { return nil }
    return c
}

var ttHost: String { ttConfig()?.host ?? "ticktick.com" }
var ttWeb: String { "https://\(ttHost)" }
var ttAPI: String { "https://api.\(ttHost)/open/v1" }

func ttLoadToken() {
    if let t = ttConfig()?.personalToken { if t != ttRejected { ttToken = t }; return }
    guard let d = try? Data(contentsOf: ttTokenURL),
          let o = try? JSONSerialization.jsonObject(with: d) as? [String: Any],
          let t = o["access_token"] as? String else { return }
    if let exp = o["expires_at"] as? Double, exp < Date().timeIntervalSince1970 { return }
    ttToken = t
}

func ttSaveToken(_ t: String, expiresIn: Double) {
    ttToken = t
    let o: [String: Any] = ["access_token": t, "expires_at": Date().timeIntervalSince1970 + expiresIn]
    try? JSONSerialization.data(withJSONObject: o).write(to: ttTokenURL, options: .atomic)
    chmod(ttTokenURL.path, 0o600)
}

// MARK: - Dates

let ttDateIn: [DateFormatter] = ["yyyy-MM-dd'T'HH:mm:ss.SSSZ", "yyyy-MM-dd'T'HH:mm:ssZ"].map {
    let f = DateFormatter()
    f.locale = Locale(identifier: "en_US_POSIX")
    f.dateFormat = $0
    return f
}

let ttDateOut: DateFormatter = {
    let f = DateFormatter()
    f.locale = Locale(identifier: "en_US_POSIX")
    f.timeZone = TimeZone(identifier: "UTC")
    f.dateFormat = "yyyy-MM-dd'T'HH:mm:ssZ"
    return f
}()

func ttParse(_ s: Any?) -> Date? {
    guard let s = s as? String else { return nil }
    for f in ttDateIn { if let d = f.date(from: s) { return d } }
    return nil
}

/// "today" | "tomorrow" | "next_week" (next Monday) → start of that day.
func ttTargetDay(_ to: String) -> Date? {
    let cal = Calendar.current
    let today = cal.startOfDay(for: Date())
    switch to {
    case "today": return today
    case "tomorrow": return cal.date(byAdding: .day, value: 1, to: today)
    case "next_week":
        let weekday = cal.component(.weekday, from: today)  // 1 = Sunday
        let toMonday = (9 - weekday) % 7
        return cal.date(byAdding: .day, value: toMonday == 0 ? 7 : toMonday, to: today)
    default: return nil
    }
}

// MARK: - HTTP

func ttRequest(_ method: String, _ path: String, _ body: Any? = nil, done: @escaping (Int, Any?) -> Void) {
    guard let token = ttToken, let url = URL(string: ttAPI + path) else { return done(401, nil) }
    var req = URLRequest(url: url, timeoutInterval: 15)
    req.httpMethod = method
    req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
    if let body {
        req.httpBody = try? JSONSerialization.data(withJSONObject: body)
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
    }
    URLSession.shared.dataTask(with: req) { data, resp, _ in
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        let obj = data.flatMap { try? JSONSerialization.jsonObject(with: $0, options: [.fragmentsAllowed]) }
        DispatchQueue.main.async {
            if code == 401 {
                log("TickTick token rejected (\(path)); reconnect needed")
                ttRejected = ttToken
                ttToken = nil
                try? FileManager.default.removeItem(at: ttTokenURL)
                ttPublish()
            }
            done(code, obj)
        }
    }.resume()
}

// MARK: - OAuth (browser on the Mac → localhost callback)

func ttLoginURL() -> String? {
    guard let c = ttConfig(), c.hasOAuth, let clientId = c.client_id else { return nil }
    ttOAuthState = UUID().uuidString
    var u = URLComponents(string: "\(ttWeb)/oauth/authorize")!
    u.queryItems = [
        .init(name: "scope", value: ttScope), .init(name: "client_id", value: clientId),
        .init(name: "state", value: ttOAuthState), .init(name: "redirect_uri", value: ttRedirect),
        .init(name: "response_type", value: "code"),
    ]
    return u.url?.absoluteString
}

func ttExchange(code: String, done: @escaping (String?) -> Void) {
    guard let c = ttConfig(), c.hasOAuth, let id = c.client_id, let secret = c.client_secret else {
        return done("Missing client_id / client_secret in ticktick.json")
    }
    var req = URLRequest(url: URL(string: "\(ttWeb)/oauth/token")!, timeoutInterval: 15)
    req.httpMethod = "POST"
    let basic = Data("\(id):\(secret)".utf8).base64EncodedString()
    req.setValue("Basic \(basic)", forHTTPHeaderField: "Authorization")
    req.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
    var form = URLComponents()
    form.queryItems = [
        .init(name: "client_id", value: id), .init(name: "client_secret", value: secret),
        .init(name: "code", value: code), .init(name: "grant_type", value: "authorization_code"),
        .init(name: "scope", value: ttScope), .init(name: "redirect_uri", value: ttRedirect),
    ]
    req.httpBody = Data((form.percentEncodedQuery ?? "").utf8)
    URLSession.shared.dataTask(with: req) { data, resp, _ in
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        let obj = data.flatMap { try? JSONSerialization.jsonObject(with: $0) as? [String: Any] }
        DispatchQueue.main.async {
            guard code == 200, let token = obj?["access_token"] as? String else {
                let body = data.map { String(decoding: $0, as: UTF8.self) } ?? ""
                return done("Token exchange failed (\(code)) \(body.prefix(200))")
            }
            ttSaveToken(token, expiresIn: (obj?["expires_in"] as? Double) ?? 180 * 86400)
            log("TickTick connected")
            done(nil)
            ttSync()
        }
    }.resume()
}

// MARK: - Sync

func ttSync() {
    guard ttToken != nil, !ttSyncing else { return }
    ttSyncing = true
    ttRequest("GET", "/project") { code, obj in
        guard code == 200, let projects = obj as? [[String: Any]] else {
            ttSyncing = false
            if code != 401 { log("TickTick projects failed: \(code)") }
            return
        }
        let open = projects.filter { ($0["closed"] as? Bool) != true }
        let ids = ["inbox"] + open.compactMap { $0["id"] as? String }
        var results: [String: [[String: Any]]] = [:]
        var inboxId = "inbox"
        let group = DispatchGroup()
        for id in ids {
            group.enter()
            ttRequest("GET", "/project/\(id)/data") { code, obj in
                if code == 200, let d = obj as? [String: Any] {
                    let tasks = d["tasks"] as? [[String: Any]] ?? []
                    var key = id
                    if id == "inbox" {
                        // The inbox has a real id like "inbox123"; tasks reference that id.
                        inboxId = ((d["project"] as? [String: Any])?["id"] as? String)
                            ?? (tasks.first?["projectId"] as? String) ?? "inbox"
                        key = inboxId
                    }
                    results[key] = tasks
                }
                group.leave()
            }
        }
        group.notify(queue: .main) {
            ttSyncing = false
            ttLists = [["id": inboxId, "name": "Inbox", "color": ""]] + open.map {
                ["id": $0["id"] ?? "", "name": $0["name"] ?? "", "color": $0["color"] ?? ""]
            }
            // Keep cached tasks for any list whose fetch failed this round.
            var tasks = ttTasks.filter { results[$0.value["projectId"] as? String ?? ""] == nil }
            for (pid, list) in results {
                for var t in list where (t["status"] as? Int ?? 0) == 0 {
                    if t["projectId"] == nil { t["projectId"] = pid }
                    if let id = t["id"] as? String { tasks[id] = t }
                }
            }
            ttTasks = tasks
            ttPublish()
        }
    }
}

func ttSyncSoon() {
    DispatchQueue.main.asyncAfter(deadline: .now() + 2) { ttSync() }
}

func ttSlim(_ t: [String: Any]) -> [String: Any] {
    var o: [String: Any] = [
        "id": t["id"] ?? "", "projectId": t["projectId"] ?? "", "title": t["title"] ?? "",
        "priority": t["priority"] ?? 0, "allDay": t["isAllDay"] ?? true,
    ]
    if let due = ttParse(t["dueDate"]) { o["due"] = Int64(due.timeIntervalSince1970 * 1000) }
    return o
}

func ttPayload() -> [String: Any] {
    [
        "configured": ttConfig() != nil,
        "connected": ttToken != nil,
        "lists": ttLists,
        "tasks": ttTasks.values.map(ttSlim),
    ]
}

/// Broadcast only when something changed.
func ttPublish() {
    let p = ttPayload()
    let data = json(p)
    guard data != ttLastPayload else { return }
    ttLastPayload = data
    broadcast("tasks", p)
}

// MARK: - Mutations (optimistic: update cache + phone first, then TickTick, then resync)

func ttComplete(_ id: String, done: @escaping (String?) -> Void) {
    guard let t = ttTasks[id], let pid = t["projectId"] as? String else { return done("Task not found") }
    ttTasks[id] = nil
    ttPublish()
    ttRequest("POST", "/project/\(pid)/task/\(id)/complete") { code, _ in
        if code != 200 { ttTasks[id] = t; ttPublish() }
        done(code == 200 ? nil : "TickTick error \(code)")
        ttSyncSoon()
    }
}

func ttDelete(_ id: String, done: @escaping (String?) -> Void) {
    guard let t = ttTasks[id], let pid = t["projectId"] as? String else { return done("Task not found") }
    ttTasks[id] = nil
    ttPublish()
    ttRequest("DELETE", "/project/\(pid)/task/\(id)") { code, _ in
        if !(200..<300).contains(code) { ttTasks[id] = t; ttPublish() }
        done((200..<300).contains(code) ? nil : "TickTick error \(code)")
        ttSyncSoon()
    }
}

func ttAdd(title: String, projectId: String?, due: String, done: @escaping (String?) -> Void) {
    var body: [String: Any] = ["title": title, "timeZone": TimeZone.current.identifier]
    if let projectId, !projectId.isEmpty, !projectId.hasPrefix("inbox") { body["projectId"] = projectId }
    if let day = ttTargetDay(due) {
        let s = ttDateOut.string(from: day)
        body["dueDate"] = s
        body["startDate"] = s
        body["isAllDay"] = true
    }
    ttRequest("POST", "/task", body) { code, obj in
        if code == 200, var t = obj as? [String: Any], let id = t["id"] as? String {
            if t["projectId"] == nil { t["projectId"] = projectId ?? "" }
            ttTasks[id] = t
            ttPublish()
            done(nil)
        } else {
            done("TickTick error \(code)")
        }
        ttSyncSoon()
    }
}

func ttReschedule(_ id: String, to: String, done: @escaping (String?) -> Void) {
    guard let t = ttTasks[id], let day = ttTargetDay(to) else { return done("Task not found") }
    let allDay = t["isAllDay"] as? Bool ?? true
    var when = day
    // Timed tasks keep their time of day.
    if !allDay, let old = ttParse(t["dueDate"]) {
        when = day.addingTimeInterval(old.timeIntervalSince(Calendar.current.startOfDay(for: old)))
    }
    let s = ttDateOut.string(from: when)
    let body: [String: Any] = [
        "id": id, "projectId": t["projectId"] ?? "", "title": t["title"] ?? "",
        "dueDate": s, "startDate": s, "isAllDay": allDay, "timeZone": TimeZone.current.identifier,
    ]
    var updated = t
    updated["dueDate"] = s
    ttTasks[id] = updated
    ttPublish()
    ttRequest("POST", "/task/\(id)", body) { code, _ in
        if code != 200 { ttTasks[id] = t; ttPublish() }
        done(code == 200 ? nil : "TickTick error \(code)")
        ttSyncSoon()
    }
}

/// Opens the TickTick app on this exact task (deep link the Mac app handles).
func ttOpen(_ id: String, done: @escaping (String?) -> Void) {
    guard let t = ttTasks[id], let pid = t["projectId"] as? String else { return done("Task not found") }
    done(runProcess("/usr/bin/open", ["ticktick://\(ttHost)/webapp/#p/\(pid)/tasks/\(id)"]))
}
