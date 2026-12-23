import Foundation

/// Parda's own pages. They open in the browser.
enum Page {
    static let home = URL(string: "https://github.com/pragunbhatt/parda")!
    static let newest = home.appendingPathComponent("releases/latest")
    static func guide(_ name: String) -> URL { home.appendingPathComponent("blob/main/docs/\(name).md") }
}

/// Finds out whether there is a newer Parda. Once a day it asks GitHub for the number of the newest version.
/// Nothing about this Mac, its movies or its TVs is sent.
enum Updates {
    static let current = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? ""

    static func isNewer(_ v: String) -> Bool { v.compare(current, options: .numeric) == .orderedDescending }

    /// Runs while the window is open. If GitHub can't be reached, it tries again an hour later.
    static func keepLooking() async {
        let store = UserDefaults.standard
        while !Task.isCancelled {
            let last = store.object(forKey: "looked") as? Date ?? .distantPast
            if store.object(forKey: "looks") as? Bool ?? true, abs(last.timeIntervalSinceNow) > 24 * 3600,
                let v = await newest()
            {
                store.set(v, forKey: "newest")
                store.set(Date(), forKey: "looked")
            }
            try? await Task.sleep(for: .seconds(3600))
        }
    }

    private static func newest() async -> String? {
        var ask = URLRequest(url: URL(string: "https://api.github.com/repos/pragunbhatt/parda/releases/latest")!)
        ask.cachePolicy = .reloadIgnoringLocalCacheData
        ask.setValue("Parda", forHTTPHeaderField: "User-Agent")  // otherwise macOS adds its own version here
        ask.setValue("en", forHTTPHeaderField: "Accept-Language")  // and the language this Mac is set to
        guard let (d, r) = try? await URLSession.shared.data(for: ask), (r as? HTTPURLResponse)?.statusCode == 200,
            let tag = (try? JSONSerialization.jsonObject(with: d) as? [String: Any])?["tag_name"] as? String
        else { return nil }
        return tag.hasPrefix("v") ? String(tag.dropFirst()) : tag
    }
}
