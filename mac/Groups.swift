import SwiftUI
import UniformTypeIdentifiers

extension UTType { static let pardaMovies = UTType(exportedAs: "io.github.pragunbhatt.parda.movies") }

/// Movies on their way from the list to a group.
struct Dragged: Codable, Transferable {
    let ids: [String]
    static var transferRepresentation: some TransferRepresentation { CodableRepresentation(contentType: .pardaMovies) }
}

/// What can be dropped on a group: movies from the list, or files from Finder.
enum Dropped: Transferable {
    case movies([String]), file(URL)

    static var transferRepresentation: some TransferRepresentation {
        ProxyRepresentation(importing: { (d: Dragged) in Dropped.movies(d.ids) })
        ProxyRepresentation(importing: { (u: URL) in Dropped.file(u) })
    }
}

/// A group being made or changed.
struct GroupEdit: Identifiable {
    let id = UUID()
    var group: MovieGroup?
    var movies: Set<String>
}

/// One sheet for both: a name, and a tick beside every movie that belongs.
struct GroupSheet: View {
    @ObservedObject var library: Library
    let edit: GroupEdit
    let show: (String) -> Void
    @State private var name: String
    @State private var chosen: Set<String>
    @State private var problem: String?
    @State private var saving = false
    @State private var deleting: MovieGroup?
    @FocusState private var naming: Bool
    @Environment(\.dismiss) private var dismiss

    init(library: Library, edit: GroupEdit, show: @escaping (String) -> Void) {
        self.library = library
        self.edit = edit
        self.show = show
        _name = State(initialValue: edit.group?.name ?? "")
        _chosen = State(initialValue: edit.movies)
    }

    var movies: [Movie] { library.status?.movies ?? [] }
    var cleanName: String { name.trimmingCharacters(in: .whitespacesAndNewlines) }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            VStack(alignment: .leading, spacing: 10) {
                Text(edit.group == nil ? "New Group" : "Edit Group").font(.title2.weight(.semibold))
                TextField("Name", text: $name, prompt: Text("Name, such as Comedy")).textFieldStyle(.roundedBorder)
                    .controlSize(.large).focused($naming)
                if let problem {
                    Text(problem).font(.callout).foregroundStyle(.red)
                } else {
                    Text("Each group gets its own row on the TV. A movie can be in more than one.").font(.callout)
                        .foregroundStyle(.secondary)
                }
            }.padding(20)
            Divider()
            if movies.isEmpty {
                Text("You haven’t added any movies yet. You can fill this group later.").foregroundStyle(.secondary)
                    .multilineTextAlignment(.center).padding(20).frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                ScrollView {
                    LazyVStack(spacing: 0) { ForEach(movies) { tick($0) } }
                        .padding(.horizontal, 12)
                        .padding(.vertical, 6)
                }
            }
            Divider()
            HStack {
                if let g = edit.group { Button("Delete Group…", role: .destructive) { deleting = g } }
                Spacer()
                Button("Cancel", role: .cancel) { dismiss() }.keyboardShortcut(.cancelAction)
                Button(edit.group == nil ? "Create" : "Save") { Task { await save() } }.keyboardShortcut(.defaultAction)
                    .disabled(cleanName.isEmpty || saving)
            }.padding(16)
        }
        .frame(width: 440, height: 520)
        .onAppear { naming = true }
        .onChange(of: name) {
            problem = nil
            if name.count > 40 { name = String(name.prefix(40)) }
        }
        .asksBeforeDeleting($deleting, in: library) { dismiss() }
    }

    func tick(_ m: Movie) -> some View {
        Toggle(
            isOn: Binding(
                get: { chosen.contains(m.id) }, set: { if $0 { chosen.insert(m.id) } else { chosen.remove(m.id) } })
        ) {
            HStack(spacing: 10) {
                Poster(library: library, movie: m, width: 64)
                Text(m.title).lineLimit(1)
                if let y = m.year { Text(String(y)).foregroundStyle(.secondary) }
                Spacer(minLength: 0)
            }.padding(.leading, 6).padding(.vertical, 5).contentShape(Rectangle())
        }.toggleStyle(.checkbox).frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, 8)
    }

    func save() async {
        saving = true
        defer { saving = false }
        let before = Set(edit.group?.movies ?? [])
        let add = movies.map(\.id).filter { chosen.contains($0) && !before.contains($0) }
        do {
            let id = try await library.saveGroup(
                edit.group?.id, name: cleanName, add: add, remove: Array(before.subtracting(chosen)))
            show(id)
            dismiss()
        } catch { problem = (error as? Refused)?.errorDescription ?? "Couldn’t save the group. Try again." }
    }
}

/// A movie's still.
struct Poster: View {
    let library: Library
    let movie: Movie
    let width: CGFloat

    var body: some View {
        Group {
            if let i = library.poster(movie) {
                Image(nsImage: i).resizable().scaledToFill()
            } else {
                Color.secondary.opacity(0.2)
            }
        }
        .frame(width: width, height: width * 9 / 16).clipShape(RoundedRectangle(cornerRadius: width / 21))
        .accessibilityHidden(true)
    }
}

extension View {
    func asksBeforeDeleting(_ group: Binding<MovieGroup?>, in library: Library, then: @escaping () -> Void = {})
        -> some View
    {
        confirmationDialog(
            "Delete the group “\(group.wrappedValue?.name ?? "")”?",
            isPresented: Binding(get: { group.wrappedValue != nil }, set: { if !$0 { group.wrappedValue = nil } }),
            presenting: group.wrappedValue
        ) { g in
            Button("Delete Group", role: .destructive) {
                Task {
                    await library.deleteGroup(g)
                    then()
                }
            }
        } message: { _ in
            Text("Its movies stay in All Movies.")
        }
    }
}
