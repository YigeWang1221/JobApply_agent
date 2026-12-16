import AppKit
import ApplicationServices
import Carbon.HIToolbox
import Foundation

// 一次只发当前观察所绑定的动作。回执记录已送出的事实，是否生效留给下一次观察核实。
enum DesktopInput {
    typealias Receipt = (status: String, text: String, takeover: Bool, injectedLeftClicks: UInt32)

    static func attribute(_ element: AXUIElement, _ name: String) -> CFTypeRef? {
        var value: CFTypeRef?
        return AXUIElementCopyAttributeValue(element, name as CFString, &value) == .success ? value : nil
    }

    static func element(_ item: AXUIElement, _ name: String) -> AXUIElement? {
        guard let raw = attribute(item, name), CFGetTypeID(raw) == AXUIElementGetTypeID() else { return nil }
        return (raw as! AXUIElement)
    }

    static func isJobApply(_ app: NSRunningApplication?) -> Bool {
        guard let app else { return false }
        if app.processIdentifier == ProcessInfo.processInfo.processIdentifier { return true }
        if let bid = app.bundleIdentifier {
            if bid == "local.jobapply" { return true }
            if let own = Bundle.main.bundleIdentifier, bid == own { return true }
        }
        return false
    }

    // 只看真实硬件点击与按键计数，不监听 .mouseMoved 等轻碰触控板信号。自己的事件使用独立事件源。
    static func humanInput() -> [UInt32] {
        let events: [CGEventType] = [.keyDown, .leftMouseDown, .rightMouseDown, .otherMouseDown]
        return events.map { CGEventSource.counterForEventType(.hidSystemState, eventType: $0) }
    }

    // 自身通过 .cghidEventTap 发出的左键按下也会令 .hidSystemState 的 .leftMouseDown 计数 +1。
    // 这里扣除本次动作自身发出的左键点击次数（允许异步到账的 0...injectedLeftClicks 区间），
    // 其余按键/右键/中键严格比对，确保真实用户操作仍能立即触发接管。
    static func hasHumanInput(since baseline: [UInt32], current: [UInt32], injectedLeftClicks: UInt32 = 0) -> Bool {
        guard baseline.count == 4, current.count == 4 else { return baseline != current }
        if current[0] != baseline[0] || current[2] != baseline[2] || current[3] != baseline[3] {
            return true
        }
        let leftDelta = current[1] &- baseline[1]
        return leftDelta > injectedLeftClicks
    }

    // 词表由后端从 SubmitWords 发来。中文忽略空白，英文按词首匹配。
    struct Words {
        private let terms: [String: [String]]
        private let prefixes: [String: NSRegularExpression]

        init?(_ request: [String: Any]) {
            guard let terms = request["words"] as? [String: [String]] else { return nil }
            var prefixes: [String: NSRegularExpression] = [:]
            for key in ["hard", "confirm"] {
                guard let en = terms[key + "En"], !en.isEmpty, terms[key + "Zh"]?.isEmpty == false else { return nil }
                let list = en.map(NSRegularExpression.escapedPattern(for:)).joined(separator: "|")
                guard let expression = try? NSRegularExpression(pattern: #"(?<![\p{L}\p{N}])(?:\#(list))"#) else { return nil }
                prefixes[key] = expression
            }
            if let cEn = terms["cEn"], !cEn.isEmpty {
                let list = cEn.map(NSRegularExpression.escapedPattern(for:)).joined(separator: "|")
                if let expression = try? NSRegularExpression(pattern: #"(?<![\p{L}\p{N}])(?:\#(list))"#) {
                    prefixes["c"] = expression
                }
            }
            self.terms = terms
            self.prefixes = prefixes
        }

        func matches(_ text: String, _ key: String) -> Bool {
            guard !text.isEmpty else { return false }
            let value = text.precomposedStringWithCompatibilityMapping.lowercased()
                .split(whereSeparator: { $0.isWhitespace }).joined(separator: " ")
            let compact = value.replacingOccurrences(of: " ", with: "")
            return terms[key + "Zh"]?.contains(where: compact.contains) == true
                || prefixes[key]?.firstMatch(in: value, range: NSRange(value.startIndex..., in: value)) != nil
        }
    }

    private enum Halt: Error {
        case stopped
        case takeover
        case paused(String)
        case refused(String)
    }

    static func perform(_ request: [String: Any], pid: pid_t, window: AXUIElement,
                        point: CGPoint?, end: CGPoint?, cancelled: () -> Bool) -> Receipt {
        let initial = humanInput()
        let app = AXUIElementCreateApplication(pid)
        AXUIElementSetMessagingTimeout(app, 0.4)
        guard let words = Words(request) else { return ("skipped", "缺少安全词表。", false, 0) }
        guard let source = CGEventSource(stateID: .privateState) else {
            return ("skipped", "无法创建桌面输入事件。", false, 0)
        }
        source.localEventsSuppressionInterval = 0
        let action = request["action"] as? String ?? ""
        var sent = 0
        var down = false
        var injectedLeftClicks: UInt32 = 0

        func check() throws {
            if cancelled() { throw Halt.stopped }
            let front = NSWorkspace.shared.frontmostApplication
            let active = (attribute(app, kAXFrontmostAttribute) as? Bool == true) || front?.processIdentifier == pid
            if !active {
                if isJobApply(front) {
                    throw Halt.paused("焦点已切回 JobApply，未打断任务。")
                }
                throw Halt.takeover
            }
            if hasHumanInput(since: initial, current: humanInput(), injectedLeftClicks: injectedLeftClicks) {
                if isJobApply(front) {
                    throw Halt.paused("焦点已切回 JobApply，未打断任务。")
                }
                throw Halt.takeover
            }
            guard CFEqual(element(app, kAXFocusedWindowAttribute) ?? app, window) else {
                throw Halt.takeover
            }
            if cancelled() { throw Halt.stopped }
        }

        // 组合键只在这次按键上带修饰标志，不按下全局修饰键。按下之前先备好释放事件，确保无按键残留。
        func stroke(_ code: Int, _ flags: CGEventFlags, _ chars: [UniChar] = []) throws {
            guard let press = CGEvent(keyboardEventSource: source, virtualKey: CGKeyCode(code), keyDown: true),
                  let release = CGEvent(keyboardEventSource: source, virtualKey: CGKeyCode(code), keyDown: false)
            else { throw Halt.refused("无法生成按键。") }
            press.flags = flags
            release.flags = []
            if !chars.isEmpty {
                press.keyboardSetUnicodeString(stringLength: chars.count, unicodeString: chars)
                release.keyboardSetUnicodeString(stringLength: chars.count, unicodeString: chars)
            }
            try check()
            press.postToPid(pid)
            release.postToPid(pid)
            sent += 1
        }

        func mouse(_ type: CGEventType, _ location: CGPoint, count: Int64 = 0) throws -> CGEvent {
            guard let event = CGEvent(mouseEventSource: source, mouseType: type,
                                      mouseCursorPosition: location, mouseButton: .left)
            else { throw Halt.refused("无法生成鼠标事件。") }
            event.flags = []
            event.setIntegerValueField(.mouseEventClickState, value: count)
            return event
        }

        func click(at start: CGPoint, to destination: CGPoint?, count: Int64, checkSubmit: Bool) throws {
            if checkSubmit {
                try inspectClick(at: start, pid: pid, window: window, words: words)
            }
            let press = try mouse(.leftMouseDown, start, count: count)
            let release = try mouse(.leftMouseUp, start, count: count)
            try check()
            injectedLeftClicks &+= 1
            press.post(tap: .cghidEventTap)
            down = true
            defer { release.post(tap: .cghidEventTap) }
            if let destination {
                let dx = destination.x - start.x, dy = destination.y - start.y
                let steps = max(4, min(40, Int(hypot(dx, dy) / 8)))
                for step in 1...steps {
                    usleep(10_000)
                    try check()
                    let fraction = CGFloat(step) / CGFloat(steps)
                    let next = CGPoint(x: start.x + fraction * dx, y: start.y + fraction * dy)
                    let move = try mouse(.leftMouseDragged, next, count: 1)
                    release.location = next
                    move.post(tap: .cghidEventTap)
                }
            }
            down = false
            sent += 1
        }

        do {
            try check()
            if request["submit"] as? Bool == true { throw Halt.refused("最终提交请交给用户。") }
            let key = request["key"] as? String ?? ""
            let lowerKey = key.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            if CFEqual(window, app) && !(action == "key" && ["cmd+n", "command+n", "cmd+o", "command+o"].contains(lowerKey)) {
                throw Halt.refused("没有聚焦的窗口，请先用 Cmd+N 新建文稿或重新定位窗口。")
            }
            switch action {
            case "key":
                let (code, flags) = try shortcut(key)
                let focus = element(app, kAXFocusedUIElementAttribute)
                if let focus, isSecureField(focus) {
                    throw Halt.refused("密码输入框请交给用户。")
                }
                if code == kVK_Return || code == kVK_Space {
                    try guardKeySubmission(code: code, focus: focus, window: window, words: words)
                }
                try stroke(code, flags)
            case "type":
                guard let focus = element(app, kAXFocusedUIElementAttribute),
                      let role = attribute(focus, kAXRoleAttribute) as? String,
                      [kAXTextAreaRole, kAXTextFieldRole, kAXComboBoxRole].contains(role),
                      let text = request["text"] as? String, !text.isEmpty else {
                    throw Halt.refused("请先聚焦可编辑文本区域并提供要输入的文字。")
                }
                if isSecureField(focus) {
                    throw Halt.refused("密码输入框请交给用户。")
                }
                let content = text.replacingOccurrences(of: "\r\n", with: "\n")
                var disallowed = CharacterSet.controlCharacters.union(.newlines)
                if role == kAXTextAreaRole { disallowed.remove("\n") }
                guard content.rangeOfCharacter(from: disallowed) == nil,
                      content.range(of: #"\{[A-Z][A-Z0-9_]*\}"#, options: .regularExpression) == nil else {
                    throw Halt.refused("桌面不输入控制字符和敏感占位符，换行仅限多行文本。")
                }
                for (index, character) in content.enumerated() {
                    if index % 8 == 0 {
                        try check()
                    }
                    if character == "\n" {
                        try stroke(kVK_Return, [])
                    } else {
                        try stroke(kVK_ANSI_A, [], Array(String(character).utf16))
                    }
                    usleep(12_000)
                }
            case "move", "scroll", "click", "double_click", "drag":
                guard let point else { throw Halt.refused("缺少目标位置。") }
                if action == "move" || action == "scroll" {
                    // 移动鼠标和滚动绝不触发提交检查。
                    let move = try mouse(.mouseMoved, point)
                    if action == "scroll" {
                        let dx = (request["deltaX"] as? NSNumber)?.int32Value ?? 0
                        let dy = (request["deltaY"] as? NSNumber)?.int32Value ?? 0
                        guard (dx != 0 || dy != 0), dx != .min, dy != .min,
                              let wheel = CGEvent(scrollWheelEvent2Source: source, units: .pixel, wheelCount: 2,
                                                  wheel1: -dy, wheel2: -dx, wheel3: 0) else {
                            throw Halt.refused("请提供有效的滚动像素数。")
                        }
                        wheel.location = point
                        try check()
                        move.post(tap: .cghidEventTap)
                        sent += 1
                        try check()
                        wheel.post(tap: .cghidEventTap)
                    } else {
                        try check()
                        move.post(tap: .cghidEventTap)
                    }
                } else {
                    if action == "drag" && end == nil { throw Halt.refused("拖拽需要终点。") }
                    try click(at: point, to: action == "drag" ? end : nil, count: 1, checkSubmit: true)
                    if action == "double_click" {
                        usleep(50_000)
                        try click(at: point, to: nil, count: 2, checkSubmit: false)
                    }
                }
            default:
                throw Halt.refused("无法识别桌面动作。")
            }
            return ("done", action == "type" ? "已输入 \(sent) 个字符。" : "动作已送出。", false, injectedLeftClicks)
        } catch {
            let reason: String
            let takeover: Bool
            switch error {
            case Halt.takeover: (reason, takeover) = ("检测到用户操作或焦点改变，已交还控制。", true)
            case Halt.paused(let message): (reason, takeover) = (message, false)
            case Halt.refused(let message): (reason, takeover) = (message, false)
            default: (reason, takeover) = ("操作已停止。", false)
            }
            if down { return ("unknown", reason + "已松开鼠标。", takeover, injectedLeftClicks) }
            if sent == 0 { return ("skipped", reason, takeover, injectedLeftClicks) }
            let progress: String
            switch action {
            case "type": progress = "已送出 \(sent) 个字符。"
            case "scroll": progress = "已移动鼠标，未滚动。"
            default: progress = "已送出第一次点击。"
            }
            return ("partial", reason + progress, takeover, injectedLeftClicks)
        }
    }

    private static func isSecureField(_ item: AXUIElement) -> Bool {
        let role = attribute(item, kAXRoleAttribute) as? String
        let subrole = attribute(item, kAXSubroleAttribute) as? String
        return role == "AXSecureTextField" || subrole == kAXSecureTextFieldSubrole
    }

    private static func shortcut(_ key: String) throws -> (Int, CGEventFlags) {
        if key == " " { return (kVK_Space, []) }
        let trimmed = key.trimmingCharacters(in: .whitespacesAndNewlines)
        let parts = trimmed.lowercased().components(separatedBy: "+").map { $0.trimmingCharacters(in: .whitespaces) }
        var flags: CGEventFlags = []
        let unsupported = Halt.refused("不支持的按键组合。支持常见编辑快捷键（Cmd+A/C/X/V/Z/Shift+Z/N/S/F/W/O）、方向与选词键、退格/删除、Tab、Esc、Home/End、翻页以及非提交上下文的 Return/Space。")
        guard !parts.isEmpty else { throw unsupported }
        for part in parts.dropLast() {
            switch part {
            case "cmd", "command": flags.insert(.maskCommand)
            case "opt", "option", "alt": flags.insert(.maskAlternate)
            case "shift": flags.insert(.maskShift)
            default: throw unsupported
            }
        }
        let last = parts.last ?? ""
        let name = ["left", "right", "up", "down"].contains(last) ? "arrow" + last : last

        let cmdLetters: [String: Int] = [
            "a": kVK_ANSI_A, "c": kVK_ANSI_C, "x": kVK_ANSI_X, "v": kVK_ANSI_V,
            "z": kVK_ANSI_Z, "n": kVK_ANSI_N, "s": kVK_ANSI_S, "f": kVK_ANSI_F,
            "w": kVK_ANSI_W, "o": kVK_ANSI_O
        ]
        if flags == .maskCommand, let code = cmdLetters[name] {
            return (code, flags)
        }
        if flags == [.maskCommand, .maskShift], name == "z" {
            return (kVK_ANSI_Z, flags)
        }

        let arrows: [String: Int] = [
            "arrowleft": kVK_LeftArrow, "arrowright": kVK_RightArrow,
            "arrowup": kVK_UpArrow, "arrowdown": kVK_DownArrow
        ]
        if let code = arrows[name] {
            return (code, flags)
        }

        if name == "backspace" || name == "delete" || name == "forwarddelete" {
            let code = name == "backspace" ? kVK_Delete : kVK_ForwardDelete
            // 允许无修饰、Shift、Opt+Backspace/Delete、Cmd+Backspace/Delete。
            if flags.subtracting([.maskShift, .maskAlternate, .maskCommand]).isEmpty {
                return (code, flags)
            }
            throw unsupported
        }

        if name == "return" || name == "enter" {
            if flags.subtracting(.maskShift).isEmpty { return (kVK_Return, flags) }
            throw unsupported
        }
        if name == "space" {
            if flags.isEmpty { return (kVK_Space, flags) }
            throw unsupported
        }

        let navigation: [String: Int] = [
            "home": kVK_Home, "end": kVK_End, "pageup": kVK_PageUp, "pagedown": kVK_PageDown,
            "tab": kVK_Tab, "escape": kVK_Escape, "esc": kVK_Escape
        ]
        if let code = navigation[name], flags.subtracting(.maskShift).isEmpty {
            return (code, flags)
        }
        throw unsupported
    }

    // 仅在焦点元素是按钮/链接（或非编辑区的对话框默认按钮）且命中硬提交词或含提交词对话框确认按钮时拒绝 Return/Space。
    private static func guardKeySubmission(code: Int, focus: AXUIElement?, window: AXUIElement, words: Words) throws {
        if let focus {
            let focusRole = attribute(focus, kAXRoleAttribute) as? String ?? ""
            if [kAXTextAreaRole, kAXTextFieldRole, kAXComboBoxRole].contains(focusRole) {
                return
            }
            var current: AXUIElement? = focus
            var childTexts = [String]()
            for _ in 0..<16 {
                guard let item = current, let role = attribute(item, kAXRoleAttribute) as? String else { break }
                if role == kAXStaticTextRole {
                    let t = label(item, role)
                    if !t.isEmpty { childTexts.append(t) }
                }
                if role == kAXButtonRole || role == "AXLink" || role == kAXMenuItemRole {
                    let combined = ([label(item, role)] + childTexts).filter { !$0.isEmpty }.joined(separator: " ")
                    if words.matches(combined, "hard") {
                        throw Halt.refused("提交动作交给用户。")
                    }
                    if words.matches(combined, "confirm") {
                        let scope = enclosingDialog(of: item) ?? window
                        if containsSubmission(scope, words) {
                            throw Halt.refused("提交确认交给用户。")
                        }
                    }
                    return
                }
                if CFEqual(item, window) || role == kAXWindowRole || role == kAXSheetRole { break }
                current = element(item, kAXParentAttribute)
            }
        }
        // 非文本编辑区按 Return 时，检查对话框/窗口默认按钮是否命中提交词。
        if code == kVK_Return {
            let activeScope = activeSheet(in: window) ?? window
            if let defBtn = element(activeScope, kAXDefaultButtonAttribute) {
                let role = attribute(defBtn, kAXRoleAttribute) as? String ?? kAXButtonRole
                let text = buttonText(defBtn, role: role)
                if words.matches(text, "hard") {
                    throw Halt.refused("提交动作交给用户。")
                }
                if words.matches(text, "confirm") && containsSubmission(activeScope, words) {
                    throw Halt.refused("提交确认交给用户。")
                }
            }
        }
    }

    private static func inspectClick(at point: CGPoint, pid: pid_t, window: AXUIElement, words: Words) throws {
        var hit: AXUIElement?
        guard AXUIElementCopyElementAtPosition(AXUIElementCreateSystemWide(), Float(point.x), Float(point.y),
                                               &hit) == .success, let hit else {
            return
        }
        var hitPid: pid_t = 0
        if AXUIElementGetPid(hit, &hitPid) == .success, hitPid != pid {
            throw Halt.refused("该坐标位于其他应用窗口上，请重新观察。")
        }

        var current: AXUIElement? = hit
        var confirm = false
        var childTexts = [String]()
        var dialogScope: AXUIElement?
        for _ in 0..<40 {
            guard let item = current, let role = attribute(item, kAXRoleAttribute) as? String else { break }
            if isSecureField(item) {
                throw Halt.refused("密码输入框请交给用户。")
            }
            if role == kAXStaticTextRole {
                let t = label(item, role)
                if !t.isEmpty { childTexts.append(t) }
            }
            if role == kAXButtonRole || role == "AXLink" || role == kAXMenuItemRole {
                let combined = ([label(item, role)] + childTexts).filter { !$0.isEmpty }.joined(separator: " ")
                if words.matches(combined, "hard") {
                    throw Halt.refused("提交动作交给用户。")
                }
                if words.matches(combined, "confirm") {
                    confirm = true
                }
            }
            if role == kAXSheetRole || role == kAXWindowRole || CFEqual(item, window) {
                dialogScope = item
                break
            }
            current = element(item, kAXParentAttribute)
        }
        if confirm && containsSubmission(dialogScope ?? window, words) {
            throw Halt.refused("提交确认交给用户。")
        }
    }

    private static func activeSheet(in window: AXUIElement) -> AXUIElement? {
        let children = attribute(window, kAXChildrenAttribute) as? [AXUIElement] ?? []
        return children.first { attribute($0, kAXRoleAttribute) as? String == kAXSheetRole }
    }

    private static func enclosingDialog(of item: AXUIElement) -> AXUIElement? {
        var current: AXUIElement? = item
        for _ in 0..<24 {
            guard let node = current else { break }
            if let role = attribute(node, kAXRoleAttribute) as? String,
               role == kAXSheetRole || role == kAXWindowRole {
                return node
            }
            current = element(node, kAXParentAttribute)
        }
        return nil
    }

    private static func buttonText(_ item: AXUIElement, role: String) -> String {
        var parts = [label(item, role)]
        if let children = attribute(item, kAXChildrenAttribute) as? [AXUIElement] {
            for child in children.prefix(8) {
                if let childRole = attribute(child, kAXRoleAttribute) as? String, childRole == kAXStaticTextRole {
                    parts.append(label(child, childRole))
                }
            }
        }
        return parts.filter { !$0.isEmpty }.joined(separator: " ")
    }

    // 仅本地比对，不输出控件内容。
    private static func label(_ item: AXUIElement, _ role: String) -> String {
        var names = [kAXTitleAttribute, kAXDescriptionAttribute, kAXHelpAttribute]
        if role == kAXStaticTextRole || role == kAXButtonRole { names.append(kAXValueAttribute) }
        var labels = names.compactMap { attribute(item, $0) as? String }
        if let title = element(item, kAXTitleUIElementAttribute),
           attribute(title, kAXRoleAttribute) as? String == kAXStaticTextRole,
           let value = attribute(title, kAXValueAttribute) as? String { labels.append(value) }
        return labels.joined(separator: " ").trimmingCharacters(in: .whitespacesAndNewlines)
    }

    // BFS 遍历带 400 节点温和上限，达到上限只停止遍历，绝不把大窗口误判为提交对话框。
    private static func containsSubmission(_ root: AXUIElement, _ words: Words) -> Bool {
        var queue = [root]
        var index = 0
        let limit = 400
        while index < queue.count && index < limit {
            let item = queue[index]
            index += 1
            guard let role = attribute(item, kAXRoleAttribute) as? String else { continue }
            if role == kAXButtonRole || role == "AXLink" || role == kAXStaticTextRole
                || role == kAXSheetRole || role == kAXWindowRole {
                if words.matches(label(item, role), "hard") { return true }
            }
            if queue.count < limit, let children = attribute(item, kAXChildrenAttribute) as? [AXUIElement] {
                let remaining = limit - queue.count
                queue.append(contentsOf: children.prefix(remaining))
            }
        }
        return false
    }
}
