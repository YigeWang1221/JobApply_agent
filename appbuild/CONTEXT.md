# appbuild 模块地图

## 模块职责
JobApply 跨平台桌面打包模块（共 9 个文件），负责将 `frontend/dist`、裁剪后的后端 Spring Boot fat jar 与 `jlink` JRE、预装 `@playwright/mcp` 的 Node 运行时打包为 macOS、Linux、Windows 独立桌面产物并输出到 `releases/`。

## 文件 / 子目录地图

| 路径 | 职责与核心内容 |
| --- | --- |
| `README.md` | 三平台架构说明、构建环境要求与各平台打包/启动命令 |
| `build.sh` | 统一打包调度入口，按参数或 `uname -s` 自动转调 `macos` / `linux` / `windows` 脚本 |
| `slim-jar.sh` | macOS/Linux 版 fat jar 瘦身脚本：裁剪 `onnxruntime-*` 与 `tokenizers-*` 跨平台本机库及调试符号 |
| `macos/build.sh` | macOS arm64 全量构建脚本：前端、后端、jar 瘦身、`jdeps`+`jlink`、Node+MCP、`swiftc`、签名与 DMG |
| `macos/JobApply/main.swift` | macOS 原生外壳源码：`Backend` 进程守护 + `AppDelegate`（AppKit、`WKWebView` 与 JS 桥） |
| `macos/make-icon.swift` | 从仓库根目录 `icon.png` 裁出透明/白边外图案，生成 1024×1024 PNG 供 `iconutil` 制 `AppIcon.icns` |
| `linux/build.sh` | Linux x64 `jpackage --type app-image` 打包脚本，输出 `releases/JobApply-linux-x64` 与 `.tar.gz` |
| `windows/build.ps1` | Windows x64 `jpackage --type app-image` PowerShell 打包脚本，输出 `releases\JobApply-windows-x64\` |
| `windows/slim-jar.ps1` | Windows 版 fat jar 瘦身脚本（对应 `slim-jar.sh`，保留 `win-x64` / `win-x86_64`） |

## 核心对外接口 / 入口
- **构建入口**：`./appbuild/build.sh [macos|linux|windows]`，或直接执行 `macos/build.sh`、`linux/build.sh`、`windows/build.ps1`。
- **macOS 原生外壳协议（`main.swift`）**：注册 `WKScriptMessageHandler` 名称 `jobapply`，处理网页发来的 `pickFolder`、`restartBackend`、`retryBackend`、`openLog`、`reveal`、`startDrag`、`setTheme`；通过 `evaluateJavaScript` 回调 `window.__jobapplyShell.resolve(id, path)` 与 `window.__jobapplyShell.back()`。
- **后端启动参数契约**：
  - macOS：`--spring.profiles.active=macapp`，环境变量 `JOBAPPLY_RESOURCES` 指向 `Contents/Resources`。
  - Linux / Windows：`jpackage` 传入 `-Dspring.profiles.active=desktop`、`-Djobapply.desktop.resources=$APPDIR/resources`、`-DJOBAPPLY_RESOURCES=$APPDIR/resources`，由后端 `OpenBrowser` 自动打开默认浏览器。

## 关键不变量与注意事项
- **固定端口与进程守护（`main.swift`）**：固定探测并加载 `http://127.0.0.1:8088/`（`backendPort = 8088`），端口已被占用时直接报错拒绝启动；通过标准输入 `Pipe`（`shellAlive`）维持父子心跳，外壳强退时写端关闭使后端读到 EOF 自退出；正常退出由 `applicationWillTerminate` 调用 `backend.stop()`，发 `SIGTERM` 最多等待 10 秒后 `SIGKILL`。
- **防旧界面缓存**：`main.swift` 的 `loadUI()` 与 `reload()` 使用 `.reloadIgnoringLocalCacheData`，避免升级后 `WKWebView` 继续展示磁盘缓存的旧 `index.html`。
- **fat jar 瘦身约束（`slim-jar.sh` / `slim-jar.ps1`）**：仅保留目标平台本机库（macOS `osx-aarch64`、Linux `linux-x64`/`linux-x86_64`、Windows `win-x64`/`win-x86_64`）并删除 `*.pdb`、`*.dSYM/`；修改后的嵌套 jar 必须以**不压缩（STORED / `zip -0` / `jar --update --no-compress`）**方式写回 fat jar，否则 Spring Boot `JarLauncher` 无法启动。
- **JDK 与 JVM 内存参数**：三平台均依赖 JDK 25（macOS 默认 `/opt/homebrew/opt/openjdk@25/...`，可用 `JOBAPPLY_JAVA_HOME` 覆盖）并统一注入 `-Xmx384m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:ReservedCodeCacheSize=64m`。
- **macOS 签名与平台验证边界**：`macos/build.sh` 对 `node` 执行 `strip` 后必须单独 `codesign --force -s -` 重签再整体 `--deep` 签名，且 `hdiutil` 使用 `ULMO` 压缩需指定 `-fs HFS+`；Linux 与 Windows 脚本必须在各自原生系统运行，尚未在真实 Linux/Windows 机器实机验证。

## 验证命令
```bash
# macOS Swift 外壳类型检查与 shell 语法检查
swiftc -typecheck appbuild/macos/JobApply/main.swift
bash -n appbuild/build.sh appbuild/slim-jar.sh appbuild/macos/build.sh appbuild/linux/build.sh

# macOS 全量打包（输出 releases/JobApply.app 与 DMG）
./appbuild/macos/build.sh
```
