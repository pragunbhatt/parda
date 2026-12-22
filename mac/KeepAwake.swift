import Foundation
import IOKit.pwr_mgt

/// Keeps the Mac awake in two layers:
///  1. a normal "don't sleep while idle" request, which needs no password (lid open)
///  2. macOS's system-wide sleep switch, which needs the Mac password (lid closed)
/// Layer 2 is run by a small helper that always switches sleep back on when the user turns this
/// off, when the app quits or crashes, or when the battery gets low.
@MainActor final class KeepAwake: ObservableObject {
    enum Mode: Equatable { case off, lidOpenOnly, full }
    @Published private(set) var mode: Mode = .off
    @Published private(set) var note: String?
    @Published private(set) var leftOn = false  // sleep is disabled but not by us (e.g. after a restart)
    private var assertion: IOPMAssertionID = 0
    private var timer: Timer?
    private var changing = false
    private let flag: URL

    init(folder: URL) {
        flag = folder.appendingPathComponent("keep-awake.on")
        try? FileManager.default.removeItem(at: flag)
        timer = Timer.scheduledTimer(withTimeInterval: 4, repeats: true) { [weak self] _ in
            Task { @MainActor in await self?.check() }
        }
        Task {
            try? await Task.sleep(for: .seconds(5))
            await check()
        }
    }

    /// $1 = flag file, $2 = app process id.
    nonisolated static func helper(flag: String, pid: Int32) -> String {
        let f = "'" + flag.replacingOccurrences(of: "'", with: "'\\''") + "'"
        return """
            PATH=/usr/bin:/bin:/usr/sbin:/sbin; export PATH
            /usr/bin/pmset -a disablesleep 1 || exit 1
            (
              trap '/usr/bin/pmset -a disablesleep 0; exit 0' TERM INT HUP
              n=0
              while [ -e \(f) ] && kill -0 \(pid) 2>/dev/null; do
                if [ $((n % 15)) -eq 0 ]; then
                  b=$(/usr/bin/pmset -g batt)
                  case "$b" in *"'Battery Power'"*)
                    p=$(printf '%s' "$b" | sed -n 's/.*[^0-9]\\([0-9][0-9]*\\)%.*/\\1/p' | head -1)
                    [ -n "$p" ] && [ "$p" -le 15 ] && break ;;
                  esac
                fi
                n=$((n + 1)); sleep 2
              done
              /usr/bin/pmset -a disablesleep 0
            ) </dev/null >/dev/null 2>&1 &
            """
    }

    func turnOn() async {
        guard mode == .off, !changing else { return }
        changing = true
        defer { changing = false }
        note = nil
        IOPMAssertionCreateWithName(
            kIOPMAssertionTypePreventUserIdleSystemSleep as CFString,
            IOPMAssertionLevel(kIOPMAssertionLevelOn), "Parda is streaming movies" as CFString, &assertion)
        mode = .lidOpenOnly
        FileManager.default.createFile(atPath: flag.path, contents: nil)
        let ok = await Self.admin(
            Self.helper(flag: flag.path, pid: getpid()),
            why: "Parda needs your Mac password to stay awake with the lid closed.")
        if ok, await Self.sleepDisabled() {
            mode = .full
        } else {
            try? FileManager.default.removeItem(at: flag)
            note = "Password not given, so this only works with the lid open."
        }
    }

    func turnOff() {
        try? FileManager.default.removeItem(at: flag)  // the helper sees this within 2 seconds
        if assertion != 0 {
            IOPMAssertionRelease(assertion)
            assertion = 0
        }
        mode = .off
        note = nil
    }

    func fixLeftOn() async {
        if await Self.admin("/usr/bin/pmset -a disablesleep 0", why: "Parda will turn normal sleep back on.") {
            leftOn = false
        }
    }

    private func check() async {
        guard !changing else { return }
        let disabled = await Self.sleepDisabled()
        guard !changing else { return }
        if mode == .full && !disabled {
            turnOff()
            note = "Turned off because the battery is low. Plug in and switch it on again."
        }
        // Two checks in a row, so the helper's own 2-second switch-off isn't mistaken for a problem.
        let suspicious = mode != .full && disabled
        leftOn = suspicious && seenOnce
        seenOnce = suspicious
    }

    private var seenOnce = false

    private nonisolated static func sleepDisabled() async -> Bool {
        let (_, out) = await exec("/usr/bin/pmset", ["-g"])
        return out.range(of: #"SleepDisabled\s+1"#, options: .regularExpression) != nil
    }

    private nonisolated static func admin(_ script: String, why: String) async -> Bool {
        await exec(
            "/usr/bin/osascript",
            [
                "-e", "on run argv", "-e",
                "do shell script (item 1 of argv) with prompt (item 2 of argv) with administrator privileges", "-e",
                "end run", script, why,
            ]
        ).0 == 0
    }

    private nonisolated static func exec(_ tool: String, _ args: [String]) async -> (Int32, String) {
        await withCheckedContinuation { c in
            DispatchQueue.global().async {
                let p = Process()
                let pipe = Pipe()
                p.executableURL = URL(fileURLWithPath: tool)
                p.arguments = args
                p.standardOutput = pipe
                p.standardError = FileHandle.nullDevice
                do { try p.run() } catch { return c.resume(returning: (-1, "")) }
                let d = pipe.fileHandleForReading.readDataToEndOfFile()
                p.waitUntilExit()
                c.resume(returning: (p.terminationStatus, String(decoding: d, as: UTF8.self)))
            }
        }
    }
}
