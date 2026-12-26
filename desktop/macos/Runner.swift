// The macOS application: a window around the page that Runner's own server shows.
// The server and its Java are inside the bundle. Closing the window leaves runs going; Quit ends them.
import AppKit
import UserNotifications
import WebKit

func info(_ key: String) -> String { Bundle.main.object(forInfoDictionaryKey: key) as? String ?? "" }
let background = NSColor(red: 0x1a / 255, green: 0x1d / 255, blue: 0x21 / 255, alpha: 1)
let dataFolder = ProcessInfo.processInfo.environment["RUNNER_HOME"].map { URL(fileURLWithPath: $0) }
    ?? FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent(".runner")
let logFile = dataFolder.appendingPathComponent("server.log")

// MARK: - Helpers

/// Runs a program to its end. For short commands only.
func output(_ program: String, _ arguments: [String], limit: TimeInterval = 20) -> (code: Int32, data: Data) {
    let process = Process(), pipe = Pipe()
    process.executableURL = URL(fileURLWithPath: program)
    process.arguments = arguments
    process.standardOutput = pipe
    process.standardError = FileHandle.nullDevice
    process.standardInput = FileHandle.nullDevice
    do { try process.run() } catch { return (-1, Data()) }
    DispatchQueue.global().asyncAfter(deadline: .now() + limit) { if process.isRunning { process.terminate() } }
    let data = pipe.fileHandleForReading.readDataToEndOfFile()
    process.waitUntilExit()
    return (process.terminationStatus, data)
}

/// An application opened from the Finder gets almost no PATH. Commands of a project need the one from the user's terminal.
func terminalEnvironment() -> [String: String] {
    var environment = ProcessInfo.processInfo.environment
    let marker = "__RUNNER_ENVIRONMENT__"
    let shell = environment["SHELL"] ?? "/bin/zsh"
    let text = String(decoding: output(shell, ["-ilc", "printf '%s' \(marker); /usr/bin/env -0"]).data, as: UTF8.self)
    if let start = text.range(of: marker, options: .backwards) {
        for entry in text[start.upperBound...].split(separator: "\0") {
            guard let equals = entry.firstIndex(of: "=") else { continue }
            environment[String(entry[..<equals])] = String(entry[entry.index(after: equals)...])
        }
    } else {
        environment["PATH"] = "/opt/homebrew/bin:/usr/local/bin:\(NSHomeDirectory())/.docker/bin:" + (environment["PATH"] ?? "/usr/bin:/bin")
    }
    for name in ["PWD", "OLDPWD", "SHLVL", "_"] { environment[name] = nil }
    return environment
}

/// `preferred` when it is free, otherwise any free port.
func freePort(preferred: UInt16) -> UInt16 {
    func bound(_ port: UInt16) -> UInt16? {
        let handle = socket(AF_INET, SOCK_STREAM, 0)
        defer { close(handle) }
        // A port that was closed a moment ago counts as free.
        var yes: Int32 = 1
        setsockopt(handle, SOL_SOCKET, SO_REUSEADDR, &yes, socklen_t(MemoryLayout<Int32>.size))
        var address = sockaddr_in()
        address.sin_family = sa_family_t(AF_INET)
        address.sin_port = port.bigEndian
        address.sin_addr.s_addr = inet_addr("127.0.0.1")
        var size = socklen_t(MemoryLayout<sockaddr_in>.size)
        return withUnsafeMutablePointer(to: &address) { pointer in
            pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) { raw in
                bind(handle, raw, size) == 0 && getsockname(handle, raw, &size) == 0
            } ? UInt16(bigEndian: pointer.pointee.sin_port) : nil
        }
    }
    return bound(preferred) ?? bound(0) ?? preferred
}

// MARK: - Server

final class Server {
    private let process = Process()
    private let input = Pipe()
    private(set) var address = URL(string: "http://127.0.0.1:7070")!
    var onEnd: (() -> Void)?
    var isRunning: Bool { process.isRunning }

    func start() throws {
        let port = freePort(preferred: 7070)
        address = URL(string: "http://127.0.0.1:\(port)")!
        let resources = Bundle.main.resourceURL!
        var environment = terminalEnvironment()
        environment["RUNNER_PORT"] = String(port)
        environment["RUNNER_HOME"] = dataFolder.path

        try FileManager.default.createDirectory(at: dataFolder, withIntermediateDirectories: true)
        FileManager.default.createFile(atPath: logFile.path, contents: nil)
        let log = try FileHandle(forWritingTo: logFile)
        process.executableURL = resources.appendingPathComponent("runtime/bin/java")
        process.arguments = ["-Xmx512m", "--enable-native-access=ALL-UNNAMED", "-cp", resources.appendingPathComponent("server/*").path, "dev.runner.MainKt", "--no-open", "--attached"]
        process.environment = environment
        process.currentDirectoryURL = FileManager.default.homeDirectoryForCurrentUser
        process.standardInput = input
        process.standardOutput = log
        process.standardError = log
        process.terminationHandler = { [weak self] _ in DispatchQueue.main.async { self?.onEnd?() } }
        try process.run()
        // Only this application may hold the writing end, or the server would not notice that it has ended.
        _ = fcntl(input.fileHandleForWriting.fileDescriptor, F_SETFD, FD_CLOEXEC)
    }

    /// The server ends the active run, stops its application and then exits.
    func close() { try? input.fileHandleForWriting.close() }

    func ask(_ path: String, query: [URLQueryItem] = [], _ done: @escaping (Data?) -> Void) {
        var request = URLRequest(url: address.appendingPathComponent("api").appending(path: path).appending(queryItems: query))
        request.timeoutInterval = 3
        URLSession.shared.dataTask(with: request) { data, response, _ in
            let good = (response as? HTTPURLResponse)?.statusCode == 200
            DispatchQueue.main.async { done(good ? data : nil) }
        }.resume()
    }

    static var lastLines: String {
        let text = (try? String(contentsOf: logFile, encoding: .utf8)) ?? ""
        return text.split(separator: "\n").filter { !$0.hasPrefix("Picked up ") }.suffix(8).joined(separator: "\n")
    }
}

// MARK: - Updates

/// Compares the commit this application was built from with the branch of the source folder.
enum Updates {
    struct News { let commit: String; let titles: [String] }
    static let source = info("RunnerSource")
    static var script: String { source + "/scripts/update-app.sh" }

    static func look(_ done: @escaping (Result<News?, Error>) -> Void) {
        DispatchQueue.global().async {
            func git(_ arguments: String...) -> String? {
                let result = output("/usr/bin/git", ["-C", source] + arguments, limit: 40)
                return result.code == 0 ? String(decoding: result.data, as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines) : nil
            }
            let answer: Result<News?, Error>
            if git("fetch", "--quiet") == nil {
                answer = .failure(NSError(domain: "Runner", code: 1, userInfo: [NSLocalizedDescriptionKey: "Git could not read the repository in \(source). Check the connection and that the folder is still there."]))
            } else if let tip = git("rev-parse", "@{upstream}") ?? git("rev-parse", "HEAD"), tip != info("RunnerCommit"),
                      let titles = git("log", "--format=%s", "\(info("RunnerCommit"))..\(tip)"), !titles.isEmpty {
                answer = .success(News(commit: tip, titles: titles.components(separatedBy: "\n")))
            } else { answer = .success(nil) }
            DispatchQueue.main.async { done(answer) }
        }
    }
}

// MARK: - Notifications

/// Tells when a run ends, also when the window is closed or another application is in front.
final class RunWatch: NSObject, UNUserNotificationCenterDelegate {
    private let server: Server
    private let isShown: (Int) -> Bool
    private let open: (Int) -> Void
    private var active: Set<Int> = []
    private var newest: Int?
    /// Without it macOS slows down an application that has no visible window.
    private var awake: NSObjectProtocol?

    /// [isShown] says whether the user is looking at this run right now.
    init(_ server: Server, isShown: @escaping (Int) -> Bool, open: @escaping (Int) -> Void) {
        self.server = server; self.isShown = isShown; self.open = open
        super.init()
        UNUserNotificationCenter.current().delegate = self
        look()
    }

    private func look() {
        guard server.isRunning else { return }
        server.ask("runs", query: [URLQueryItem(name: "days", value: "2")]) { [weak self] data in
            guard let self else { return }
            if let runs = data.flatMap({ try? JSONSerialization.jsonObject(with: $0) as? [[String: Any]] }) { self.compare(runs) }
            DispatchQueue.main.asyncAfter(deadline: .now() + 3) { self.look() }
        }
    }

    private func compare(_ runs: [[String: Any]]) {
        let known = runs.compactMap { run in (run["id"] as? Int).map { ($0, run) } }
        let going = Set(known.filter { ["QUEUED", "RUNNING"].contains($0.1["status"] as? String) }.map(\.0))
        // Runs that ended before Runner was opened are not news.
        if let newest {
            for (id, run) in known where !going.contains(id) && (active.contains(id) || id > newest) { tell(id, run) }
        }
        newest = max(newest ?? 0, known.map(\.0).max() ?? 0)
        if active.isEmpty && !going.isEmpty {
            UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) { _, _ in }
            awake = ProcessInfo.processInfo.beginActivity(options: .userInitiatedAllowingIdleSystemSleep, reason: "A run is going")
        } else if going.isEmpty, let awake {
            ProcessInfo.processInfo.endActivity(awake)
            self.awake = nil
        }
        active = going
    }

    private func tell(_ id: Int, _ run: [String: Any]) {
        guard let status = run["status"] as? String, status != "STOPPED", !isShown(id) else { return }
        let content = UNMutableNotificationContent()
        content.title = "Run \(id) " + (status == "PASSED" ? "passed" : status == "FAILED" ? "failed" : "could not finish")
        let counts = run["counts"] as? [String: Int] ?? [:]
        let result = counts.isEmpty ? nil : "\(counts["passed"] ?? 0) of \(counts.values.reduce(0, +)) tests passed."
        content.body = [run["reason"] as? String, result].compactMap { $0 }.joined(separator: " ")
        content.sound = .default
        content.userInfo = ["run": id]
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "run-\(id)", content: content, trigger: nil))
    }

    func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification, withCompletionHandler done: @escaping (UNNotificationPresentationOptions) -> Void) { done([.banner, .sound]) }
    func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse, withCompletionHandler done: @escaping () -> Void) {
        if let id = response.notification.request.content.userInfo["run"] as? Int { DispatchQueue.main.async { self.open(id) } }
        done()
    }
}

// MARK: - Application

final class AppDelegate: NSObject, NSApplicationDelegate, NSWindowDelegate, WKNavigationDelegate, WKUIDelegate, WKDownloadDelegate, WKScriptMessageHandler {
    private let server = Server()
    private var window: NSWindow!
    private var page: WKWebView!
    private var watch: RunWatch?
    private var ready = false
    private var quitting = false
    private var updating: Process?
    private var declined: String?
    private var lastLook = Date.distantPast
    private var saved: [ObjectIdentifier: URL] = [:]
    private var signalSource: DispatchSourceSignal?

    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.appearance = NSAppearance(named: .darkAqua)
        NSApp.mainMenu = makeMenu()
        makeWindow()
        // The update script ends the application this way, and it must close as with Quit.
        signal(SIGTERM, SIG_IGN)
        signalSource = DispatchSource.makeSignalSource(signal: SIGTERM, queue: .main)
        // Not straight from here: while this block runs, nothing else on the main queue does, and closing waits for an answer there.
        signalSource?.setEventHandler { RunLoop.main.perform { NSApp.terminate(nil) } }
        signalSource?.resume()

        server.onEnd = { [weak self] in self?.serverEnded() }
        DispatchQueue.global().async {
            do { try self.server.start(); DispatchQueue.main.async { self.waitForServer(until: Date() + 40) } }
            catch { DispatchQueue.main.async { self.fail("Runner could not start its server.", error.localizedDescription) } }
        }
    }

    private func makeWindow() {
        window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 1280, height: 860), styleMask: [.titled, .closable, .miniaturizable, .resizable], backing: .buffered, defer: false)
        window.title = "Runner"
        window.minSize = NSSize(width: 760, height: 520)
        window.backgroundColor = background
        window.titlebarAppearsTransparent = true
        window.isReleasedWhenClosed = false
        window.delegate = self
        let configuration = WKWebViewConfiguration()
        configuration.preferences.setValue(true, forKey: "developerExtrasEnabled")
        configuration.userContentController.add(self, name: "runner")
        page = WKWebView(frame: .zero, configuration: configuration)
        page.navigationDelegate = self
        page.uiDelegate = self
        page.allowsBackForwardNavigationGestures = true
        page.underPageBackgroundColor = background
        page.setValue(false, forKey: "drawsBackground")
        page.loadHTMLString("<meta name=color-scheme content=dark><body style='background:#1a1d21;color:#a3aab5;font:15px system-ui;display:grid;place-items:center;height:100vh;margin:0'>Starting Runner…", baseURL: nil)
        window.contentView = page
        window.center()
        window.setFrameAutosaveName("Runner")
        window.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
    }

    private func waitForServer(until end: Date) {
        server.ask("projects") { [weak self] answer in
            guard let self, self.server.isRunning else { return }
            if answer != nil {
                self.ready = true
                self.page.load(URLRequest(url: self.server.address))
                self.lookForUpdates(asked: false)
                self.watch = RunWatch(self.server, isShown: { id in
                    let path = self.page.url?.path
                    return NSApp.isActive && self.window.isKeyWindow && (path == "/runs/\(id)" || path == "/current")
                }, open: { id in
                    self.page.load(URLRequest(url: self.server.address.appending(path: "runs/\(id)")))
                    self.window.makeKeyAndOrderFront(nil)
                    NSApp.activate(ignoringOtherApps: true)
                })
            } else if Date() < end {
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.2) { self.waitForServer(until: end) }
            } else { self.fail("Runner's server did not answer.", Server.lastLines) }
        }
    }

    private func serverEnded() {
        if quitting { NSApp.reply(toApplicationShouldTerminate: true) } else { fail("Runner's server stopped.", Server.lastLines) }
    }

    private func fail(_ title: String, _ text: String) {
        quitting = true
        let alert = NSAlert()
        alert.alertStyle = .critical
        alert.messageText = title
        alert.informativeText = text
        alert.addButton(withTitle: "Quit")
        alert.addButton(withTitle: "Show Log")
        if alert.runModal() == .alertSecondButtonReturn { NSWorkspace.shared.open(logFile) }
        exit(1)
    }

    // Closing

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows: Bool) -> Bool { window.makeKeyAndOrderFront(nil); return true }

    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        if quitting { return .terminateLater }
        guard server.isRunning else { return .terminateNow }
        guard ready else { quitting = true; server.close(); return .terminateLater }
        server.ask("runs") { [weak self] data in
            guard let self else { return }
            let runs = data.flatMap { try? JSONSerialization.jsonObject(with: $0) as? [[String: Any]] } ?? []
            if let active = runs.first(where: { $0["status"] as? String == "RUNNING" }) {
                let alert = NSAlert()
                alert.messageText = "Run \(active["id"] ?? "") is still going"
                alert.informativeText = "Quitting ends the tests and stops the application they use. Waiting runs start when you open Runner again."
                alert.addButton(withTitle: "Stop Run and Quit")
                alert.addButton(withTitle: "Cancel")
                if alert.runModal() != .alertFirstButtonReturn { NSApp.reply(toApplicationShouldTerminate: false); return }
            }
            self.quitting = true
            self.window.title = "Runner is closing…"
            self.server.close()
            // The server gives a run 60 seconds to stop.
            DispatchQueue.main.asyncAfter(deadline: .now() + 75) { NSApp.reply(toApplicationShouldTerminate: true) }
        }
        return .terminateLater
    }

    // Updates

    func windowDidBecomeKey(_ notification: Notification) {
        if ready && Date().timeIntervalSince(lastLook) > 1800 { lookForUpdates(asked: false) }
    }
    @objc private func checkForUpdates() { lookForUpdates(asked: true) }

    private func lookForUpdates(asked: Bool) {
        guard updating == nil else { return }
        lastLook = Date()
        Updates.look { [weak self] result in
            guard let self, !self.quitting else { return }
            let alert = NSAlert()
            switch result {
            case .failure(let error):
                guard asked else { return }
                alert.messageText = "Runner could not check for updates"
                alert.informativeText = error.localizedDescription
                alert.beginSheetModal(for: self.window)
            case .success(nil):
                guard asked else { return }
                alert.messageText = "Runner is up to date"
                alert.beginSheetModal(for: self.window)
            case .success(let news?):
                guard asked || self.declined != news.commit else { return }
                alert.messageText = news.titles.count == 1 ? "There is 1 new change" : "There are \(news.titles.count) new changes"
                alert.informativeText = news.titles.prefix(8).map { "• \($0)" }.joined(separator: "\n") + (news.titles.count > 8 ? "\n…" : "")
                    + "\n\nRunner builds the new version from \(Updates.source) and then opens again. This takes about a minute."
                alert.addButton(withTitle: "Update")
                alert.addButton(withTitle: "Later")
                alert.beginSheetModal(for: self.window) { answer in
                    if answer == .alertFirstButtonReturn { self.update() } else { self.declined = news.commit }
                }
            }
        }
    }

    private func update() {
        let log = dataFolder.appendingPathComponent("update.log")
        FileManager.default.createFile(atPath: log.path, contents: nil)
        let process = Process()
        process.executableURL = URL(fileURLWithPath: "/bin/sh")
        process.arguments = [Updates.script, "--app", Bundle.main.bundlePath]
        window.title = "Runner is updating…"
        DispatchQueue.global().async {
            process.environment = terminalEnvironment()
            process.standardInput = FileHandle.nullDevice
            if let handle = try? FileHandle(forWritingTo: log) { process.standardOutput = handle; process.standardError = handle }
            // On success the script ends this application and opens the new one.
            process.terminationHandler = { ended in DispatchQueue.main.async { self.updateEnded(ended.terminationStatus, log) } }
            do { try process.run(); DispatchQueue.main.async { self.updating = process } } catch { DispatchQueue.main.async { self.updateEnded(-1, log) } }
        }
    }

    private func updateEnded(_ code: Int32, _ log: URL) {
        updating = nil
        guard !quitting else { return }
        window.title = "Runner"
        guard code != 0 else { return }
        let alert = NSAlert()
        alert.messageText = "The update did not succeed"
        let text = (try? String(contentsOf: log, encoding: .utf8)) ?? ""
        alert.informativeText = "This version goes on working.\n\n" + text.split(separator: "\n").suffix(6).joined(separator: "\n")
        alert.addButton(withTitle: "OK")
        alert.addButton(withTitle: "Show Log")
        alert.beginSheetModal(for: window) { if $0 == .alertSecondButtonReturn { NSWorkspace.shared.open(log) } }
    }

    // Page

    private func isOwn(_ url: URL?) -> Bool { url?.scheme == "about" || (url?.host == server.address.host && url?.port == server.address.port) }

    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction, decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        if action.shouldPerformDownload { return decisionHandler(.download) }
        if isOwn(action.request.url) { return decisionHandler(.allow) }
        if let url = action.request.url, ["http", "https"].contains(url.scheme) { NSWorkspace.shared.open(url) }
        decisionHandler(.cancel)
    }
    func webView(_ webView: WKWebView, decidePolicyFor response: WKNavigationResponse, decisionHandler: @escaping (WKNavigationResponsePolicy) -> Void) {
        let header = (response.response as? HTTPURLResponse)?.value(forHTTPHeaderField: "Content-Disposition") ?? ""
        decisionHandler(header.hasPrefix("attachment") || !response.canShowMIMEType ? .download : .allow)
    }
    func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration, for action: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
        if let url = action.request.url { NSWorkspace.shared.open(url) }
        return nil
    }
    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) { webView.reload() }

    func webView(_ webView: WKWebView, navigationAction: WKNavigationAction, didBecome download: WKDownload) { download.delegate = self }
    func webView(_ webView: WKWebView, navigationResponse: WKNavigationResponse, didBecome download: WKDownload) { download.delegate = self }
    func download(_ download: WKDownload, decideDestinationUsing response: URLResponse, suggestedFilename: String, completionHandler: @escaping (URL?) -> Void) {
        let panel = NSSavePanel()
        panel.nameFieldStringValue = suggestedFilename
        panel.beginSheetModal(for: window) { answer in
            guard answer == .OK, let url = panel.url else { return completionHandler(nil) }
            // The panel has already asked about replacing.
            try? FileManager.default.removeItem(at: url)
            self.saved[ObjectIdentifier(download)] = url
            completionHandler(url)
        }
    }
    func downloadDidFinish(_ download: WKDownload) {
        if let url = saved.removeValue(forKey: ObjectIdentifier(download)) { NSWorkspace.shared.activateFileViewerSelecting([url]) }
    }

    /// Copying from the page: a report with its formatting, or a picture.
    func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage) {
        guard message.frameInfo.isMainFrame, isOwn(message.frameInfo.request.url), let body = message.body as? [String: Any] else { return }
        if let html = body["copyHtml"] as? String, let text = body["copyText"] as? String {
            NSPasteboard.general.clearContents()
            NSPasteboard.general.setString("<meta charset=utf-8>" + html, forType: .html)
            NSPasteboard.general.setString(text, forType: .string)
            return
        }
        if let text = body["copyText"] as? String {
            NSPasteboard.general.clearContents()
            NSPasteboard.general.setString(text, forType: .string)
            return
        }
        if let addresses = body["copyFiles"] as? [String] { return copyFiles(addresses.compactMap(URL.init(string:)).filter { $0.scheme == "http" && isOwn($0) }) }
        guard let text = body["copyImage"] as? String, let url = URL(string: text), url.scheme == "http", isOwn(url) else { return }
        URLSession.shared.dataTask(with: url) { data, _, _ in
            DispatchQueue.main.async {
                guard let data, let picture = NSImage(data: data) else { NSSound.beep(); return }
                NSPasteboard.general.clearContents()
                NSPasteboard.general.writeObjects([picture])
            }
        }.resume()
    }

    /// The files as Finder would copy them, so that they can be pasted into a ticket or a chat.
    private func copyFiles(_ addresses: [URL]) {
        let folder = FileManager.default.temporaryDirectory.appending(path: "Runner files/\(UUID().uuidString)")
        Task { @MainActor in
            do {
                var files: [URL] = []
                for (n, address) in addresses.enumerated() {
                    let (data, response) = try await URLSession.shared.data(from: address)
                    guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
                    let taken = files.contains { $0.lastPathComponent == address.lastPathComponent }
                    let file = folder.appending(path: (taken ? "\(n + 1)-" : "") + address.lastPathComponent)
                    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
                    try data.write(to: file)
                    files.append(file)
                }
                guard !files.isEmpty else { return NSSound.beep() }
                NSPasteboard.general.clearContents()
                NSPasteboard.general.writeObjects(files as [NSURL])
            } catch { NSSound.beep() }
        }
    }

    // Menu

    @objc private func reload() { page.reload() }
    @objc private func back() { page.goBack() }
    @objc private func forward() { page.goForward() }
    @objc private func openInBrowser() { NSWorkspace.shared.open(page.url ?? server.address) }
    @objc private func openData() { NSWorkspace.shared.open(dataFolder) }
    @objc private func openLog() { NSWorkspace.shared.open(logFile) }
    @objc private func openSource() { NSWorkspace.shared.open(URL(fileURLWithPath: Updates.source)) }
    @objc private func larger() { page.pageZoom = min(page.pageZoom + 0.1, 2) }
    @objc private func smaller() { page.pageZoom = max(page.pageZoom - 0.1, 0.6) }
    @objc private func actualSize() { page.pageZoom = 1 }
    @objc private func go(_ item: NSMenuItem) { page.load(URLRequest(url: server.address.appending(path: item.representedObject as! String))) }
    @objc private func about() {
        NSApp.orderFrontStandardAboutPanel(options: [.applicationVersion: info("CFBundleShortVersionString"), .version: String(info("RunnerCommit").prefix(7)),
            .credits: NSAttributedString(string: "Runs Selenium and Playwright tests\nfrom the branches you choose.", attributes: [.foregroundColor: NSColor.secondaryLabelColor, .font: NSFont.systemFont(ofSize: 11)])])
    }

    private func makeMenu() -> NSMenu {
        func item(_ title: String, _ action: Selector?, _ key: String = "", target: AnyObject? = nil) -> NSMenuItem {
            let item = NSMenuItem(title: title, action: action, keyEquivalent: key); item.target = target; return item
        }
        func page(_ title: String, _ path: String, _ key: String) -> NSMenuItem { let i = item(title, #selector(go(_:)), key, target: self); i.representedObject = path; return i }
        func menu(_ title: String, _ items: [NSMenuItem]) -> NSMenuItem {
            let holder = NSMenuItem(), menu = NSMenu(title: title)
            items.forEach(menu.addItem); holder.submenu = menu; return holder
        }
        let line = NSMenuItem.separator
        let bar = NSMenu()
        bar.addItem(menu("Runner", [
            item("About Runner", #selector(about), target: self), item("Check for Updates…", #selector(checkForUpdates), target: self), line(),
            item("Show Data Folder", #selector(openData), target: self), item("Show Source Folder", #selector(openSource), target: self), item("Show Server Log", #selector(openLog), target: self), line(),
            item("Hide Runner", #selector(NSApplication.hide(_:)), "h"), item("Quit Runner", #selector(NSApplication.terminate(_:)), "q"),
        ]))
        bar.addItem(menu("Edit", [
            item("Undo", Selector(("undo:")), "z"), item("Redo", Selector(("redo:")), "Z"), line(), item("Cut", #selector(NSText.cut(_:)), "x"),
            item("Copy", #selector(NSText.copy(_:)), "c"), item("Paste", #selector(NSText.paste(_:)), "v"), item("Select All", #selector(NSText.selectAll(_:)), "a"),
        ]))
        bar.addItem(menu("View", [
            page("New Run", "/", "1"), page("Current Run", "/current", "2"), page("History", "/history", "3"), page("Tests", "/tests", "4"), page("Coverage", "/coverage", "5"), page("Configuration", "/configuration", "6"), line(),
            item("Back", #selector(back), "[", target: self), item("Forward", #selector(forward), "]", target: self), item("Reload", #selector(reload), "r", target: self), line(),
            item("Actual Size", #selector(actualSize), "0", target: self), item("Zoom In", #selector(larger), "+", target: self), item("Zoom Out", #selector(smaller), "-", target: self), line(),
            item("Open in Browser", #selector(openInBrowser), "b", target: self),
        ]))
        let windows = menu("Window", [item("Minimize", #selector(NSWindow.performMiniaturize(_:)), "m"), item("Close", #selector(NSWindow.performClose(_:)), "w"), item("Full Screen", #selector(NSWindow.toggleFullScreen(_:)), "f")])
        windows.submenu!.items.last!.keyEquivalentModifierMask = [.command, .control]
        bar.addItem(windows)
        NSApp.windowsMenu = windows.submenu
        return bar
    }
}

let delegate = AppDelegate()
NSApplication.shared.delegate = delegate
NSApplication.shared.setActivationPolicy(.regular)
NSApplication.shared.run()
