# appbuild 模块地图

## 模块职责
JobApply 跨平台桌面打包模块，负责将 `frontend/dist`、裁剪后的后端 Spring Boot fat jar 与 `jlink` JRE、Node 运行时及 Playwright MCP 打包为 macOS、Linux、Windows 独立桌面产物并输出到 `releases/`。macOS 外壳同时负责本机原生窗口观察与输入。

## 文件 / 子目录地图

| 路径 | 职责与核心内容 |
| --- | --- |
| `README.md` | 三平台架构说明、构建环境要求与各平台打包/启动命令 |
| `build.sh` | 统一打包调度入口，按参数或 `uname -s` 自动转调 `macos` / `linux` / `windows` 脚本 |
| `slim-jar.sh` | macOS/Linux 版 fat jar 瘦身脚本：裁剪 `onnxruntime-*` 与 `tokenizers-*` 跨平台本机库及调试符号 |
| `macos/build.sh` | macOS arm64 全量构建脚本：前端、后端、jar 瘦身、`jdeps`+`jlink`、Node、`swiftc`、签名与 DMG |
| `macos/JobApply/main.swift` | macOS 原生外壳源码：`Backend` 进程守护 + `AppDelegate`（AppKit、`WKWebView` 与 JS 桥） |
| `macos/JobApply/DesktopBridge.swift` | Unix 域套接字桌面桥（`accept` 与并发读分离），支持正式外壳 `LOCAL_PEERPID` 校验与开发态同用户 `LOCAL_PEERCRED` 校验 |
| `macos/JobApply/DesktopWindow.swift` | 打开或定位目标应用窗口（`kCGWindowLayer == 0`），检查权限、AX 观察与 `AXSecureTextField` 定位、统一图像坐标换算 |
| `macos/JobApply/DesktopCapture.swift` | 用 ScreenCaptureKit 抓取清晰目标窗口（macOS 14.2+ 含子窗口/弹窗），仅遮蔽 `AXSecureTextField`，可取消轮询等待 |
| `macos/JobApply/DesktopInput.swift` | 在目标窗口执行鼠标、文本与按键操作（含常用编辑快捷键与非提交换行/空格），检查硬提交目标并通过 `hasHumanInput` 扣除自身点击后识别真实用户接管 |
| `macos/desktop-bridge-dev.swift` | 开发态独立桌面桥接入口（放在 `JobApply/` 外不影响 `build.sh`），复用 `Desktop*.swift` 供本地直连调试 |
| `macos/dev-bridge.sh` | 开发态秒级编译并启动桌面桥接脚本（产物在 `/tmp/jobapply-desktop-bridge-dev`，不重置 TCC 权限） |
| `macos/make-icon.swift` | 从仓库根目录 `icon.png` 裁出透明/白边外图案，生成 1024×1024 PNG 供 `iconutil` 制 `AppIcon.icns` |
| `linux/build.sh` | Linux x64 `jpackage --type app-image` 打包脚本，输出 `releases/JobApply-linux-x64` 与 `.tar.gz` |
| `windows/build.ps1` | Windows x64 `jpackage --type app-image` PowerShell 打包脚本，输出 `releases\JobApply-windows-x64\` |
| `windows/slim-jar.ps1` | Windows 版 fat jar 瘦身脚本（对应 `slim-jar.sh`，保留 `win-x64` / `win-x86_64`） |

## 核心对外接口 / 入口
- **构建入口**：`./appbuild/build.sh [macos|linux|windows]`，或直接执行 `macos/build.sh`、`linux/build.sh`、`windows/build.ps1`。
- **macOS 原生外壳协议（`main.swift`）**：注册 `WKScriptMessageHandler` 名称 `jobapply`，处理网页发来的 `pickFolder`、`restartBackend`、`retryBackend`、`openLog`、`reveal`、`startDrag`、`setTheme`；通过 `evaluateJavaScript` 回调 `window.__jobapplyShell.resolve(id, path)` 与 `window.__jobapplyShell.back()`。
- **后端启动参数契约**：
  - macOS：`--spring.profiles.active=macapp`，环境变量 `JOBAPPLY_RESOURCES` 指向 `Contents/Resources`。`JOBAPPLY_DESKTOP_SOCKET` 指向本次启动的私有临时目录内的套接字，生命周期跟随后端进程。
  - Linux / Windows：`jpackage` 传入 `-Dspring.profiles.active=desktop`、`-Djobapply.desktop.resources=$APPDIR/resources`、`-DJOBAPPLY_RESOURCES=$APPDIR/resources`，由后端 `OpenBrowser` 自动打开默认浏览器。

## 关键不变量与注意事项
- **浏览器模式**。Computer Use 开关默认关闭，投递使用 Playwright MCP。开启后，后端经 CDP 直连用户现有的 Chrome。此时投递不启动、注册或调用 Playwright MCP，连接失败也不回退。Session 的 macOS 本机操作独立于该开关。
- **浏览器与 Skill 运行时**。三平台都执行 `mvn clean package` 清除过期的类和资源。Skill 脚本与 Playwright MCP 共用 `JOBAPPLY_RESOURCES/node/node`。Windows 使用 `node/node.exe`，并由启动器显式设置 `-Djobapply.browser.mcp.command`。npm 全局安装前缀在 macOS、Linux 为资源目录下的 `node`，在 Windows 为 `node/lib`。打包脚本统一检查 `node/lib/node_modules/@playwright/mcp/cli.js`。
- **本机桌面通道**：不依赖网页，只有本次启动的 Java 子进程可直连。每个连接发一行 UTF-8 JSON（运行编号 `run`、请求编号 `id`、`action`、后端提供的 `words` 词表和动作参数），保持双向打开直至收到一行回执（同一 `id`、`status`、`text` 和可选观察信息）。取消时另开连接发同一 `id` 和 `action=cancel`，原连接返回实际进度。断连和后端结束也触发停止。通道不记录请求、响应或图片。
- **macOS 权限和画面**：原生操作需要「辅助功能」。macOS 13 仅支持 AX 观察，14 起可授权「屏幕录制」通过 ScreenCaptureKit 观察清晰窗口画面（macOS 14.2+ 开启 `includeChildWindows = true` 保留下拉菜单与弹窗），仅遮蔽 `AXSecureTextField` 并拒绝浏览器/密码管理器/敏感文件窗口。开发态可直接跑 `./appbuild/macos/dev-bridge.sh` 复用终端权限，避免频繁重打 DMG 重置 TCC。
- **固定端口与进程守护（`main.swift`）**：固定探测并加载 `http://127.0.0.1:8088/`（`backendPort = 8088`），端口已被占用时直接报错拒绝启动；通过标准输入 `Pipe`（`shellAlive`）维持父子心跳，外壳强退时写端关闭使后端读到 EOF 自退出；正常退出由 `applicationWillTerminate` 调用 `backend.stop()`，发 `SIGTERM` 最多等待 10 秒后 `SIGKILL`。
- **防旧界面缓存**：`main.swift` 的 `loadUI()` 与 `reload()` 使用 `.reloadIgnoringLocalCacheData`，避免升级后 `WKWebView` 继续展示磁盘缓存的旧 `index.html`。
- **fat jar 瘦身约束（`slim-jar.sh` / `slim-jar.ps1`）**：仅保留目标平台本机库（macOS `osx-aarch64`、Linux `linux-x64`/`linux-x86_64`、Windows `win-x64`/`win-x86_64`）并删除 `*.pdb`、`*.dSYM/`；修改后的嵌套 jar 必须以**不压缩（STORED / `zip -0` / `jar --update --no-compress`）**方式写回 fat jar，否则 Spring Boot `JarLauncher` 无法启动。
- **JDK 与 JVM 内存参数**：三平台均依赖 JDK 25（macOS 默认 `/opt/homebrew/opt/openjdk@25/...`，可用 `JOBAPPLY_JAVA_HOME` 覆盖）并统一注入 `-Xmx384m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:ReservedCodeCacheSize=64m`。
- **macOS 签名与平台验证边界**：`macos/build.sh` 对 `node` 执行 `strip` 后必须单独 `codesign --force -s -` 重签再整体 `--deep` 签名（默认 ad-hoc `-`，可通过 `JOBAPPLY_CODESIGN_IDENTITY` 覆盖；无本地证书重装后若辅助功能显示开启但失效，在系统设置删除旧条目重加即可），且 `hdiutil` 使用 `ULMO` 压缩需指定 `-fs HFS+`；Linux 与 Windows 脚本必须在各自原生系统运行，尚未在真实 Linux/Windows 机器实机验证。

## 验证命令
```bash
# macOS Swift 外壳类型检查与 shell 语法检查
swiftc -target arm64-apple-macos13.0 -typecheck appbuild/macos/JobApply/*.swift
(set -e; for script in appbuild/{build,slim-jar,macos/build,linux/build}.sh; do bash -n "$script"; done)

# macOS 全量打包（输出 releases/JobApply.app 与 DMG）
./appbuild/macos/build.sh
```
