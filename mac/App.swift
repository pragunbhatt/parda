import SwiftUI
import UniformTypeIdentifiers

@main struct PardaMain {
    static func main() {
        let a = CommandLine.arguments
        if a.count == 4, a[1] == "--print-helper" {
            print(KeepAwake.helper(flag: a[2], pid: Int32(a[3]) ?? 0))
            return
        }  // used by tests
        PardaApp.main()
    }
}

final class AppDelegate: NSObject, NSApplicationDelegate {
    static let folder: URL = {
        let base =
            ProcessInfo.processInfo.environment["PARDA_APP_DATA"].map { URL(fileURLWithPath: $0) }
            ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("Parda")
        try? FileManager.default.createDirectory(at: base, withIntermediateDirectories: true)
        return base
    }()
    @MainActor static let library = Library(folder: folder)
    @MainActor static let awake = KeepAwake(folder: folder)
    /// Closing the window keeps the movie playing.
    func applicationShouldTerminateAfterLastWindowClosed(_ s: NSApplication) -> Bool { false }

    /// Finder: Open With > Parda.
    func application(_ app: NSApplication, open urls: [URL]) { Task { @MainActor in await Self.library.add(urls) } }


    func applicationWillTerminate(_ n: Notification) {
        MainActor.assumeIsolated {
            Self.awake.turnOff()
            Self.library.stop()
        }
    }
}

struct PardaApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) var delegate
    @AppStorage("looks") private var looks = true

    var body: some Scene {
        Window("Parda", id: "main") {
            ContentView(library: AppDelegate.library, awake: AppDelegate.awake)
        }
        .defaultSize(width: 900, height: 640)
        .commands {
            CommandGroup(after: .appInfo) { Toggle("Tell Me About New Versions", isOn: $looks) }
            CommandGroup(replacing: .help) {
                Link("Using Parda", destination: Page.guide("guide"))
                Link("When Something Doesn’t Work", destination: Page.guide("troubleshooting"))
                Divider()
                Link("Star Parda on GitHub", destination: Page.home)
            }
        }
    }
}

/// What you're looking at: every movie, or one group.
enum Place: Hashable { case all, group(String) }

struct ContentView: View {
    @ObservedObject var library: Library
    @ObservedObject var awake: KeepAwake
    @State private var place = Place.all
    @State private var picked = Set<String>()
    @State private var editing: GroupEdit?
    @State private var deleting: MovieGroup?
    @State private var leaving = [String]()  // several movies about to be removed
    @State private var dropping = false
    @State private var switching = false
    @AppStorage("looks") private var looks = true
    @AppStorage("newest") private var newest = ""  // the newest version there is
    @AppStorage("aside") private var aside = ""  // the version you said "Not Now" to
    @AppStorage("starred") private var starred = false
    @Environment(\.openURL) private var openURL

    var all: [Movie] { library.status?.movies ?? [] }
    var groups: [MovieGroup] { library.status?.groups ?? [] }

    var group: MovieGroup? {
        if case .group(let id) = place { return groups.first { $0.id == id } }
        return nil
    }

    var movies: [Movie] {
        guard let group else { return all }
        let known = Dictionary(uniqueKeysWithValues: all.map { ($0.id, $0) })
        return group.movies.compactMap { known[$0] }  // in the group's own order
    }

    var body: some View {
        NavigationSplitView {
            sidebar.navigationSplitViewColumnWidth(min: 180, ideal: 210, max: 300)
        } detail: {
            VStack(spacing: 0) {
                awakeBar
                Divider()
                if let p = library.problem {
                    notice(p, "exclamationmark.triangle") {
                        if library.status == nil {
                            Button("Restart") { library.start() }
                        } else {
                            Button("OK") { library.problem = nil }
                        }
                    }
                }
                if awake.leftOn {
                    notice("Sleep is still switched off on this Mac.", "moon.zzz") {
                        Button("Turn sleep back on") { Task { await awake.fixLeftOn() } }
                    }
                }
                ForEach(library.status?.asks ?? []) { a in
                    notice("\(a.name) wants to play movies from this Mac. Allow it if the TV shows \(a.code).", "tv") {
                        Button("Don’t Allow") { Task { await library.answer(a, allow: false) } }
                        Button("Allow") { Task { await library.answer(a, allow: true) } }
                            .buttonStyle(.borderedProminent)
                    }
                }
                if looks, newest != aside, Updates.isNewer(newest) {
                    notice("Parda \(newest) is out, for the Mac and the TV.", "arrow.down.circle", .blue) {
                        Button("Not Now") { aside = newest }
                        Button("See What’s New") { openURL(Page.newest) }
                    }
                }
                if library.status == nil {
                    Color.clear
                } else if !movies.isEmpty {
                    list
                } else if let group {
                    emptyGroup(group)
                } else {
                    empty
                }
                Divider()
                footer
            }
            // Without this, macOS measures the wrapped text far too tall.
            .frame(minWidth: 540, maxWidth: .infinity, minHeight: 400, maxHeight: .infinity)
            .overlay {
                if dropping { RoundedRectangle(cornerRadius: 10).stroke(Color.accentColor, lineWidth: 3).padding(4) }
            }
            .dropDestination(for: URL.self) { urls, _ in
                Task { await library.add(urls, to: group?.id) }
                return true
            } isTargeted: {
                dropping = $0
            }
            .navigationTitle(group?.name ?? "All Movies")
            .toolbar {
                if library.adding > 0 { ProgressView().controlSize(.small) }
                if let group {
                    Button {
                        edit(group)
                    } label: {
                        Label("Edit Group", systemImage: "checklist")
                    }.labelStyle(.titleAndIcon)
                }
                Button {
                    pick()
                } label: {
                    Label("Add Movies", systemImage: "plus")
                }.labelStyle(.titleAndIcon).keyboardShortcut("o").disabled(library.status == nil)
            }
        }
        .sheet(item: $editing) { GroupSheet(library: library, edit: $0) { go(.group($0)) } }
        .asksBeforeDeleting($deleting, in: library)
        .confirmationDialog(
            "Remove \(leaving.count) movies from Parda?",
            isPresented: Binding(get: { !leaving.isEmpty }, set: { if !$0 { leaving = [] } })
        ) {
            Button("Remove", role: .destructive) {
                let ids = leaving
                Task { await library.remove(ids) }
            }
        } message: {
            Text("The files stay where they are on this Mac.")
        }
        .onChange(of: groups.map(\.id)) { _, ids in if case .group(let id) = place, !ids.contains(id) { go(.all) } }
        .task { await Updates.keepLooking() }
    }

    // MARK: Groups

    var sidebar: some View {
        List(selection: Binding<Place?>(get: { place }, set: { if let p = $0 { go(p) } })) {
            Label("All Movies", systemImage: "film.stack").badge(all.count).tag(Place.all)
            Section("Groups") {
                ForEach(groups) { g in
                    Label(g.name, systemImage: "rectangle.stack").badge(g.movies.count).tag(Place.group(g.id))
                        .dropDestination(for: Dropped.self) { items, _ in drop(items, on: g) }
                        .contextMenu {
                            Button("Edit Group…") { edit(g) }
                            Divider()
                            Button("Move Up") { move(g, by: -1) }.disabled(g.id == groups.first?.id)
                            Button("Move Down") { move(g, by: 1) }.disabled(g.id == groups.last?.id)
                            Divider()
                            Button("Delete Group…", role: .destructive) { deleting = g }
                        }
                }
                .onMove { from, to in
                    guard let f = from.first else { return }
                    save(groups[f].id, at: to > f ? to - 1 : to)
                }
                if library.status != nil && groups.isEmpty {
                    Text("Keep movies together, like Comedy or Family. Each group gets its own row on the TV.")
                        .font(.callout)
                        .foregroundStyle(.secondary)
                        .lineLimit(nil)
                        .fixedSize(horizontal: false, vertical: true)
                        .padding(.vertical, 4)
                }
            }
        }
        .safeAreaInset(edge: .bottom, spacing: 0) {
            Button {
                edit(nil)
            } label: {
                Label("New Group", systemImage: "plus")
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.borderless).keyboardShortcut("n").disabled(library.status == nil).padding(.horizontal, 16)
            .padding(.vertical, 12)
        }
    }

    func emptyGroup(_ g: MovieGroup) -> some View {
        VStack(spacing: 12) {
            Image(systemName: "rectangle.stack").font(.system(size: 40)).foregroundStyle(.secondary)
            Text("\(g.name) is empty").font(.title2.weight(.semibold))
            Text("Choose which of your movies belong here. The TV shows \(g.name) once it has one.")
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
            Button("Edit Group") { edit(g) }.controlSize(.large).buttonStyle(.borderedProminent)
        }.padding(24).frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    func go(_ p: Place) {
        if p != place { picked = [] }
        place = p
    }

    func edit(_ g: MovieGroup?, with ids: Set<String> = []) {
        editing = GroupEdit(group: g, movies: Set(g?.movies ?? []).union(ids))
    }

    func save(_ id: String, add: [String] = [], remove: [String] = [], order: [String]? = nil, at: Int? = nil) {
        Task { try? await library.saveGroup(id, add: add, remove: remove, order: order, at: at) }
    }

    func move(_ g: MovieGroup, by n: Int) { if let i = groups.firstIndex(of: g) { save(g.id, at: i + n) } }

    /// Movies dropped on a group join it. Dropped between two of its rows, they move there.
    @discardableResult func drop(_ items: [Dropped], on g: MovieGroup, at row: Int? = nil) -> Bool {
        var ids = [String]()
        var files = [URL]()
        for i in items {
            switch i {
            case .movies(let m): ids += m
            case .file(let u): files.append(u)
            }
        }
        if let row, !ids.isEmpty {
            let shown = movies.map(\.id)
            save(
                g.id,
                order: shown.prefix(row).filter { !ids.contains($0) } + ids
                    + shown.dropFirst(row).filter { !ids.contains($0) })
        } else if !ids.isEmpty {
            save(g.id, add: ids)
        }
        if !files.isEmpty { Task { await library.add(files, to: g.id) } }
        return !items.isEmpty
    }

    /// What you can do with one movie, or with all the movies you've selected.
    @ViewBuilder func actions(_ ids: [String]) -> some View {
        Menu("Groups") {
            ForEach(groups) { g in
                Toggle(
                    g.name,
                    isOn: Binding(
                        get: { ids.allSatisfy(g.movies.contains) },
                        set: { $0 ? save(g.id, add: ids) : save(g.id, remove: ids) }))
            }
            if !groups.isEmpty { Divider() }
            Button("New Group…") { edit(nil, with: Set(ids)) }
        }
        if ids.count == 1, let m = all.first(where: { $0.id == ids[0] }) {
            Button("Use Another Picture") { Task { await library.newPicture(m) } }
            Button("Copy Link for VLC") {
                if let l = library.link(m) {
                    NSPasteboard.general.clearContents()
                    NSPasteboard.general.setString(l, forType: .string)
                }
            }
        }
        Divider()
        if let group {
            Button("Remove from \(group.name)") { save(group.id, remove: ids) }
            Divider()
        }
        Button(ids.count == 1 ? "Remove from Parda" : "Remove \(ids.count) Movies from Parda…") {
            if ids.count == 1 { Task { await library.remove(ids) } } else { leaving = ids }
        }
    }

    // MARK: The rest of the window

    var awakeBar: some View {
        HStack(spacing: 12) {
            Image(systemName: awake.mode == .off ? "moon" : "sun.max.fill")
                .font(.title2)
                .foregroundStyle(awake.mode == .off ? Color.secondary : .orange)
                .frame(width: 30)
            VStack(alignment: .leading, spacing: 2) {
                Text("Keep Mac awake").font(.headline)
                Text(awakeText).font(.callout).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            }
            Spacer()
            Toggle(
                "Keep Mac awake",
                isOn: Binding(
                    get: { awake.mode != .off },
                    set: { on in
                        if on {
                            switching = true
                            Task {
                                await awake.turnOn()
                                switching = false
                            }
                        } else {
                            awake.turnOff()
                        }
                    })
            ).labelsHidden().toggleStyle(.switch).controlSize(.large).disabled(switching)
        }.padding(16)
    }

    var awakeText: String {
        if let n = awake.note { return n }
        switch awake.mode {
        case .off: return "Off. The Mac will sleep as usual and stop the movie."
        case .lidOpenOnly: return switching ? "Waiting for your Mac password…" : "On while the lid is open."
        case .full: return "On, even with the lid closed. Keep it on a table, not in a bag."
        }
    }

    func notice<B: View>(
        _ text: String, _ icon: String, _ tint: Color = .orange, @ViewBuilder button: () -> B
    ) -> some View {
        HStack(alignment: .firstTextBaseline) {
            Image(systemName: icon)
            Text(text).textSelection(.enabled)
            Spacer()
            button()
        }
        .padding(.horizontal, 16).padding(.vertical, 10).background(tint.opacity(0.14))
    }

    var empty: some View {
        VStack(spacing: 12) {
            Image(systemName: "film").font(.system(size: 40)).foregroundStyle(.secondary)
            Text("Add your first movie").font(.title2.weight(.semibold))
            Text("Choose a movie, or drag it here. The file stays where it is.").foregroundStyle(.secondary)
            Button("Choose Movies…") { pick() }
                .controlSize(.large)
                .buttonStyle(.borderedProminent)
                .disabled(library.status == nil)
        }.frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    var list: some View {
        List(selection: $picked) {
            let rows = ForEach(movies) { m in
                row(m).tag(m.id).draggable(Dragged(ids: picked.contains(m.id) ? inOrder(picked) : [m.id])) {
                    Poster(library: library, movie: m, width: 128)
                }
            }
            // Inside a group the order is yours.
            // (The list's own .onMove would keep a dragged movie from reaching another group.)
            if let group { rows.dropDestination(for: Dropped.self) { drop($0, on: group, at: $1) } } else { rows }
        }
        .contextMenu(forSelectionType: String.self) { ids in if !ids.isEmpty { actions(inOrder(ids)) } }
    }

    func inOrder(_ ids: Set<String>) -> [String] { movies.map(\.id).filter(ids.contains) }

    func row(_ m: Movie) -> some View {
        HStack(spacing: 14) {
            Poster(library: library, movie: m, width: 128)
            VStack(alignment: .leading, spacing: 3) {
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    Text(m.title).font(.headline)
                    if let y = m.year { Text(String(y)).foregroundStyle(.secondary) }
                }
                Text(facts(m)).font(.callout).foregroundStyle(.secondary)
                if !m.available {
                    Text("File not found. Was it moved, or is its drive unplugged?")
                        .font(.callout)
                        .foregroundStyle(.red)
                } else if library.status?.watching.contains(where: { $0.id == m.id }) == true {
                    Label("Playing now", systemImage: "play.fill").font(.callout).foregroundStyle(.green)
                } else {
                    Text(tracks(m)).font(.callout).foregroundStyle(.secondary).lineLimit(1)
                }
            }
            Spacer()
            Menu {
                actions([m.id])
            } label: {
                Image(systemName: "ellipsis.circle")
            }
            .menuStyle(.borderlessButton).menuIndicator(.hidden).fixedSize().accessibilityLabel("More for \(m.title)")
        }.padding(.vertical, 6)
    }

    func facts(_ m: Movie) -> String {
        let t = Int(m.duration) / 60
        return [
            m.video.quality, m.video.hdr, t >= 60 ? "\(t / 60) h \(t % 60) min" : "\(t) min",
            ByteCountFormatter.string(fromByteCount: m.size, countStyle: .file),
        ].compactMap { $0 }.joined(separator: "  ·  ")
    }

    func tracks(_ m: Movie) -> String {
        var seen = Set<String>()
        let langs = m.audio.compactMap { $0.language }.filter { $0 != "und" }.map {
            Locale(identifier: "en").localizedString(forLanguageCode: $0) ?? $0
        }.filter { seen.insert($0).inserted }
        let a = langs.isEmpty ? "\(m.audio.count) audio" : langs.joined(separator: ", ")
        return m.subtitles.isEmpty ? a : a + "  ·  Subtitles"
    }

    var footer: some View {
        HStack(spacing: 8) {
            Circle().fill(library.status == nil ? Color.orange : .green).frame(width: 8, height: 8)
            if let s = library.status {
                Text(s.address == nil ? "Connect to Wi-Fi so the TV can find this Mac" : "Ready on your Wi-Fi")
            } else {
                Text(library.problem == nil ? "Starting…" : "Not running")
            }
            Spacer()
            if library.adding > 0 { Text("Reading movie…") }
            // It makes way once you've used it. The Help menu keeps it.
            if !starred, !all.isEmpty {
                Button {
                    openURL(Page.home)
                    starred = true
                } label: {
                    Label("Star on GitHub", systemImage: "star")
                }
                .buttonStyle(.borderless).padding(.trailing, 10)
                .help("If you like Parda, a star helps other people find it")
            }
            if let d = library.status?.devices, !d.isEmpty {
                Menu(d.count == 1 ? d[0].name : "\(d.count) TVs") {
                    ForEach(d) { x in Button("Remove \(x.name)") { Task { await library.forget(x) } } }
                }
                .menuStyle(.borderlessButton).fixedSize()
            }
        }.font(.callout).foregroundStyle(.secondary).padding(.horizontal, 16).padding(.vertical, 10)
    }

    func pick() {
        let p = NSOpenPanel()
        p.allowsMultipleSelection = true
        p.canChooseDirectories = true
        p.prompt = "Add"
        p.message =
            group.map { "Choose movies for \($0.name), or a folder of movies" }
            ?? "Choose movies, or a folder of movies"
        p.allowedContentTypes =
            [.movie, .folder] + ["mkv", "webm", "m2ts", "ts", "avi"].compactMap { UTType(filenameExtension: $0) }
        if p.runModal() == .OK {
            let u = p.urls
            let g = group?.id
            Task { await library.add(u, to: g) }
        }
    }
}
