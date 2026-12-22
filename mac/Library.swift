import Foundation
import AppKit

struct Track: Decodable, Equatable {
    let codec: String
    let language: String?
    let title: String?
}

struct VideoInfo: Decodable, Equatable {
    let codec: String
    let quality: String
    let hdr: String?
}

struct Movie: Decodable, Identifiable, Equatable {
    let id: String, title: String, year: Int?, size: Int64, duration: Double
    let video: VideoInfo, audio: [Track], subtitles: [Track], available: Bool
}

/// Movies you keep together, such as Comedy. The TV shows each group as a row.
struct MovieGroup: Decodable, Identifiable, Equatable {
    let id: String
    let name: String
    let movies: [String]
}

struct Watcher: Decodable, Equatable {
    let device: String
    let id: String
}

struct Ask: Decodable, Identifiable, Equatable {
    let id: String
    let name: String
    let code: String
}

struct Device: Decodable, Identifiable, Equatable {
    let id: String
    let name: String
}

struct Status: Decodable, Equatable {
    let asks: [Ask]
    let devices: [Device]
    let key: String
    let address: String?
    let port: Int
    let movies: [Movie]
    let groups: [MovieGroup]
    let watching: [Watcher]
}

struct AddResult: Decodable {
    struct Failed: Decodable {
        let name: String
        let reason: String
    }

    let added: [String]
    let failed: [Failed]
}

/// The server said no, and why.
struct Refused: LocalizedError { let errorDescription: String? }

/// Starts the movie server and talks to it.
@MainActor final class Library: ObservableObject {
    @Published var status: Status?
    @Published var adding = 0
    @Published var problem: String?
    let folder: URL
    private let control = UUID().uuidString + UUID().uuidString
    private var server: Process?
    private var keepOpen: Pipe?
    private var port: Int?
    private var bonjour: NetService?
    private var timer: Timer?
    private var stopping = false

    init(folder: URL) {
        self.folder = folder
        start()
        timer = Timer.scheduledTimer(withTimeInterval: 3, repeats: true) { [weak self] _ in
            Task { @MainActor in await self?.refresh() }
        }
    }

    func start() {
        problem = nil
        Task {
            if await closeOthers() {
                launch()
            } else {
                problem = "Another copy of Parda is still open. Quit it, then choose Restart."
            }
        }
    }

    /// Two copies must never share one library. If another is open, such as the version you just replaced,
    /// it closes and this one carries on.
    private func closeOthers() async -> Bool {
        var ids = [Bundle.main.bundleIdentifier ?? ""]
        // What Parda was called before 0.3.
        if ProcessInfo.processInfo.environment["PARDA_APP_DATA"] == nil { ids.append("local.parda.mac") }
        let others = ids.flatMap(NSRunningApplication.runningApplications(withBundleIdentifier:)).filter {
            $0 != .current
        }
        if others.isEmpty { return true }
        others.forEach { $0.terminate() }
        for _ in 0..<60 where others.contains(where: { !$0.isTerminated }) {
            try? await Task.sleep(for: .milliseconds(100))
        }
        try? await Task.sleep(for: .milliseconds(700))  // its movie server needs a moment to let go
        return others.allSatisfy(\.isTerminated)
    }

    private func launch() {
        let env = ProcessInfo.processInfo.environment
        // Node and ffmpeg travel inside the app, so nothing else has to be installed.
        let tools = Bundle.main.bundleURL.appendingPathComponent("Contents/Helpers")
        let tool = { (n: String) in tools.appendingPathComponent(n).path }
        guard ["node", "ffmpeg", "ffprobe"].allSatisfy({ FileManager.default.isExecutableFile(atPath: tool($0)) }),
            let script = Bundle.main.path(forResource: "server", ofType: "mjs")
        else {
            problem = "This copy of Parda is incomplete. Download it again."
            return
        }
        let p = Process()
        let out = Pipe()
        let input = Pipe()
        p.executableURL = URL(fileURLWithPath: tool("node"))
        p.arguments = [script]
        p.environment = env.merging([
            "PATH": "/usr/bin:/bin", "PARDA_FFMPEG": tool("ffmpeg"), "PARDA_FFPROBE": tool("ffprobe"),
            "PARDA_DATA": folder.path,
            "PARDA_CONTROL": control, "PARDA_NAME": Host.current().localizedName ?? "Mac", "PARDA_CHILD": "1",
        ]) { $1 }
        let logFile = folder.appendingPathComponent("server.log")
        FileManager.default.createFile(atPath: logFile.path, contents: nil)
        p.standardError = try? FileHandle(forWritingTo: logFile)
        p.standardOutput = out
        p.standardInput = input
        out.fileHandleForReading.readabilityHandler = { [weak self] h in
            let d = h.availableData
            if d.isEmpty {
                h.readabilityHandler = nil
                return
            }
            guard let j = try? JSONSerialization.jsonObject(with: d) as? [String: Any], let n = j["port"] as? Int else {
                return
            }
            Task { @MainActor in self?.ready(n) }
        }
        p.terminationHandler = { [weak self] _ in
            Task { @MainActor in
                guard let self, !self.stopping else { return }
                self.port = nil
                self.status = nil
                self.bonjour?.stop()
                self.problem = "The movie server stopped."
            }
        }
        do {
            try p.run()
            server = p
            keepOpen = input
        } catch { problem = "The movie server couldn't start." }
    }

    private func ready(_ n: Int) {
        port = n
        // Announce ourselves so the TV app can find this Mac without typing an address.
        bonjour = NetService(
            domain: "local.", type: "_parda._tcp.", name: Host.current().localizedName ?? "Mac", port: Int32(n))
        bonjour?.publish()
        Task { await refresh() }
    }

    func stop() {
        stopping = true
        bonjour?.stop()
        try? keepOpen?.fileHandleForWriting.close()
        server?.terminate()
    }

    private func call(_ method: String, _ path: String, body: Data? = nil) async throws -> Data {
        guard let port else { throw URLError(.cannotConnectToHost) }
        var r = URLRequest(url: URL(string: "http://127.0.0.1:\(port)/control/\(path)")!)
        r.httpMethod = method
        r.httpBody = body
        r.timeoutInterval = 600
        r.setValue(control, forHTTPHeaderField: "x-parda-control")
        let (d, resp) = try await URLSession.shared.data(for: r)
        guard (resp as? HTTPURLResponse)?.statusCode == 200 else {
            throw Refused(errorDescription: (try? JSONDecoder().decode([String: String].self, from: d))?["error"])
        }
        return d
    }

    func refresh() async {
        guard port != nil, let d = try? await call("GET", "status"),
            let new = try? JSONDecoder().decode(Status.self, from: d)
        else { return }
        let before = Set(status?.asks.map(\.id) ?? [])
        if new != status { status = new }  // redraw only when something changed, so menus and drags aren't disturbed
        if new.asks.contains(where: { !before.contains($0.id) }) { NSApp.requestUserAttention(.criticalRequest) }
    }

    /// Adds files to the library, and to a group if one is given.
    func add(_ urls: [URL], to group: String? = nil) async {
        guard !urls.isEmpty else { return }
        adding += 1
        defer { adding -= 1 }
        for _ in 0..<50 where port == nil { try? await Task.sleep(for: .milliseconds(200)) }
        do {
            var ask: [String: Any] = ["paths": urls.map(\.path)]
            ask["group"] = group
            let body = try JSONSerialization.data(withJSONObject: ask)
            let r = try JSONDecoder().decode(AddResult.self, from: try await call("POST", "movies", body: body))
            if !r.failed.isEmpty {
                problem = "Couldn't add " + r.failed.map { "\($0.name): \($0.reason)" }.joined(separator: "\n")
            } else {
                problem = nil
            }
        } catch { problem = "Couldn't add that. Try again." }
        await refresh()
    }

    /// Makes a group (no id) or changes one, and returns its id. Only the difference is sent.
    @discardableResult
    func saveGroup(
        _ id: String? = nil, name: String? = nil, add: [String] = [], remove: [String] = [], order: [String]? = nil,
        at: Int? = nil
    ) async throws -> String {
        var ask: [String: Any] = ["add": add, "remove": remove]
        ask["name"] = name
        ask["order"] = order
        ask["at"] = at
        let d = try await call(
            "POST", id.map { "groups/\($0)" } ?? "groups", body: JSONSerialization.data(withJSONObject: ask))
        await refresh()
        return try JSONDecoder().decode([String: String].self, from: d)["id"] ?? ""
    }

    func deleteGroup(_ g: MovieGroup) async {
        _ = try? await call("DELETE", "groups/\(g.id)")
        await refresh()
    }

    func answer(_ a: Ask, allow: Bool) async {
        let body = try? JSONSerialization.data(withJSONObject: ["id": a.id, "allow": allow])
        _ = try? await call("POST", "answer", body: body)
        await refresh()
    }

    func newPicture(_ m: Movie) async {
        _ = try? await call("POST", "picture/\(m.id)")
        await refresh()
        objectWillChange.send()
    }

    func forget(_ d: Device) async {
        _ = try? await call("DELETE", "devices/\(d.id)")
        await refresh()
    }

    /// Takes movies off the list. The files are never touched.
    func remove(_ ids: [String]) async {
        for i in ids { _ = try? await call("DELETE", "movies/\(i)") }
        await refresh()
    }

    func poster(_ m: Movie) -> NSImage? {
        NSImage(contentsOf: folder.appendingPathComponent("extras/\(m.id)/card.jpg"))
    }

    func link(_ m: Movie) -> String? {
        guard let s = status, let a = s.address else { return nil }
        return "http://\(a):\(s.port)/stream/\(m.id)?key=\(s.key)"
    }
}
