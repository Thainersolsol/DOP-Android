// DOP Viewer: shows the phone's DOP desktop in a Mac window, over the USB cable (ADB).
// The phone encodes the desktop as H.264; mouse and keyboard go back over the same connection.
import AppKit
import VideoToolbox

// MARK: - ADB

struct Failure: Error { let text: String }

enum ADB {
    static let path: String? = {
        let home = NSHomeDirectory()
        return ["/opt/homebrew/bin/adb", "/usr/local/bin/adb", "\(home)/Library/Android/sdk/platform-tools/adb",
                "/opt/homebrew/share/android-commandlinetools/platform-tools/adb"].first { FileManager.default.isExecutableFile(atPath: $0) }
    }()
    static var serial = ""

    @discardableResult static func run(_ args: [String]) throws -> String {
        guard let path else { throw Failure(text: "ADB was not found on this Mac.") }
        let p = Process(); p.executableURL = URL(fileURLWithPath: path)
        p.arguments = (serial.isEmpty ? [] : ["-s", serial]) + args
        let out = Pipe(); p.standardOutput = out; p.standardError = out; p.standardInput = FileHandle.nullDevice
        try p.run()
        let d = out.fileHandleForReading.readDataToEndOfFile(); p.waitUntilExit()
        return String(decoding: d, as: UTF8.self)
    }

    static func pickPhone() throws {
        serial = ""
        let rows = try run(["devices", "-l"]).split(separator: "\n").dropFirst().map(String.init).filter { $0.contains("device") || $0.contains("unauthorized") }
        if rows.contains(where: { $0.contains("unauthorized") }) { throw Failure(text: "Unlock the phone and allow USB debugging for this Mac.") }
        guard let row = rows.first(where: { $0.contains("CPH2653") }) ?? rows.first else { throw Failure(text: "No phone found. Connect it with a USB cable and unlock it.") }
        serial = String(row.split(whereSeparator: { $0 == " " || $0 == "\t" }).first ?? "")
    }

    /// Starts Shizuku with its own USB command if needed, then opens DOP on the phone so that it connects.
    static func wake() throws {
        let sh = "ps -A -o NAME | grep -q shizuku_server || { A=$(pm path moe.shizuku.privileged.api | head -1 | sed 's/package://;s|/base.apk||'); [ -n \"$A\" ] && $A/lib/arm64/libshizuku.so >/dev/null 2>&1; }; am start --display 0 -n app.op13.desktop/.MainActivity >/dev/null 2>&1"
        try run(["shell", sh])
    }
}

// MARK: - Connection

final class Link {
    var onFrame: ((CVPixelBuffer) -> Void)?
    var onEnd: ((String?) -> Void)?
    var onSize: ((Int, Int) -> Void)?
    private var fd: Int32 = -1
    private let sendQ = DispatchQueue(label: "send")
    private var format: CMVideoFormatDescription?
    private var session: VTDecompressionSession?
    private var sps = Data(), pps = Data()
    private var closed = false

    private func readAll(_ n: Int) -> Data? {
        var d = Data(count: n); var at = 0
        while at < n {
            let r = d.withUnsafeMutableBytes { read(fd, $0.baseAddress! + at, n - at) }
            if r <= 0 { return nil }
            at += r
        }
        return d
    }
    private func readInt() -> Int32? { readAll(4).map { $0.withUnsafeBytes { Int32(bigEndian: $0.loadUnaligned(as: Int32.self)) } } }

    /// Returns false when the phone side is not ready yet.
    func open(width: Int, height: Int, dpi: Int) throws -> Bool {
        let port = try ADB.run(["forward", "tcp:0", "localabstract:dop_viewer"]).trimmingCharacters(in: .whitespacesAndNewlines)
        guard let p = UInt16(port) else { throw Failure(text: "The phone connection failed: \(port)") }
        defer { _ = try? ADB.run(["forward", "--remove", "tcp:\(p)"]) }
        fd = socket(AF_INET, SOCK_STREAM, 0)
        var a = sockaddr_in(); a.sin_family = sa_family_t(AF_INET); a.sin_port = p.bigEndian; a.sin_addr.s_addr = inet_addr("127.0.0.1")
        let ok = withUnsafePointer(to: &a) { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { connect(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size)) } }
        guard ok == 0 else { Darwin.close(fd); return false }
        var one: Int32 = 1
        setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, 4); setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, 4)
        var hello = Data(); [0x444F5031, Int32(width), Int32(height), Int32(dpi)].forEach { hello.add($0) }
        _ = hello.withUnsafeBytes { write(fd, $0.baseAddress!, $0.count) }
        guard let status = readInt() else { Darwin.close(fd); return false }
        if status != 0 { Darwin.close(fd); throw Failure(text: "The desktop is already open on a monitor or in another viewer window. Close that first.") }
        Thread { [weak self] in self?.receive() }.start()
        return true
    }

    func close() { closed = true; if fd >= 0 { shutdown(fd, SHUT_RDWR) } }

    private func receive() {
        while let n = readInt() {
            if n == -1, let w = readInt(), let h = readInt() { sps = Data(); pps = Data(); onSize?(Int(w), Int(h)); continue } // changed in DOP Settings
            guard n > 0, n < 50_000_000, let d = readAll(Int(n)) else { break }
            handle(d)
        }
        Darwin.close(fd)
        if let session { VTDecompressionSessionInvalidate(session) }
        onEnd?(closed ? nil : "The connection to the phone ended.")
    }

    private func handle(_ d: Data) {
        let b = [UInt8](d); var starts: [(Int, Int)] = []; var i = 0
        while i + 3 < b.count {
            if b[i] == 0 && b[i+1] == 0 && (b[i+2] == 1 || (b[i+2] == 0 && b[i+3] == 1)) { let l = b[i+2] == 1 ? 3 : 4; starts.append((i, i + l)); i += l } else { i += 1 }
        }
        var frame = Data(), changed = false
        for (k, s) in starts.enumerated() {
            let end = k + 1 < starts.count ? starts[k+1].0 : b.count
            guard end > s.1 else { continue }
            let nal = Data(b[s.1..<end])
            switch b[s.1] & 0x1F {
            case 7: if nal != sps { sps = nal; changed = true }
            case 8: if nal != pps { pps = nal; changed = true }
            case 1, 5: frame.add(Int32(nal.count)); frame.append(nal)
            default: break
            }
        }
        if changed && !sps.isEmpty && !pps.isEmpty { setUp() }
        guard !frame.isEmpty, let format, let session else { return }
        var block: CMBlockBuffer?; let n = frame.count
        CMBlockBufferCreateWithMemoryBlock(allocator: nil, memoryBlock: nil, blockLength: n, blockAllocator: nil, customBlockSource: nil, offsetToData: 0, dataLength: n, flags: 0, blockBufferOut: &block)
        guard let block else { return }
        _ = frame.withUnsafeBytes { CMBlockBufferReplaceDataBytes(with: $0.baseAddress!, blockBuffer: block, offsetIntoDestination: 0, dataLength: n) }
        var sample: CMSampleBuffer?; var size = n
        CMSampleBufferCreateReady(allocator: nil, dataBuffer: block, formatDescription: format, sampleCount: 1, sampleTimingEntryCount: 0, sampleTimingArray: nil, sampleSizeEntryCount: 1, sampleSizeArray: &size, sampleBufferOut: &sample)
        guard let sample else { return }
        VTDecompressionSessionDecodeFrame(session, sampleBuffer: sample, flags: [], infoFlagsOut: nil) { [weak self] _, _, image, _, _ in if let image { self?.onFrame?(image) } }
    }

    private func setUp() {
        if let session { VTDecompressionSessionInvalidate(session) }
        session = nil; format = nil
        sps.withUnsafeBytes { s in pps.withUnsafeBytes { p in
            let ptrs = [s.bindMemory(to: UInt8.self).baseAddress!, p.bindMemory(to: UInt8.self).baseAddress!]; let sizes = [sps.count, pps.count]
            CMVideoFormatDescriptionCreateFromH264ParameterSets(allocator: nil, parameterSetCount: 2, parameterSetPointers: ptrs, parameterSetSizes: sizes, nalUnitHeaderLength: 4, formatDescriptionOut: &format)
        } }
        guard let format else { return }
        let attr = [kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_32BGRA, kCVPixelBufferIOSurfacePropertiesKey: [:] as CFDictionary] as CFDictionary
        VTDecompressionSessionCreate(allocator: nil, formatDescription: format, decoderSpecification: nil, imageBufferAttributes: attr, outputCallback: nil, decompressionSessionOut: &session)
    }

    // Messages to the phone
    private func send(_ d: Data) { sendQ.async { [fd] in _ = d.withUnsafeBytes { write(fd, $0.baseAddress!, $0.count) } } }
    func move(_ x: Double, _ y: Double) { var d = Data([1]); d.add(Float(x)); d.add(Float(y)); send(d) }
    func button(_ b: Int32, _ down: Bool) { var d = Data([2]); d.add(b); d.append(down ? 1 : 0); send(d) }
    func scroll(_ h: Double, _ v: Double) { var d = Data([3]); d.add(Float(h)); d.add(Float(v)); send(d) }
    func key(_ code: Int32, _ down: Bool, _ meta: Int32, _ rep: Int32 = 0) { var d = Data([4]); d.add(code); d.append(down ? 1 : 0); d.add(meta); d.add(rep); send(d) }
    func text(_ s: String) { let u = Data(s.utf8); guard u.count < 60000 else { return }; var d = Data([5]); d.append(UInt8(u.count >> 8)); d.append(UInt8(u.count & 255)); d.append(u); send(d) }
}

extension Data {
    mutating func add(_ v: Int32) { Swift.withUnsafeBytes(of: v.bigEndian) { append(contentsOf: $0) } }
    mutating func add(_ v: Float) { Swift.withUnsafeBytes(of: v.bitPattern.bigEndian) { append(contentsOf: $0) } }
}

func connect(_ link: Link, _ size: (Int, Int, Int), status: (String) -> Void) throws {
    status("Looking for the phone…")
    try ADB.pickPhone()
    if try link.open(width: size.0, height: size.1, dpi: size.2) { return }
    status("Starting DOP on the phone…")
    try ADB.wake()
    for _ in 0..<20 {
        Thread.sleep(forTimeInterval: 1)
        if try link.open(width: size.0, height: size.1, dpi: size.2) { return }
    }
    throw Failure(text: "DOP did not answer. Open DOP on the phone and check that “Window control” has a check mark.")
}

// MARK: - Keys

enum Keys {
    static let shift: Int32 = 0x41, alt: Int32 = 0x12, ctrl: Int32 = 0x3000, win: Int32 = 0x30000
    static let map: [UInt16: Int32] = [
        0: 29, 1: 47, 2: 32, 3: 34, 4: 36, 5: 35, 6: 54, 7: 52, 8: 31, 9: 50, 11: 30, 12: 45, 13: 51, 14: 33, 15: 46, 16: 53, 17: 48,
        18: 8, 19: 9, 20: 10, 21: 11, 22: 13, 23: 12, 24: 70, 25: 16, 26: 14, 27: 69, 28: 15, 29: 7, 30: 72, 31: 43, 32: 49, 33: 71, 34: 37, 35: 44,
        36: 66, 37: 40, 38: 38, 39: 75, 40: 39, 41: 74, 42: 73, 43: 55, 44: 76, 45: 42, 46: 41, 47: 56, 48: 61, 49: 62, 50: 68, 51: 67, 53: 111, 76: 66,
        96: 135, 97: 136, 98: 137, 99: 133, 100: 138, 101: 139, 103: 141, 109: 140, 111: 142, 118: 134, 120: 132, 122: 131,
        115: 122, 116: 92, 117: 112, 119: 123, 121: 93, 123: 21, 124: 22, 125: 20, 126: 19]
    /// Cmd with these letters acts as Ctrl, as Mac users expect. Any other Cmd shortcut acts as the Windows key.
    static let cmdAsCtrl: Set<UInt16> = [0, 1, 3, 6, 7, 8, 9, 13, 16, 17, 45, 37] // A S F Z X C V W Y T N L
}

// MARK: - Window

final class Screen: NSView {
    var link: Link?
    var size = CGSize(width: 1920, height: 1080)
    private var buttons: Set<Int32> = []
    private var cmdAlone = false
    private var held: [UInt16: Int32] = [:]

    override init(frame: NSRect) {
        super.init(frame: frame); wantsLayer = true
        layer!.backgroundColor = NSColor.black.cgColor; layer!.contentsGravity = .resizeAspect; layer!.minificationFilter = .trilinear
    }
    required init?(coder: NSCoder) { fatalError() }
    override var acceptsFirstResponder: Bool { true }
    override func acceptsFirstMouse(for e: NSEvent?) -> Bool { true }
    override func updateTrackingAreas() {
        trackingAreas.forEach(removeTrackingArea)
        addTrackingArea(NSTrackingArea(rect: bounds, options: [.mouseMoved, .activeInKeyWindow, .inVisibleRect], owner: self))
    }
    func show(_ b: CVPixelBuffer) {
        CATransaction.begin(); CATransaction.setDisableActions(true)
        layer!.contents = CVPixelBufferGetIOSurface(b)?.takeUnretainedValue()
        CATransaction.commit()
    }
    private func place(_ e: NSEvent) {
        let p = convert(e.locationInWindow, from: nil)
        let s = min(bounds.width / size.width, bounds.height / size.height)
        let x = (p.x - (bounds.width - size.width * s) / 2) / s, y = (bounds.height - p.y - (bounds.height - size.height * s) / 2) / s
        link?.move(max(0, min(size.width - 1, x)), max(0, min(size.height - 1, y)))
    }
    override func mouseMoved(with e: NSEvent) { place(e) }
    override func mouseDragged(with e: NSEvent) { place(e) }
    override func rightMouseDragged(with e: NSEvent) { place(e) }
    override func otherMouseDragged(with e: NSEvent) { place(e) }
    override func mouseDown(with e: NSEvent) { place(e); link?.button(1, true) }
    override func mouseUp(with e: NSEvent) { place(e); link?.button(1, false) }
    override func rightMouseDown(with e: NSEvent) { place(e); link?.button(2, true) }
    override func rightMouseUp(with e: NSEvent) { place(e); link?.button(2, false) }
    private func other(_ e: NSEvent) -> Int32 { e.buttonNumber == 2 ? 4 : e.buttonNumber == 3 ? 8 : 16 }
    override func otherMouseDown(with e: NSEvent) { place(e); link?.button(other(e), true) }
    override func otherMouseUp(with e: NSEvent) { place(e); link?.button(other(e), false) }
    override func scrollWheel(with e: NSEvent) {
        let k = e.hasPreciseScrollingDeltas ? 0.025 : 1.0
        if e.scrollingDeltaX != 0 || e.scrollingDeltaY != 0 { link?.scroll(-e.scrollingDeltaX * k, e.scrollingDeltaY * k) }
    }

    private func meta(_ f: NSEvent.ModifierFlags, cmdCtrl: Bool = false) -> Int32 {
        var m: Int32 = 0
        if f.contains(.shift) { m |= Keys.shift }
        if f.contains(.option) { m |= Keys.alt }
        if f.contains(.control) || cmdCtrl { m |= Keys.ctrl }
        if f.contains(.capsLock) { m |= 0x100000 }
        return m
    }
    override func performKeyEquivalent(with e: NSEvent) -> Bool {
        // Cmd+Q, Cmd+H, Cmd+M and the full screen shortcut stay with macOS.
        if e.modifierFlags.contains(.command), ![12, 4, 46].contains(e.keyCode), !(e.keyCode == 3 && e.modifierFlags.contains(.control)), window?.firstResponder === self { keyDown(with: e); return true }
        return super.performKeyEquivalent(with: e)
    }
    override func keyDown(with e: NSEvent) {
        cmdAlone = false
        let f = e.modifierFlags; let cmd = f.contains(.command)
        if cmd && !Keys.cmdAsCtrl.contains(e.keyCode) {
            if let c = Keys.map[e.keyCode], !e.isARepeat { link?.key(117, true, Keys.win); link?.key(c, true, Keys.win); link?.key(c, false, Keys.win); link?.key(117, false, 0) }
            return
        }
        // Characters of the Mac's own keyboard layout, including accents, unless a shortcut is pressed.
        if !cmd, !f.contains(.control), let s = e.characters, let u = s.unicodeScalars.first, u.value > 32, u.value != 127, !(0xF700...0xF8FF).contains(u.value),
           !(f.contains(.option) && (e.charactersIgnoringModifiers == s)) { link?.text(s); return }
        guard let c = Keys.map[e.keyCode] else { return }
        let m = meta(f, cmdCtrl: cmd)
        if cmd && !e.isARepeat { link?.key(113, true, Keys.ctrl) }
        link?.key(c, true, m, e.isARepeat ? 1 : 0); held[e.keyCode] = c
        if cmd { link?.key(c, false, m); held[e.keyCode] = nil; link?.key(113, false, 0) } // macOS sends no key-up while Cmd is held
    }
    override func keyUp(with e: NSEvent) { if let c = held.removeValue(forKey: e.keyCode) { link?.key(c, false, meta(e.modifierFlags)) } }
    override func flagsChanged(with e: NSEvent) {
        let f = e.modifierFlags
        switch e.keyCode {
        case 56, 60: link?.key(e.keyCode == 56 ? 59 : 60, f.contains(.shift), meta(f))
        case 59, 62: link?.key(e.keyCode == 59 ? 113 : 114, f.contains(.control), meta(f))
        case 58, 61: link?.key(e.keyCode == 58 ? 57 : 58, f.contains(.option), meta(f))
        case 54, 55: // Cmd pressed and released on its own opens Start
            if f.contains(.command) { cmdAlone = true } else if cmdAlone { cmdAlone = false; link?.key(117, true, Keys.win); link?.key(117, false, 0) }
        default: break
        }
    }
    /// macOS keeps key-ups for itself when the window loses focus.
    func releaseKeys() { [59, 60, 113, 114, 57, 58].forEach { link?.key($0, false, 0) }; held.values.forEach { link?.key($0, false, 0) }; held = [:]; cmdAlone = false; [1, 2, 4].forEach { link?.button($0, false) } }
}

final class App: NSObject, NSApplicationDelegate, NSWindowDelegate {
    var win: NSWindow!, screen: Screen!, note: NSTextField!, retry: NSButton!, link: Link?
    static let sizes: [(String, Int, Int, Int)] = [("1920 × 1080", 1920, 1080, 160), ("2560 × 1440", 2560, 1440, 213), ("1600 × 900 (bigger text)", 1600, 900, 160), ("3440 × 1440 (ultrawide)", 3440, 1440, 213)]
    var choice: Int { get { min(UserDefaults.standard.integer(forKey: "size"), App.sizes.count - 1) } set { UserDefaults.standard.set(newValue, forKey: "size") } }

    func applicationDidFinishLaunching(_ n: Notification) {
        menus()
        win = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 1280, height: 720), styleMask: [.titled, .closable, .miniaturizable, .resizable], backing: .buffered, defer: false)
        win.title = "DOP"; win.delegate = self; win.collectionBehavior = .fullScreenPrimary; win.isReleasedWhenClosed = false
        screen = Screen(frame: win.contentView!.bounds); screen.autoresizingMask = [.width, .height]; win.contentView!.addSubview(screen)
        note = NSTextField(wrappingLabelWithString: ""); note.alignment = .center; note.textColor = .white; note.font = .systemFont(ofSize: 15)
        note.frame = NSRect(x: 240, y: 330, width: 800, height: 80); note.autoresizingMask = [.minXMargin, .maxXMargin, .minYMargin, .maxYMargin]
        retry = NSButton(title: "Try again", target: self, action: #selector(start)); retry.frame = NSRect(x: 580, y: 290, width: 120, height: 32); retry.autoresizingMask = note.autoresizingMask
        win.contentView!.addSubview(note); win.contentView!.addSubview(retry)
        win.center(); win.makeKeyAndOrderFront(nil); win.makeFirstResponder(screen); NSApp.activate(ignoringOtherApps: true)
        start()
    }
    func applicationShouldTerminateAfterLastWindowClosed(_ a: NSApplication) -> Bool { true }
    func applicationWillTerminate(_ n: Notification) { link?.close() }
    func windowDidResignKey(_ n: Notification) { screen.releaseKeys() }

    func say(_ s: String, again: Bool = false) { note.stringValue = s; note.isHidden = s.isEmpty; retry.isHidden = !again }

    @objc func start() {
        link?.onEnd = nil; link?.close()
        let l = Link(); link = l; let s = App.sizes[choice]
        screen.size = CGSize(width: s.1, height: s.2); screen.layer!.contents = nil; win.contentAspectRatio = screen.size
        win.setContentSize(NSSize(width: win.contentLayoutRect.width, height: win.contentLayoutRect.width * CGFloat(s.2) / CGFloat(s.1)))
        say("Connecting…")
        var first = true
        l.onFrame = { b in DispatchQueue.main.async { guard self.link === l else { return }; if first { first = false; self.say("") }; self.screen.show(b) } }
        l.onSize = { w, h in DispatchQueue.main.async { guard self.link === l else { return }
            self.screen.size = CGSize(width: w, height: h); let area = self.win.screen?.visibleFrame.size ?? CGSize(width: 1280, height: 720)
            let k = min(area.width * 0.92 / CGFloat(w), area.height * 0.88 / CGFloat(h), 1280 / CGFloat(max(w, h)) * 1.0001)
            self.win.contentAspectRatio = self.screen.size
            if !self.win.styleMask.contains(.fullScreen) { self.win.setContentSize(NSSize(width: CGFloat(w) * k, height: CGFloat(h) * k)); self.win.center() } } }
        l.onEnd = { why in DispatchQueue.main.async { guard self.link === l else { return }; self.screen.link = nil; if let why { self.screen.layer!.contents = nil; self.say(why, again: true) } } }
        DispatchQueue.global().asyncAfter(deadline: .now() + 0.4) {
            do { try connect(l, (s.1, s.2, s.3)) { t in DispatchQueue.main.async { if self.link === l { self.say(t) } } }
                DispatchQueue.main.async { if self.link === l { self.screen.link = l } else { l.close() } }
            } catch { let t = (error as? Failure)?.text ?? "\(error)"; DispatchQueue.main.async { if self.link === l { self.say(t, again: true) } } }
        }
    }
    @objc func setSize(_ i: NSMenuItem) { choice = i.tag; i.menu?.items.forEach { $0.state = $0.tag == i.tag ? .on : .off }; start() }

    func menus() {
        let bar = NSMenu()
        func add(_ title: String, _ items: [NSMenuItem]) { let m = NSMenu(title: title); items.forEach(m.addItem); let i = NSMenuItem(); i.submenu = m; bar.addItem(i) }
        func item(_ t: String, _ a: Selector, _ k: String, _ mask: NSEvent.ModifierFlags = .command) -> NSMenuItem { let i = NSMenuItem(title: t, action: a, keyEquivalent: k); i.keyEquivalentModifierMask = mask; return i }
        add("DOP Viewer", [item("Hide DOP Viewer", #selector(NSApplication.hide(_:)), "h"), .separator(), item("Quit DOP Viewer", #selector(NSApplication.terminate(_:)), "q")])
        let sizes = App.sizes.enumerated().map { n, s in let i = NSMenuItem(title: s.0, action: #selector(setSize), keyEquivalent: ""); i.tag = n; i.target = self; i.state = n == choice ? .on : .off; return i }
        add("Screen", sizes)
        let again = NSMenuItem(title: "Reconnect", action: #selector(start), keyEquivalent: ""); again.target = self
        add("Window", [item("Minimize", #selector(NSWindow.performMiniaturize(_:)), "m"), item("Full Screen", #selector(NSWindow.toggleFullScreen(_:)), "f", [.command, .control]), .separator(), again])
        NSApp.mainMenu = bar
    }
}

// MARK: - Script mode, for automatic tests: DOPViewer --script commands.txt

func script(_ file: String) throws {
    let link = Link(); let lock = NSLock(); var last: CVPixelBuffer?; var frames = 0; var done = false
    link.onFrame = { b in lock.lock(); last = b; frames += 1; lock.unlock() }
    link.onEnd = { why in if !done { print("ended: \(why ?? "closed")"); exit(2) } }
    try connect(link, (1920, 1080, 160)) { print($0) }
    func pause(_ s: Double) { Thread.sleep(forTimeInterval: s) }
    var x = 0.0, y = 0.0
    func click(_ a: [String], _ b: Int32) { x = Double(a[1])!; y = Double(a[2])!; link.move(x, y); pause(0.05); link.button(b, true); pause(0.04); link.button(b, false) }
    for line in try String(contentsOfFile: file, encoding: .utf8).split(separator: "\n").map(String.init) {
        let a = line.split(separator: " ").map(String.init)
        guard let cmd = a.first, !cmd.hasPrefix("#") else { continue }
        switch cmd {
        case "sleep": pause(Double(a[1])!)
        case "move": link.move(Double(a[1])!, Double(a[2])!)
        case "click": click(a, 1)
        case "right": click(a, 2)
        case "double": click(a, 1); pause(0.08); click(a, 1)
        case "drag": // drag x1 y1 x2 y2
            let p = a[1...4].map { Double($0)! }; link.move(p[0], p[1]); link.button(1, true); pause(0.1)
            for i in 1...20 { link.move(p[0] + (p[2]-p[0]) * Double(i) / 20, p[1] + (p[3]-p[1]) * Double(i) / 20); pause(0.02) }
            pause(0.15); link.button(1, false)
        case "scroll": link.scroll(0, Double(a[1])!)
        case "text": link.text(String(line.dropFirst(5)))
        case "key": // key [ctrl+shift+alt+win+]CODE
            let parts = a[1].split(separator: "+").map(String.init); var m: Int32 = 0; var mods: [Int32] = []
            for p in parts.dropLast() { switch p { case "ctrl": m |= Keys.ctrl; mods.append(113); case "shift": m |= Keys.shift; mods.append(59); case "alt": m |= Keys.alt; mods.append(57); default: m |= Keys.win; mods.append(117) } }
            mods.forEach { link.key($0, true, m) }; let c = Int32(parts.last!)!; link.key(c, true, m); link.key(c, false, m); mods.forEach { link.key($0, false, 0) }
        case "shot":
            lock.lock(); let b = last; lock.unlock()
            guard let b else { print("no frame yet"); continue }
            let img = CIImage(cvPixelBuffer: b); try CIContext().writePNGRepresentation(of: img, to: URL(fileURLWithPath: a[1]), format: .RGBA8, colorSpace: CGColorSpace(name: CGColorSpace.sRGB)!)
        case "burst": // burst COUNT MS PREFIX: small pictures in quick succession, for animations
            let ctx = CIContext(); var kept: [(CVPixelBuffer, Int)] = []; let t0 = Date(); var before: CVPixelBuffer?
            while Date().timeIntervalSince(t0) < Double(a[1])! * Double(a[2])! / 1000 { lock.lock(); let b = last; lock.unlock(); if let b, b !== before { before = b; kept.append((b, Int(Date().timeIntervalSince(t0) * 1000))) }; pause(Double(a[2])! / 1000) }
            for (b, t) in kept { let img = CIImage(cvPixelBuffer: b).transformed(by: CGAffineTransform(scaleX: 0.25, y: 0.25)); try ctx.writePNGRepresentation(of: img, to: URL(fileURLWithPath: a[3] + String(format: "%04d.png", t)), format: .RGBA8, colorSpace: CGColorSpace(name: CGColorSpace.sRGB)!) }
        case "frames": lock.lock(); print("frames \(frames)"); lock.unlock()
        case "phone": print(try ADB.run(["shell", String(line.dropFirst(6))]), terminator: "")
        case "echo": print(line.dropFirst(5))
        default: print("unknown: \(line)")
        }
    }
    done = true; pause(0.2); link.close(); pause(0.5)
}

if CommandLine.arguments.count == 3, CommandLine.arguments[1] == "--script" {
    setbuf(stdout, nil)
    do { try script(CommandLine.arguments[2]) } catch { print("failed: \((error as? Failure)?.text ?? "\(error)")"); exit(1) }
    exit(0)
}
let app = NSApplication.shared, delegate = App()
app.setActivationPolicy(.regular); app.delegate = delegate; app.run()
