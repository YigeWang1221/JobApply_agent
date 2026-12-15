// 开发态独立 macOS 桌面桥接入口：直接复用终端的辅助功能与屏幕录制权限，
// 避免改代码后重打整包 DMG 和 ad-hoc 重签名导致 TCC 权限重置。
import AppKit
import Foundation

@main
enum DesktopBridgeDev {
    private static var bridge: DesktopBridge?
    private static var sigintSource: DispatchSourceSignal?
    private static var sigtermSource: DispatchSourceSignal?
    private static var shuttingDown = false

    static func main() {
        var socketPath = "/tmp/jobapply-desktop-dev.sock"
        var allowedPid: pid_t? = nil

        let args = Array(CommandLine.arguments.dropFirst())
        var index = 0
        while index < args.count {
            let arg = args[index]
            switch arg {
            case "-h", "--help":
                printUsage(to: stdout)
                exit(0)
            case "--socket":
                guard index + 1 < args.count else {
                    fputs("错误：--socket 缺少路径参数。\n", stderr)
                    printUsage(to: stderr)
                    exit(2)
                }
                socketPath = args[index + 1]
                index += 2
            case "--pid":
                guard index + 1 < args.count, let parsed = pid_t(args[index + 1]), parsed > 0 else {
                    fputs("错误：--pid 需要正整数进程号。\n", stderr)
                    printUsage(to: stderr)
                    exit(2)
                }
                allowedPid = parsed
                index += 2
            default:
                if arg.hasPrefix("--socket=") {
                    socketPath = String(arg.dropFirst("--socket=".count))
                    index += 1
                } else if arg.hasPrefix("--pid=") {
                    let raw = String(arg.dropFirst("--pid=".count))
                    guard let parsed = pid_t(raw), parsed > 0 else {
                        fputs("错误：--pid 需要正整数进程号。\n", stderr)
                        printUsage(to: stderr)
                        exit(2)
                    }
                    allowedPid = parsed
                    index += 1
                } else {
                    fputs("错误：未知参数 \(arg)\n", stderr)
                    printUsage(to: stderr)
                    exit(2)
                }
            }
        }

        signal(SIGPIPE, SIG_IGN)
        signal(SIGINT, SIG_IGN)
        signal(SIGTERM, SIG_IGN)

        // 初始化 AppKit 上下文，不占 Dock 图标，确保 ScreenCaptureKit / AX / CGEvent 正常工作。
        let app = NSApplication.shared
        app.setActivationPolicy(.accessory)

        let startedBridge: DesktopBridge
        do {
            startedBridge = try DesktopBridge(socketPath: socketPath, allowedPid: allowedPid)
        } catch let error as DesktopError {
            fputs("启动桌面桥接失败：\(error.message)\n", stderr)
            fflush(stderr)
            exit(1)
        } catch {
            fputs("启动桌面桥接失败：\(error.localizedDescription)\n", stderr)
            fflush(stderr)
            exit(1)
        }
        bridge = startedBridge

        let sigint = DispatchSource.makeSignalSource(signal: SIGINT, queue: .main)
        sigint.setEventHandler { shutdown("SIGINT") }
        sigint.resume()
        sigintSource = sigint

        let sigterm = DispatchSource.makeSignalSource(signal: SIGTERM, queue: .main)
        sigterm.setEventHandler { shutdown("SIGTERM") }
        sigterm.resume()
        sigtermSource = sigterm

        let authDesc = allowedPid.map { "LOCAL_PEERPID == \($0)" } ?? "LOCAL_PEERCRED (uid == \(getuid()))"
        print("JobApply macOS 开发态桌面桥接已启动")
        print("校验模式: \(authDesc)")
        print("套接字路径: \(startedBridge.path)")
        print("JOBAPPLY_DESKTOP_SOCKET=\(startedBridge.path)")
        print("按 Ctrl+C 优雅停止并清理套接字。")
        fflush(stdout)

        RunLoop.main.run()
    }

    private static func shutdown(_ sig: String) {
        guard !shuttingDown else { return }
        shuttingDown = true
        print("\n收到 \(sig)，正在释放桌面输入并清理套接字…")
        fflush(stdout)
        bridge?.stop(waitForInput: true)
        bridge = nil
        exit(0)
    }

    private static func printUsage(to stream: UnsafeMutablePointer<FILE>) {
        let text = """
        用法: jobapply-desktop-bridge-dev [--socket <path>] [--pid <backend-pid>]

        选项:
          --socket <path>   指定监听的 Unix 域套接字路径（默认 /tmp/jobapply-desktop-dev.sock）
          --pid <pid>       仅允许指定 PID 的后端进程连接（默认按 LOCAL_PEERCRED 仅限当前用户进程）
          -h, --help        显示本帮助信息
        """
        fputs(text + "\n", stream)
        fflush(stream)
    }
}
