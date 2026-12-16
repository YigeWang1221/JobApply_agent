import Foundation

// 只用已经脱敏、可以直接告诉用户的说明。其他错误不把原始参数或系统异常带回对话。
struct DesktopError: LocalizedError {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

// 外壳（或开发态桥接进程）与后端一问一答，不经网页或后端日志。
// accept 留在轻量串行队列、每条连接在并发读队列解析，避免慢读阻塞 cancel；桌面动作队列始终串行。
final class DesktopBridge {
    private static let maxRequestBytes = 4 * 1024 * 1024

    let path: String
    private let ownedDirectory: String?
    private let listener: DispatchSourceRead
    private let acceptQueue = DispatchQueue(label: "jobapply.desktop.ipc.accept", autoreleaseFrequency: .workItem)
    private let readQueue = DispatchQueue(
        label: "jobapply.desktop.ipc.read",
        attributes: .concurrent,
        autoreleaseFrequency: .workItem
    )
    private let desktop = DispatchQueue(label: "jobapply.desktop.input", autoreleaseFrequency: .workItem)
    private lazy var window = DesktopWindow()
    private let lock = NSLock()
    private var pending = Set<String>()
    private var cancelledIds = Set<String>()
    private var stopped = false

    convenience init(backend: Process) throws {
        // backend.run() 尚未调用时 processIdentifier 为 0，在 accept 时再动态读取进程号与存活状态。
        try self.init(
            socketPath: nil,
            pidProvider: { backend.processIdentifier },
            isAlive: { backend.isRunning }
        )
    }

    convenience init(socketPath: String? = nil, allowedPid: pid_t? = nil, isAlive: (() -> Bool)? = nil) throws {
        try self.init(
            socketPath: socketPath,
            pidProvider: allowedPid.map { pid in { pid } },
            isAlive: isAlive
        )
    }

    private init(socketPath: String?, pidProvider: (() -> pid_t)?, isAlive: (() -> Bool)?) throws {
        let failure = DesktopError("无法建立本机桌面通道，请检查临时目录权限并重试。")
        let resolvedPath: String
        let createdDir: String?
        if let custom = socketPath?.trimmingCharacters(in: .whitespacesAndNewlines), !custom.isEmpty {
            let parent = URL(fileURLWithPath: custom).deletingLastPathComponent().path
            if !parent.isEmpty && parent != "/" {
                var isDir: ObjCBool = false
                if !FileManager.default.fileExists(atPath: parent, isDirectory: &isDir) {
                    do {
                        try FileManager.default.createDirectory(
                            atPath: parent,
                            withIntermediateDirectories: true,
                            attributes: [.posixPermissions: 0o700]
                        )
                    } catch {
                        throw failure
                    }
                } else if !isDir.boolValue {
                    throw failure
                }
            }
            var st = stat()
            if lstat(custom, &st) == 0 {
                guard (st.st_mode & S_IFMT) == S_IFSOCK else {
                    throw DesktopError("桌面通道路径已被非套接字文件占用。")
                }
                guard unlink(custom) == 0 else { throw failure }
            }
            resolvedPath = custom
            createdDir = nil
        } else {
            let dir = "/tmp/JobApply.\(UUID().uuidString)"
            guard mkdir(dir, 0o700) == 0 else { throw failure }
            resolvedPath = dir + "/desktop.sock"
            createdDir = dir
        }

        let pathBytes = Array(resolvedPath.utf8)
        var address = sockaddr_un()
        let maxSunPath = MemoryLayout.size(ofValue: address.sun_path) - 1
        guard pathBytes.count <= maxSunPath else {
            if let dir = createdDir { rmdir(dir) }
            throw DesktopError("桌面通道路径过长，请缩短套接字路径。")
        }

        let fd = socket(AF_UNIX, SOCK_STREAM, 0)
        guard fd >= 0 else {
            if let dir = createdDir { rmdir(dir) }
            throw failure
        }

        address.sun_family = sa_family_t(AF_UNIX)
        address.sun_len = UInt8(MemoryLayout<sockaddr_un>.size)
        withUnsafeMutableBytes(of: &address.sun_path) { $0.copyBytes(from: pathBytes) }
        let bound = withUnsafePointer(to: &address) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                bind(fd, $0, socklen_t(MemoryLayout<sockaddr_un>.size))
            }
        }
        guard bound == 0,
              chmod(resolvedPath, 0o600) == 0,
              listen(fd, SOMAXCONN) == 0,
              fcntl(fd, F_SETFL, O_NONBLOCK) == 0
        else {
            close(fd)
            unlink(resolvedPath)
            if let dir = createdDir { rmdir(dir) }
            throw failure
        }

        self.path = resolvedPath
        self.ownedDirectory = createdDir
        listener = DispatchSource.makeReadSource(fileDescriptor: fd, queue: acceptQueue)
        listener.setCancelHandler { close(fd) }
        listener.setEventHandler { [weak self] in
            guard let self else { return }
            while true {
                let client = accept(fd, nil, nil)
                if client < 0 {
                    if errno == EINTR { continue }
                    return
                }
                let channel = FileHandle(fileDescriptor: client, closeOnDealloc: true)
                guard self.authorize(client, pidProvider: pidProvider, isAlive: isAlive) else { continue }
                self.readQueue.async { [weak self] in
                    self?.receive(channel)
                }
            }
        }
        listener.activate()
    }

    func stop(waitForInput: Bool = false) {
        let shouldCleanup: Bool = lock.withLock {
            if stopped { return false }
            stopped = true
            pending.removeAll()
            return true
        }
        if shouldCleanup {
            listener.cancel()
            unlink(path)
            if let dir = ownedDirectory {
                rmdir(dir)
            }
        }
        if waitForInput {
            // 退出外壳前，给正在拖动或按键的动作留出抬起鼠标和松开修饰键的时间。
            let released = DispatchSemaphore(value: 0)
            desktop.async { released.signal() }
            _ = released.wait(timeout: .now() + 1)
        }
    }

    deinit { stop() }

    private func authorize(_ client: Int32, pidProvider: (() -> pid_t)?, isAlive: (() -> Bool)?) -> Bool {
        if let isAlive, !isAlive() { return false }
        if let pidProvider {
            let expected = pidProvider()
            guard expected > 0 else { return false }
            var peer: pid_t = 0
            var length = socklen_t(MemoryLayout.size(ofValue: peer))
            return getsockopt(client, SOL_LOCAL, LOCAL_PEERPID, &peer, &length) == 0 && peer == expected
        }
        var cred = xucred()
        var length = socklen_t(MemoryLayout.size(ofValue: cred))
        return getsockopt(client, SOL_LOCAL, LOCAL_PEERCRED, &cred, &length) == 0
            && cred.cr_version == UInt32(XUCRED_VERSION)
            && cred.cr_uid == getuid()
    }

    // 同一次请求的取消从另一条连接送来。读完一行就交给桌面队列，原连接留着回传实际完成程度。
    private func receive(_ channel: FileHandle) {
        let fd = channel.fileDescriptor
        var enabled: Int32 = 1
        var readTimeout = timeval(tv_sec: 5, tv_usec: 0)
        var writeTimeout = timeval(tv_sec: 10, tv_usec: 0)
        guard fcntl(fd, F_SETFL, 0) == 0,
              setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &enabled, socklen_t(MemoryLayout.size(ofValue: enabled))) == 0,
              setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &readTimeout, socklen_t(MemoryLayout.size(ofValue: readTimeout))) == 0,
              setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &writeTimeout, socklen_t(MemoryLayout.size(ofValue: writeTimeout))) == 0
        else { return }

        var data = Data()
        var buffer = [UInt8](repeating: 0, count: 8192)
        while true {
            let count = recv(fd, &buffer, buffer.count, 0)
            if count < 0 && errno == EINTR { continue }
            guard count > 0 else { return }
            if let newline = buffer[..<count].firstIndex(of: 10) {
                let chunkLength = newline + 1
                guard data.count + chunkLength <= Self.maxRequestBytes else { return }
                data.append(buffer, count: chunkLength)
                break
            }
            guard data.count + count <= Self.maxRequestBytes else { return }
            data.append(buffer, count: count)
        }

        // 读完单行请求后立刻解除读超时约束，避免长操作期间原连接受残余读超时影响。
        var noTimeout = timeval(tv_sec: 0, tv_usec: 0)
        _ = setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &noTimeout, socklen_t(MemoryLayout.size(ofValue: noTimeout)))

        guard let request = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let id = request["id"] as? String else { return }
        if request["action"] as? String == "cancel" {
            lock.withLock {
                if pending.remove(id) == nil {
                    cancelledIds.insert(id)
                    if cancelledIds.count > 256 { cancelledIds.removeAll() }
                }
            }
            reply(["status": "done", "text": "已通知停止"], id, channel)
            return
        }
        let alreadyCancelled: Bool = lock.withLock {
            if stopped || cancelledIds.remove(id) != nil {
                return true
            }
            pending.insert(id)
            return false
        }
        if alreadyCancelled {
            reply(["status": "skipped", "text": "已停止，未执行本次操作。"], id, channel)
            return
        }
        desktop.async { [self] in
            defer { _ = lock.withLock { pending.remove(id) } }
            let cancelled = { [self] in
                if listener.isCancelled || !lock.withLock({ pending.contains(id) }) { return true }
                // 原连接关闭也算停止。不要等到整段输入结束、写回失败才发现后端已退出。
                var byte: UInt8 = 0
                let n = recv(fd, &byte, 1, MSG_PEEK | MSG_DONTWAIT)
                return n == 0 || (n < 0 && errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR)
            }
            do {
                guard !cancelled() else { throw DesktopError("已停止，未执行本次操作。") }
                reply(try window.perform(request, cancelled: cancelled), id, channel)
            } catch let error as DesktopError {
                reply(["status": "skipped", "text": error.message], id, channel)
            } catch {
                reply(["status": "unknown", "text": "桌面操作结果未知，继续前请重新观察。"], id, channel)
            }
        }
    }

    private func reply(_ result: [String: Any], _ id: String, _ channel: FileHandle) {
        var response = result
        response["id"] = id
        guard var data = try? JSONSerialization.data(withJSONObject: response, options: .withoutEscapingSlashes)
        else { return }
        data.append(10)
        // 循环写完整个响应，防止大图 base64 在 Unix 套接字上部分写截断；后端断开时直接结束，不重放已发出输入。
        let fd = channel.fileDescriptor
        data.withUnsafeBytes { raw in
            guard let base = raw.baseAddress else { return }
            var offset = 0
            while offset < raw.count {
                let written = send(fd, base.advanced(by: offset), raw.count - offset, 0)
                if written > 0 {
                    offset += written
                } else if written < 0 && errno == EINTR {
                    continue
                } else {
                    return
                }
            }
        }
    }
}
