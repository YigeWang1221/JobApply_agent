import AppKit
import ApplicationServices

// 外壳的串行桌面队列持有最近一次定位。只保留坐标和 AX 引用，不缓存画面或文稿内容。
final class DesktopWindow {
    private typealias Payload = [String: Any]

    private struct Target {
        let app: NSRunningApplication
        let window: AXUIElement
        let surface: AXUIElement
        let bounds: CGRect
        let id: CGWindowID?
        let windows: [CGWindowID]

        func matches(_ other: Target) -> Bool {
            app == other.app
                && CFEqual(window, other.window)
                && CFEqual(surface, other.surface)
                && DesktopWindow.approxEqual(bounds, other.bounds, tolerance: 8)
                && id == other.id
        }
    }

    private struct Frame {
        let key = UUID().uuidString
        let target: Target
        let crop: CGRect
        let width: Int
        let height: Int
        let refs: [String: (AXUIElement, CGRect)]

        func point(_ args: Payload, end: Bool = false) throws -> CGPoint {
            if !end, let ref = args["ref"] as? String {
                guard let (item, rect) = refs[ref] else { throw DesktopError("控件不在当前画面里，请先 observe。") }
                if let current = DesktopWindow.bounds(item), !current.isEmpty,
                   current.intersects(target.bounds) {
                    return CGPoint(x: current.midX, y: current.midY)
                }
                let center = CGPoint(x: rect.midX, y: rect.midY)
                if DesktopWindow.hits(item, at: center) { return center }
                throw DesktopError("控件已消失或移出窗口，请先 observe。")
            }
            guard width > 0, height > 0,
                  let x = DesktopWindow.number(args, end ? "toX" : "x"),
                  let y = DesktopWindow.number(args, end ? "toY" : "y"),
                  x >= 0, y >= 0, x <= Double(width), y <= Double(height) else {
                throw DesktopError("坐标必须在本次返回的图像内。没有图像时请改用 ref 或重新观察。")
            }
            let clampedX = min(x, Double(width) - 0.5)
            let clampedY = min(y, Double(height) - 0.5)
            return CGPoint(x: crop.minX + clampedX * crop.width / Double(width),
                           y: crop.minY + clampedY * crop.height / Double(height))
        }
    }

    private struct Node {
        let item: AXUIElement
        let role: String
        let rect: CGRect
        let label: String
        let value: String?
        let selected: String?
        let focused: Bool

        var inspection: String {
            [label, value, selected].compactMap { $0 }.joined(separator: "\n")
        }
    }

    private struct AXView {
        var nodes = [Node]()
        var masks = [CGRect]()
        var headerTexts = [String]()
    }

    private var previous: Frame?
    // 观察失败后也不能清掉同一运行的接管基线。用户明确继续时 Java 会给下一次运行分配新编号。
    private var owner: (run: String, app: NSRunningApplication, human: [UInt32])?
    private var promptedScreen = false

    func perform(_ request: [String: Any], cancelled: @escaping () -> Bool) throws -> [String: Any] {
        guard let run = request["run"] as? String, !run.isEmpty else { throw DesktopError("缺少本次运行编号。") }
        let action = request["action"] as? String
        let old = owner?.run == run ? previous : nil
        previous = nil

        var human = DesktopInput.humanInput()
        let frontBefore = NSWorkspace.shared.frontmostApplication
        let onJobApply = DesktopInput.isJobApply(frontBefore)
        if let owner, owner.run == run {
            if !owner.app.isActive {
                // 用户切回 JobApply 发插话或查看进度不视为接管冲突。
                if !onJobApply {
                    return takeover("用户已切换应用，未继续操作。")
                }
            } else if owner.human != human {
                return takeover("用户已接管，未继续操作。")
            }
        }

        let view = request["view"] as? String ?? "both"
        let wantsImage = view != "ax"
        guard AXIsProcessTrustedWithOptions([kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String: true]
                                              as CFDictionary) else {
            return takeover("缺少辅助功能权限。请在「系统设置 → 隐私与安全性 → 辅助功能」允许 JobApply 后继续。若系统设置里已显示开启，请先点击「-」删除旧的 JobApply 条目，再点击「+」重新添加并重启。")
        }
        if #available(macOS 14.0, *), wantsImage && !CGPreflightScreenCaptureAccess() && !promptedScreen {
            promptedScreen = true
            CGRequestScreenCaptureAccess()
            if human != DesktopInput.humanInput() && !DesktopInput.isJobApply(NSWorkspace.shared.frontmostApplication) {
                return takeover("已请求屏幕录制权限。请在「系统设置 → 隐私与安全性 → 屏幕与系统录音」允许 JobApply，按系统提示重新打开后继续。也可先只用 AX 观察。")
            }
        }
        guard !cancelled() else { throw DesktopError("已停止，未执行本次操作。") }

        var status = "done"
        var note = ""
        let app: NSRunningApplication
        let selected = (request["window"] as? NSNumber).map { CGWindowID($0.uint32Value) }

        var injectedLeftClicks: UInt32 = 0
        if action == "open" {
            let url = try application(request["app"] as? String)
            guard !cancelled() else { throw DesktopError("已停止，未打开应用。") }
            guard onJobApply || human == DesktopInput.humanInput() else { return takeover("用户已接管，未打开应用。") }
            guard let launched = try openApplication(at: url, cancelled: cancelled) else {
                return ["status": "unknown", "text": "已请求打开应用，未确认结果，请用户核对后重新观察。"]
            }
            app = launched
            note = "已请求打开应用。"
            let ax = AXUIElementCreateApplication(app.processIdentifier)
            for _ in 0..<30 where !cancelled() {
                if app.isActive, DesktopInput.element(ax, kAXFocusedWindowAttribute) != nil { break }
                usleep(50_000)
            }
            human = DesktopInput.humanInput()
            if let selected, !cancelled(), app.isActive {
                raise(selected, in: app)
            }
        } else if action == "observe" {
            if let name = request["app"] as? String {
                let url = try application(name)
                let bundleId = Bundle(url: url)?.bundleIdentifier
                let front = NSWorkspace.shared.frontmostApplication
                if let front, front.bundleIdentifier == bundleId {
                    app = front
                } else if DesktopInput.isJobApply(front),
                          let running = NSWorkspace.shared.runningApplications.first(where: {
                              $0.bundleIdentifier == bundleId && !$0.isTerminated
                          }) {
                    // 用户刚切回 JobApply 插话，平滑切回目标应用继续观察。
                    try activate(running, cancelled: cancelled)
                    human = DesktopInput.humanInput()
                    app = running
                } else {
                    throw DesktopError("目标应用不在前台，请用 open 激活指定应用并重新观察。")
                }
            } else {
                guard let old, old.key == request["frame"] as? String else {
                    throw DesktopError("请用 app 指定要观察的应用，或带上上次观察的 frame。")
                }
                app = old.target.app
                if !app.isActive && DesktopInput.isJobApply(NSWorkspace.shared.frontmostApplication) {
                    try activate(app, cancelled: cancelled)
                    human = DesktopInput.humanInput()
                }
            }
        } else {
            guard let old, old.key == request["frame"] as? String else {
                throw DesktopError("没有匹配的画面，请先观察目标窗口。")
            }
            app = old.target.app
            if !app.isActive && DesktopInput.isJobApply(NSWorkspace.shared.frontmostApplication) {
                try activate(app, cancelled: cancelled)
                human = DesktopInput.humanInput()
            }
            guard app.isActive, DesktopInput.humanInput() == human else {
                if DesktopInput.isJobApply(NSWorkspace.shared.frontmostApplication) {
                    return ["status": "skipped", "text": "当前焦点在 JobApply，未执行本次桌面动作，可继续指令后重新观察。"]
                }
                return takeover("用户已接管或切换了应用，未继续操作。")
            }
            guard let current = try? locate(app), old.target.matches(current) else {
                throw DesktopError("窗口已移动、缩放或切换，请重新观察。")
            }
            let lowerKey = (request["key"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            if current.bounds.isEmpty,
               !(action == "key" && ["command+n", "cmd+n", "command+o", "cmd+o"].contains(lowerKey)) {
                throw DesktopError("目标应用还没有焦点窗口。请先观察，或按需用 Cmd+N 新建。")
            }
            let pointer = ["click", "double_click", "move", "drag", "scroll"].contains(action ?? "")
            let point = pointer ? try old.point(request) : nil
            let end = action == "drag" ? try old.point(request, end: true) : nil
            let receipt = DesktopInput.perform(request, pid: app.processIdentifier, window: current.window,
                                               point: point, end: end, cancelled: cancelled)
            status = receipt.status
            note = receipt.text
            injectedLeftClicks = receipt.injectedLeftClicks
            if receipt.takeover || status != "done" || cancelled() {
                return ["status": status, "text": note, "takeover": receipt.takeover]
            }
            usleep(120_000)
        }

        if let bid = app.bundleIdentifier, let blocked = blockedAppMessage(bundleId: bid, schemes: []) {
            throw DesktopError(blocked)
        }
        // 输入后即使观察失败，也要把刚才实际发出的动作回执送回，不能把它写成「未执行」。
        guard !cancelled() else { return ["status": status, "text": joinText(note, "已停止，未重新观察。")] }
        let afterInput = DesktopInput.humanInput()
        if !app.isActive || DesktopInput.hasHumanInput(since: human, current: afterInput,
                                                       injectedLeftClicks: injectedLeftClicks) {
            if DesktopInput.isJobApply(NSWorkspace.shared.frontmostApplication) {
                return ["status": status, "text": joinText(note, "当前焦点在 JobApply，未打断任务，如需继续请重新观察。")]
            }
            return takeover(joinText(note, "用户已接管或目标应用失焦，继续前请重新观察。"), status: status)
        }
        // 扣除自身注入的左键点击后确认无人工接管，用稳定后的系统计数刷新后续观察与下一轮基线。
        human = afterInput
        owner = (run, app, human)

        do {
            let target = try locate(app)
            if (action == "open" || action == "observe"), let selected, target.id != selected {
                throw DesktopError("指定窗口不在前台，请核对窗口编号后重新观察。")
            }
            return try observe(target, request, previous: old, note: note, view: view, human: human, cancelled: cancelled)
        } catch let error as DesktopError {
            return ["status": action == "observe" ? "skipped" : status, "text": joinText(note, error.message)]
        }
    }

    private func joinText(_ parts: String...) -> String {
        parts.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
            .joined(separator: " ")
    }

    private func takeover(_ text: String, status: String = "skipped") -> Payload {
        ["status": status, "text": text, "takeover": true]
    }

    private func openApplication(at url: URL, cancelled: () -> Bool) throws -> NSRunningApplication? {
        let ready = DispatchSemaphore(value: 0)
        let lock = NSLock()
        var launched: NSRunningApplication?
        NSWorkspace.shared.openApplication(at: url, configuration: .init()) { result, _ in
            lock.withLock { launched = result }
            ready.signal()
        }
        let deadline = Date().addingTimeInterval(8)
        while true {
            if cancelled() { throw DesktopError("已停止，未完成打开应用。") }
            if ready.wait(timeout: .now() + .milliseconds(50)) == .success { break }
            if Date() >= deadline { return nil }
        }
        if cancelled() { throw DesktopError("已停止，未完成打开应用。") }
        return lock.withLock { launched }
    }

    private func activate(_ app: NSRunningApplication, cancelled: () -> Bool) throws {
        app.activate(options: .activateIgnoringOtherApps)
        for _ in 0..<20 {
            if cancelled() { throw DesktopError("已停止，未继续操作。") }
            if app.isActive { return }
            usleep(25_000)
        }
    }

    // 仅按名称或 bundle id 找已安装的应用。拒绝 JobApply、浏览器和钥匙串/密码管理器。
    private func application(_ name: String?) throws -> URL {
        guard let name, !name.isEmpty, !name.contains("/") else { throw DesktopError("请指定应用名或 bundle id。") }
        let workspace = NSWorkspace.shared
        var url = workspace.urlForApplication(withBundleIdentifier: name)
            ?? workspace.runningApplications.first(where: { $0.localizedName == name })?.bundleURL
        if url == nil {
            let fm = FileManager.default
            let dirs = ["/Applications", "/System/Applications", "/System/Applications/Utilities",
                        "/Applications/Utilities", NSHomeDirectory() + "/Applications"]
            for dir in dirs {
                let files = try? fm.contentsOfDirectory(at: URL(fileURLWithPath: dir), includingPropertiesForKeys: nil)
                url = files?.first { file in
                    guard file.pathExtension == "app" else { return false }
                    return [file.deletingPathExtension().lastPathComponent,
                            fm.displayName(atPath: file.path)].contains { $0.caseInsensitiveCompare(name) == .orderedSame }
                }
                if url != nil { break }
            }
        }
        guard let url, let bundle = Bundle(url: url), let id = bundle.bundleIdentifier else {
            throw DesktopError("未找到这个应用，请核对名称或使用 bundle id。")
        }
        let handlers = bundle.object(forInfoDictionaryKey: "CFBundleURLTypes") as? [[String: Any]] ?? []
        let schemes = handlers.flatMap { $0["CFBundleURLSchemes"] as? [String] ?? [] }
        if let reason = blockedAppMessage(bundleId: id, schemes: schemes) {
            throw DesktopError(reason)
        }
        return url
    }

    private func blockedAppMessage(bundleId: String, schemes: [String]) -> String? {
        let lower = bundleId.lowercased()
        if lower == "local.jobapply" || (Bundle.main.bundleIdentifier != nil && bundleId == Bundle.main.bundleIdentifier) {
            return "桌面任务不能操作 JobApply 自身。"
        }
        let browsers = [
            "com.google.chrome", "com.apple.safari", "org.mozilla.firefox", "com.microsoft.edgemac",
            "company.thebrowser.browser", "com.brave.browser", "com.operasoftware.", "com.vivaldi.vivaldi"
        ]
        if browsers.contains(where: { lower.hasPrefix($0) })
            || schemes.contains(where: { ["http", "https"].contains($0.lowercased()) }) {
            return "桌面任务不能操作浏览器。网页请使用工作台的浏览器工具。"
        }
        let vaults = [
            "com.apple.keychainaccess", "com.apple.passwords", "1password", "agilebits.onepassword",
            "bitwarden", "lastpass", "keepass", "dashlane", "enpass", "nordpass"
        ]
        if vaults.contains(where: { lower.contains($0) }) {
            return "桌面任务不能操作钥匙串或密码管理器，请由用户亲自处理。"
        }
        return nil
    }

    // 按 kCGWindowLayer == 0 过滤普通应用窗口，保留屏幕从前到后的顺序，排除菜单栏图标和透明浮层。
    private func windows(_ app: NSRunningApplication) -> [(id: CGWindowID, rect: CGRect)] {
        var found = [(id: CGWindowID, rect: CGRect)]()
        let list = CGWindowListCopyWindowInfo([.optionOnScreenOnly, .excludeDesktopElements],
                                              kCGNullWindowID) as? [Payload] ?? []
        for row in list where row[kCGWindowOwnerPID as String] as? pid_t == app.processIdentifier {
            guard (row[kCGWindowLayer as String] as? Int) == 0 else { continue }
            if let alpha = row[kCGWindowAlpha as String] as? Double, alpha <= 0.01 { continue }
            if let id = row[kCGWindowNumber as String] as? CGWindowID,
               let data = row[kCGWindowBounds as String] as? NSDictionary,
               let rect = CGRect(dictionaryRepresentation: data),
               rect.width >= 1, rect.height >= 1 {
                found.append((id, rect))
            }
        }
        return found
    }

    private func raise(_ id: CGWindowID, in app: NSRunningApplication) {
        let ax = AXUIElementCreateApplication(app.processIdentifier)
        let items = DesktopInput.attribute(ax, kAXWindowsAttribute) as? [AXUIElement] ?? []
        guard let rect = windows(app).first(where: { $0.id == id })?.rect else { return }
        let matches = items.filter {
            guard let b = Self.bounds($0) else { return false }
            return Self.approxEqual(b, rect)
        }
        if let target = matches.first {
            AXUIElementPerformAction(target, kAXRaiseAction as CFString)
            usleep(100_000)
        }
    }

    private func matchWindowID(in list: [(id: CGWindowID, rect: CGRect)], for rect: CGRect) -> CGWindowID? {
        if let exact = list.first(where: { $0.rect == rect }) { return exact.id }
        return list.first(where: { Self.approxEqual($0.rect, rect) })?.id
    }

    private func locate(_ app: NSRunningApplication) throws -> Target {
        let ax = AXUIElementCreateApplication(app.processIdentifier)
        AXUIElementSetMessagingTimeout(ax, 0.5)
        guard app.isActive, !app.isTerminated else { throw DesktopError("应用已不在前台，请重新观察。") }
        let visible = windows(app)
        let ids = visible.map(\.id)
        guard let window = DesktopInput.element(ax, kAXFocusedWindowAttribute) else {
            return Target(app: app, window: ax, surface: ax, bounds: .zero, id: nil, windows: ids)
        }
        let children = DesktopInput.attribute(window, kAXChildrenAttribute) as? [AXUIElement] ?? []
        let sheet = children.first { DesktopInput.attribute($0, kAXRoleAttribute) as? String == kAXSheetRole }
        if let sheet, let sheetRect = Self.bounds(sheet), !sheetRect.isEmpty,
           let sheetId = matchWindowID(in: visible, for: sheetRect) {
            return Target(app: app, window: window, surface: sheet, bounds: sheetRect, id: sheetId, windows: ids)
        }
        guard let rect = Self.bounds(window), !rect.isEmpty else {
            throw DesktopError("无法确定窗口范围，请重新观察。")
        }
        // 当存在 sheet 但未单独暴露 layer 0 窗口时，采集父窗口（includeChildWindows = true 会一并拍出子窗口/弹窗）。
        return Target(app: app, window: window, surface: window, bounds: rect,
                      id: matchWindowID(in: visible, for: rect), windows: ids)
    }

    private static func bounds(_ item: AXUIElement) -> CGRect? {
        var origin = CGPoint.zero, size = CGSize.zero
        guard let p = DesktopInput.attribute(item, kAXPositionAttribute), CFGetTypeID(p) == AXValueGetTypeID(),
              let s = DesktopInput.attribute(item, kAXSizeAttribute), CFGetTypeID(s) == AXValueGetTypeID(),
              AXValueGetValue(p as! AXValue, .cgPoint, &origin), AXValueGetValue(s as! AXValue, .cgSize, &size)
        else { return nil }
        return CGRect(origin: origin, size: size)
    }

    private static func approxEqual(_ a: CGRect, _ b: CGRect, tolerance: CGFloat = 2) -> Bool {
        abs(a.minX - b.minX) <= tolerance && abs(a.minY - b.minY) <= tolerance
            && abs(a.width - b.width) <= tolerance && abs(a.height - b.height) <= tolerance
    }

    private static func number(_ payload: Payload, _ key: String) -> Double? {
        guard let n = payload[key] as? NSNumber, CFGetTypeID(n) != CFBooleanGetTypeID() else { return nil }
        let value = n.doubleValue
        return value.isFinite ? value : nil
    }

    private static func hits(_ item: AXUIElement, at point: CGPoint) -> Bool {
        var hit: AXUIElement?
        guard AXUIElementCopyElementAtPosition(AXUIElementCreateSystemWide(), Float(point.x), Float(point.y),
                                               &hit) == .success else { return false }
        for _ in 0..<16 {
            guard let current = hit else { break }
            if CFEqual(item, current) { return true }
            hit = DesktopInput.element(current, kAXParentAttribute)
        }
        return false
    }

    // 统一 crop 坐标系：若有上一帧图像，按上一帧图像像素映射并安全 clamp；否则按窗口逻辑点解释并 clamp。
    private func crop(_ request: Payload, bounds: CGRect, target: Target, previous: Frame?) throws -> CGRect {
        guard request["crop"] != nil else { return bounds }
        guard let box = request["crop"] as? Payload,
              let x = Self.number(box, "x"), let y = Self.number(box, "y"),
              let w = Self.number(box, "width"), let h = Self.number(box, "height"),
              w >= 1, h >= 1 else {
            throw DesktopError("crop 需要有效的 x、y、width、height。")
        }
        let mapped: CGRect
        if let prev = previous, prev.width > 0, prev.height > 0,
           prev.target.app == target.app, prev.target.id == target.id {
            let scaleX = prev.crop.width / Double(prev.width)
            let scaleY = prev.crop.height / Double(prev.height)
            mapped = CGRect(x: prev.crop.minX + x * scaleX,
                            y: prev.crop.minY + y * scaleY,
                            width: w * scaleX,
                            height: h * scaleY)
        } else {
            mapped = CGRect(x: bounds.minX + x, y: bounds.minY + y, width: w, height: h)
        }
        let clamped = mapped.intersection(bounds)
        guard !clamped.isNull, clamped.width >= 1, clamped.height >= 1 else {
            throw DesktopError("裁剪区域超出当前窗口范围。")
        }
        return clamped
    }

    private static let sensitiveFilePattern = #"(?i)((?:^|[\s/\\:"'(\[])\.env(?:\.[a-z0-9._-]+)?(?=$|[\s/\\:"')\]—–-])|personal\.env\b|chatgpt-auth\.json\b|\.(?:pem|key|p12|pfx|jks|keystore|kdbx)\b|\bid_(?:rsa|ed25519|ecdsa|dsa)\b|\bcredentials\.json\b|\bsecrets?\.(?:ya?ml|json|toml|ini|conf)\b)"#

    private static func isSensitiveFileWindow(_ text: String) -> Bool {
        guard !text.isEmpty else { return false }
        return text.range(of: sensitiveFilePattern, options: .regularExpression) != nil
    }

    private func checkWindowSafety(_ item: AXUIElement) throws -> [String] {
        var headers = [String]()
        if let doc = DesktopInput.attribute(item, kAXDocumentAttribute) as? String, !doc.isEmpty {
            let decoded = URL(string: doc)?.path ?? doc
            let name = URL(string: doc)?.lastPathComponent ?? doc
            if Self.isSensitiveFileWindow(decoded) || Self.isSensitiveFileWindow(name) {
                throw DesktopError("窗口指向密钥或敏感配置文件，已拒绝观察，请由用户接管。")
            }
            headers.append(name)
        }
        if let title = DesktopInput.attribute(item, kAXTitleAttribute) as? String, !title.isEmpty {
            if Self.isSensitiveFileWindow(title) {
                throw DesktopError("窗口标题指向密钥或敏感配置文件，已拒绝观察，请由用户接管。")
            }
            headers.append(title)
        }
        return headers
    }

    // 单次干净遍历：温和上限 800 节点 / 32 层深度，达到上限只停止继续收集，绝不作废或涂灰整窗。
    private func inspect(_ target: Target, cancelled: () -> Bool) throws -> AXView {
        var tree = AXView()
        tree.headerTexts.append(contentsOf: try checkWindowSafety(target.window))
        if !CFEqual(target.surface, target.window) {
            tree.headerTexts.append(contentsOf: try checkWindowSafety(target.surface))
        }

        var visited = 0
        let maxVisited = 800
        let maxDepth = 32
        let interactiveRoles: Set<String> = [
            kAXButtonRole, kAXRadioButtonRole, kAXCheckBoxRole, kAXPopUpButtonRole,
            kAXMenuButtonRole, kAXMenuItemRole, "AXLink", kAXDisclosureTriangleRole,
            kAXSliderRole, kAXIncrementorRole
        ]
        let textRoles: Set<String> = [kAXTextAreaRole, kAXTextFieldRole, kAXComboBoxRole, kAXStaticTextRole]
        let listLikeRoles: Set<String> = [kAXTableRole, kAXOutlineRole, kAXListRole]

        func text(_ item: AXUIElement, _ name: String) -> String? {
            DesktopInput.attribute(item, name) as? String
        }

        func visit(_ item: AXUIElement, _ clip: CGRect, _ depth: Int) throws {
            guard !cancelled() else { throw DesktopError("已停止观察。") }
            guard depth < maxDepth, visited < maxVisited else { return }
            visited += 1

            let rect = Self.bounds(item)?.intersection(clip)
            if let rect, rect.isEmpty { return }

            guard let role = text(item, kAXRoleAttribute) else { return }
            let subrole = text(item, kAXSubroleAttribute)

            // 密码框绝不读取内容，仅精准记录其矩形用于图像遮罩。
            if role == "AXSecureTextField" || subrole == kAXSecureTextFieldSubrole {
                if let rect, !rect.isEmpty { tree.masks.append(rect) }
                return
            }

            if role == kAXWindowRole || role == kAXSheetRole {
                _ = try checkWindowSafety(item)
            }

            if let rect, interactiveRoles.contains(role) || textRoles.contains(role) {
                let label = [text(item, kAXTitleAttribute), text(item, kAXDescriptionAttribute)]
                    .compactMap { $0?.trimmingCharacters(in: .whitespacesAndNewlines) }
                    .filter { !$0.isEmpty }
                    .joined(separator: " ")
                var value: String?
                var selected: String?
                if role == kAXTextAreaRole {
                    let length = DesktopInput.attribute(item, kAXNumberOfCharactersAttribute) as? Int
                    if length == nil || length! <= 32_768, let content = text(item, kAXValueAttribute),
                       content.count <= 32_768 {
                        value = content
                        selected = text(item, kAXSelectedTextAttribute)
                    }
                } else if role == kAXTextFieldRole || role == kAXComboBoxRole {
                    // 放开 AXTextField 与 AXComboBox 的 AXValue 读取（密码框已在上面拦截）。
                    if let content = text(item, kAXValueAttribute), content.count <= 8_192 {
                        value = content
                        selected = text(item, kAXSelectedTextAttribute)
                    }
                } else if role == kAXStaticTextRole || role == kAXPopUpButtonRole {
                    value = text(item, kAXValueAttribute)
                }
                let focused = DesktopInput.attribute(item, kAXFocusedAttribute) as? Bool == true
                let keep = focused || interactiveRoles.contains(role)
                    || [kAXTextAreaRole, kAXTextFieldRole, kAXComboBoxRole].contains(role)
                    || !label.isEmpty || (value != nil && !value!.isEmpty)
                if keep {
                    tree.nodes.append(Node(item: item, role: role, rect: rect, label: label,
                                           value: value, selected: selected, focused: focused))
                }
            }

            let children: [AXUIElement]
            if listLikeRoles.contains(role) {
                children = DesktopInput.attribute(item, kAXVisibleChildrenAttribute) as? [AXUIElement]
                    ?? DesktopInput.attribute(item, kAXChildrenAttribute) as? [AXUIElement] ?? []
            } else {
                children = DesktopInput.attribute(item, kAXChildrenAttribute) as? [AXUIElement]
                    ?? DesktopInput.attribute(item, kAXVisibleChildrenAttribute) as? [AXUIElement] ?? []
            }
            let nextClip = role == kAXScrollAreaRole ? (rect ?? clip) : clip
            for child in children {
                if visited >= maxVisited { break }
                try visit(child, nextClip, depth + 1)
            }
        }

        try visit(target.surface, target.bounds, 0)
        return tree
    }

    private func observe(_ target: Target, _ request: Payload, previous old: Frame?, note: String,
                         view: String, human: [UInt32], cancelled: () -> Bool) throws -> Payload {
        let area = try crop(request, bounds: target.bounds, target: target, previous: old)
        var summary = [note, "app=\(target.app.bundleIdentifier ?? "")，可见窗口编号 \(target.windows)"]
        let tree = target.bounds.isEmpty ? AXView() : try inspect(target, cancelled: cancelled)
        let cards = tree.nodes
        var answer: Payload = ["status": "done"]
        var width = 0, height = 0

        if target.bounds.isEmpty {
            summary.append("应用尚无焦点窗口。需要新建文稿时可用 Cmd+N。")
        } else {
            let id = target.id.map(String.init) ?? "未能唯一匹配"
            summary.append("window=\(id)，窗口 \(Int(target.bounds.width))×\(Int(target.bounds.height)) 逻辑点。")
            if !Self.approxEqual(area, target.bounds, tolerance: 0.5) {
                summary.append("裁剪区域(逻辑点)=(\(Int(area.minX - target.bounds.minX)),\(Int(area.minY - target.bounds.minY)),\(Int(area.width))×\(Int(area.height)))。")
            }
            if view != "ax" {
                if #unavailable(macOS 14.0) {
                    summary.append("窗口截图需要 macOS 14 或更高版本，可继续使用辅助功能观察。")
                } else if !CGPreflightScreenCaptureAccess() {
                    summary.append("缺少屏幕录制权限。请在「系统设置 → 隐私与安全性 → 屏幕与系统录音」允许 JobApply，重新打开后再观察。")
                } else if let window = target.id {
                    do {
                        let jpeg = try DesktopCapture.jpeg(windowID: window, bounds: target.bounds,
                                                           crop: area, masks: tree.masks, cancelled: cancelled)
                        answer["image"] = jpeg.image
                        width = jpeg.width
                        height = jpeg.height
                        if tree.masks.isEmpty {
                            summary.append("图像 \(width)×\(height) 像素，左上角为原点。")
                        } else {
                            summary.append("图像 \(width)×\(height) 像素，左上角为原点，密码框已遮挡。")
                        }
                    } catch let error as DesktopError {
                        summary.append(error.message)
                    }
                } else {
                    summary.append("无法唯一识别截图窗口，仅返回辅助功能信息。")
                }
            }
        }

        guard !cancelled() else { throw DesktopError("已停止，未返回图像。") }
        if !target.app.isActive || human != DesktopInput.humanInput() {
            if DesktopInput.isJobApply(NSWorkspace.shared.frontmostApplication) {
                return ["status": "done", "text": joinText(note, "当前焦点在 JobApply，未打断任务，如需继续请重新观察。")]
            }
            return takeover(joinText(note, "用户已接管，继续前请重新观察。"), status: "done")
        }

        var refs = [String: (AXUIElement, CGRect)]()
        var lines = [String]()
        if view != "image" || width == 0 {
            let maxLines = 200
            for node in cards where node.rect.intersects(area) {
                if lines.count >= maxLines { break }
                let rect = node.rect.intersection(area)
                let ref = "r\(refs.count + 1)"
                refs[ref] = (node.item, rect)
                var line: String
                if width > 0 && height > 0 {
                    let px = Int(((rect.midX - area.minX) * Double(width) / area.width).rounded())
                    let py = Int(((rect.midY - area.minY) * Double(height) / area.height).rounded())
                    line = "\(ref) \(node.role) 中心=\(px),\(py)"
                } else {
                    let lx = Int((rect.midX - target.bounds.minX).rounded())
                    let ly = Int((rect.midY - target.bounds.minY).rounded())
                    line = "\(ref) \(node.role) 中心(逻辑点)=\(lx),\(ly)"
                }
                if node.focused { line += " 当前焦点" }
                if !node.label.isEmpty { line += " " + node.label.debugDescription }
                if let value = node.value { line += " 内容=" + value.debugDescription }
                if let selected = node.selected, !selected.isEmpty { line += " 选中=" + selected.debugDescription }
                lines.append(line)
            }
            answer["ax"] = lines.joined(separator: "\n")
        }

        let frame = Frame(target: target, crop: area, width: width, height: height, refs: refs)
        previous = frame
        answer["frame"] = frame.key
        var inspectionParts = tree.headerTexts
        inspectionParts.append(contentsOf: cards.map(\.inspection).filter { !$0.isEmpty })
        answer["inspection"] = inspectionParts.joined(separator: "\n")
        answer["text"] = summary.filter { !$0.isEmpty }.joined(separator: " ") + " frame=" + frame.key
        return answer
    }
}
