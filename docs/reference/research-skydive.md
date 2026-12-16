# ChatGPT Skydive 的实时桌面控制如何工作

2026-12-16 · 本机 macOS 发布包 · REA 6.10.1 静态分析 · JobApply 对照提交 `3c9a8ca73dc8`

**Skydive 持续采集画面，按序执行动作，单独回传每条命令的结果。** 采集端可以用新帧替换旧帧，执行端仍然要知道模型做决定时看的是哪一帧。在依赖画面的执行路径中，客户端按采集时间查找对应的输入状态。找不到有效记录时，客户端跳过动作，报告 `skipped / stale_context`。

以填写申请表为例。模型看到第三行是「毕业日期」，准备点选。用户在命令到达之前展开了第一行，原坐标随页面移动。这里有两个不同问题。第一个是怎样尽快让模型看到变化，第二个是已在途的旧点击还能不能发出。下文分别追踪这两条路径。这个例子用于解释设计，未在招聘网站上实测，也不能保证 Skydive 检出任意网页重排。

## 1. 调研对象与结论范围

OpenAI 于 2026-12-14 发布的实时桌面控制功能正式名称为 **Skydive**。本机 `/Applications/ChatGPT.app/Contents/Resources/` 内有 `Skydive.app`，同目录 `Hyperdrive.app` 是指向它的符号链接。[官方发布说明](https://openai.com/index/meet-skydive/)确认连续桌面视频在动作执行中仍可供模型观察，语音以音频 token 进入模型。本文补充[已有 Computer Use 调研](research-computer-use.md)中公开资料未说明的客户端实现。

| 对象 | 本机读到的标识 |
| --- | --- |
| ChatGPT 宿主 | `com.openai.codex`，`26.1212.42035`，构建 `42895` |
| Skydive 子应用 | `com.openai.sky.dive`，`26.1214.1002552`，构建 `1002552`，arm64，最低 macOS 26.0 |
| 子应用声明的提交 | `SkydiveCommitSHA` 为 `9e02b9abfd07fe04508ab8e1376fb203496cfede`，未取得对应源码 |
| `Skydive.app/Contents/MacOS/Skydive` | SHA-256 `1d88c39b3933e46e785f795099e91bcd0ac0dd39a18489d3a60d681844266493` |

下图按本机调用关系和官方对远端行为的描述整理。图中的箭头表达数据流，省略了初始化、失败和取消分支。证据编号见文末。

```mermaid
flowchart TD
  UI["ChatGPT 侧栏与设置"] -->|"启动或停止"| APP["Skydive 原生会话"]
  APP --> CAP["屏幕采集与选帧"]
  APP --> MIC["麦克风采集（可选）"]
  CAP -->|"H.264 视频轨"| REM["远端服务与模型"]
  MIC -->|"独立音频轨"| REM
  REM -->|"DataChannel 命令更新"| Q["校验批次，动作入队"]
  Q --> CHECK["核对画面记录与用户输入"]
  HUMAN["用户接管或插话"] --> CHECK
  CHECK -->|"仍可执行"| ACT["本机鼠标、键盘或标注"]
  CHECK -->|"过期或中断"| RES["按命令返回结果"]
  ACT --> RES
  RES -->|"事件回传"| REM
  ACT -->|"界面变化"| CAP
```

**证据边界。** 只检查已分发的应用包，未启动 Skydive、录屏、接入麦克风、注入输入、读取用户会话或抓取线上流量。下文的调用点证明此构建存在这些实现路径。它们无法证明某个账号实际选择了哪条路径、远端每秒消费多少帧，或模型何时真正读到某一帧。

## 2. 从侧栏到原生会话

**宿主负责启动和呈现状态。** 侧栏在 `closed` 或 `returning` 时显示「打开」，在 `visible` 时显示「隐藏」，只有 `working` 时点击才发送停止请求。主进程检查打包环境、macOS 版本、子应用和功能开关，串行处理启动请求。支持工作区启动时，宿主可比较随包版本和独立副本的版本，启动子应用或接回已有实例。本报告核对的是随包版本。〔H、J〕

**本机控制与远端会话分别通信。** 宿主建立 Unix 域套接字 `settings.sock`，按行收发控制消息。状态推送用 `sequence = -1`，停止消息用 `sequence = 0`，设置请求与答复按序号配对。子应用的 `CodexSettingsConnection.Request` 有 `stop` 和 `anchor` 等字段，`Response` 有 `sections` 和 `error`。这里的 `anchor` 对应启动按钮的位置和直径。检查到的桌面画面和动作走下面的原生链路。〔J、F `0xe7bd0c–0xe7bf54`〕

**原生端建立 WebRTC 会话。** `LocalPeer` 同时持有 PeerConnection、音视频发送器、视频源、采集器和 DataChannel。构建路径调用 `videoSourceForScreenCast`，添加独立的音频、视频轨，再显式创建协商式数据通道。还能找到生成 offer、设置本地和远端 SDP 的调用。`TransceiverPeer.State` 区分 `open`、`appStarting`、`appReady` 和关闭、失败等状态。启动计时也分为 offer 发出到通道打开、通道打开到会话创建两段。可以据此区分连接可用与应用就绪。〔M、D、F `0xe8a738 / 0xe8bdb0 / 0xe8c59c / 0xe8c8d4`，A `0xbdbce0 / 0xbdbf68 / 0xbe02f4–0xbe0d4c / 0xbe6304`〕

## 3. 画面怎样跟上动作

### 3.1 采集与选帧各有节拍

`DesktopVideo` 实现 `SCStreamOutput` 和 `SCStreamDelegate`。屏幕分支检查样本有效性、像素缓冲和帧状态。新样本到达后，代码比较它与 `latest` 的显示时间戳（PTS），较早的样本直接返回，其他样本替换旧值，再唤起调度器。这使得后续处理较慢时，调度器有机会选到较新的画面。此处只描述活动显示器的一个采样位置，其他阶段各有自己的缓冲。〔D，A `0x09bf70 / 0x0b64a4 / 0x088f3c–0x0890e8`〕

`ModelVideoCadence` 有 `interval`、`earlyAllowance`、`nextTime` 三个字段。以下是按 ARM64 算术和分支还原的简化伪代码，略去暂停、切屏、取消和错误处理。`f` 为传入的目标频率，`R` 为屏幕最大刷新率，时间单位为秒。〔F `0xe7066c / 0xe70894`，A `0x415b14 / 0x08e828–0x08e86c / 0x085398–0x0853f4 / 0x085f8c–0x086040`〕

```text
interval = 1 / f
earlyAllowance = 0.5 / max(1, R)

有新帧或定时器唤醒时
    now = 主机时钟()
    allowance = 新帧到达 ? earlyAllowance : 0
    如果已有 nextTime 且 now < nextTime - allowance
        安排在 nextTime 唤醒
        返回
    nextTime = max(nextTime ?? now, now - earlyAllowance) + interval
    继续处理候选画面
```

在 60 Hz 屏幕上，新帧最多可提前约 8.3 ms 进入这段处理，在 120 Hz 上约 4.2 ms。定时器唤醒没有这份提前量。若调度已严重落后，下一次期限会靠近当前时间，避免按旧时间表逐帧补发。**这些数值表示调度容差。** `SCStream` 的一处 `queueDepth = 8` 则是采集队列深度，两者都不能换算成线上模型帧率。〔A `0x0b6288 / 0x0890e4 / 0x08ebe8`〕

### 3.2 编码器能预热，麦克风独立采集

- **视频。** `ExternalScreenEncoder` 继承 LiveKitWebRTC 的 `LKRTCVideoEncoderH264`。工厂声明的 H.264 参数包括 `profile-level-id = 42e01f` 和 `packetization-mode = 1`。预热路径先创建并填充像素缓冲，调用父类编码器，回调会识别并丢弃 `WarmupPicture`。正式启动时，代码比较宽高、模式和 `qpMax`，匹配可复用准备好的编码器并更新码率与帧率，失配则重新启动。这可以减少首次真实画面到达后才开始准备的工作，节约的毫秒数未知。〔D，A `0xbc876c–0xbc8c0c / 0xbc8ec4 / 0xbc975c–0xbc9870 / 0xbc9c30`〕
- **切屏。** `ExternalScreenFrame` 带有像素、`sei`、强制关键帧标志、显示代次和编码回调。显示代次改变时存在请求关键帧和重启编码器的分支。发送路径将时间转为纳秒，创建 `LKRTCVideoFrame`，再调用 `capturer:didCaptureVideoFrame:`。本机交帧、编码完成、服务端收到和模型看见是四个不同的时点。尚未确定采集时间戳在视频附加信息中的具体编码。〔D，A `0xbcab74–0xbcae5c / 0xbeb418–0xbeb564`〕
- **语音。** 一条主屏配置同时关闭系统声和麦克风采集，另一条 `SCStream` 单独启用麦克风并注册相应输出。后者出现的 `2 × 2` 尺寸和一秒画面间隔属于麦克风分支，不能用来描述屏幕清晰度。音频发送侧有 48 kHz、双声道、非交错 PCM 的格式检查，无法由此确定线上音频压缩格式。〔A `0x0b62ac / 0x09ed18–0x09eddc / 0xbe25f0–0xbe2630`〕

### 3.3 画面交出去后，本机还留了什么

提交画面时，会话会读取 `frameSubmissionFence.generation`。本机发送路径有提交前检查，返回后登记画面时还会校验采集时间界线和代次。一次重置可以递增代次、推进淘汰时间并清空旧记录。这给异步操作留了一种处理方式，即使旧任务稍后才返回，也能识别它属于上一批画面。〔A `0x38bf30–0x38bfc8 / 0xbeb508 / 0x38c384 / 0x29c438–0x29c498 / 0x29cd98–0x29ceb4`〕

`recentPictures` 维护最多 **1,024 条画面记录**，满时淘汰最早一条并更新 `retiredPictureNTP`。`Picture` 的字段是 `ntp`、`observation` 和可选的 `inspection`。其中 `observation` 包含当时的用户输入修订号、采集时间等信息。这个上限只适用于此处的记录数组，不能解读为内存中留了 1,024 张完整截图。〔F `0xe748c0 / 0xe75a74 / 0xe75cc4`，A `0x29c4dc–0x29c648`〕

## 4. 从命令到本机输入，再到回执

### 4.1 动作按批到达，按命令跟踪

`TransceiverPeer` 同时实现 WebRTC 的连接和数据通道代理。收到消息时，回调先检查会话状态，再取出数据并调用事件解码器，后续有向 `AsyncThrowingStream` 投递事件的路径。反方向有构造数据缓冲和调用 `sendData:` 的代码。以下列出能从客户端重建的结构，省略了可选字段和序列化细节，不能当作完整的服务端接口。〔D，A `0xbd1278 → 0xbd22f4 → 0xbd07b4 / 0xbd08cc / 0xbd6f58 / 0xbeae98`〕

| 环节 | 客户端证据 | 能确定的行为 |
| --- | --- | --- |
| 命令批次 | `computer.commands`、`batch_seq`、`updates`，会话维护 `nextBatch` | 检查期望批次，相等才加一。错序有明确错误分支。未确认服务端的重传策略 |
| 单条更新 | `Update` 有 `id`、`op`、可选采集时间和命令，`op` 有 `begin / delta / ready / cancelled` | 同一命令可分次更新。另有打字追加、预览和笔迹点集。无法据此推出每个增量都会立刻操作键鼠 |
| 本机排队 | `AppEventQueues` 的 `actions` 和 `writes` 是两条 Swift `AsyncStream` | 一条承载动作，另一条含记忆、附件和提交等事件。构建时分别使用 `bufferingOldest(1024)`、`bufferingOldest(272)`，有投递结果检查和队满错误路径。这是容量上限 |
| 动作内容 | `Command.Kind` 包含移动、点击、拖拽、滚动、按键、文本、等待，也包含框选、画布、笔迹、标签和清除标注 | 原生输入与屏上标注可使用同一套命令表示。`EngineCapture` 分别持有输入、绘图和笔迹对象 |

定位见 F `0xe8a810 / 0xe8aa08 / 0xe8aa84 / 0xe8ab90 / 0xe77e50 / 0xe78d10`，A `0xba3ed0 / 0x3905f8 → 0x29cefc / 0x37e7ec–0x37e898 / 0x37bed4 / 0x397e5c / 0x399f68`。动作流与画面记录数组恰好都有 1,024 这个常量，二者用途不同。

### 4.2 执行前，查命令依据的那一帧

这是本次调研对 JobApply 最有用的发现。**客户端既保留新画面，也能回查旧命令引用的具体画面。** 在需要画面依据的分支中，可以沿指令追到以下过程。

1. 命令更新里有可选的 `inputVideoCaptureNTPMilliseconds`。入队阶段 `0x39274c` 和执行阶段 `0x39f4b8` 都调用 `0x29c6c8`。
2. 查找函数的一条路径排除缺失、非正数、已落到淘汰界线之内的时间，再在 `recentPictures` 逐条按 `ntp` **精确相等**匹配。新图已经到达，并不意味着旧命令可以直接改用新图的坐标。〔A `0x29c7ac–0x29c868`〕
3. 执行处未取到所需记录，跳到过期分支，构造 `skipped / stale_context` 回执。另有当前显示器没有可用画面的分支。仅确认这些路径，不能推广到所有命令。〔A `0x39f4ec → 0x39f86c → 0x39f928 / 0x39a53c`〕

**用户接管与明确停止也能分开处理。** `UserInputInterruption` 区分指针、键盘、点击，记录修订号、恢复时间和需要新画面的界线。`PhysicalInputMonitor` 有按活动区分的静默期，`SessionSteering` 单独记录输入框编辑、菜单和修订状态。它们说明客户端具备区分这些情形的数据，未还原每条冲突规则或默认阈值。按[官方 Mac 使用说明](https://help.openai.com/en/articles/20001745-using-skydive-on-your-mac)，移动鼠标或键入可能暂时让出控制，部分动作仍可能继续，Stop 用于结束当前任务。〔D、F `0xe7481c–0xe74900 / 0xe76168 / 0xe7cc08`〕

### 4.3 报告动作结果，不用新画面代替回执

在本地执行分支，`DesktopInput` 依赖 `CommandExecutor`，`LocalCommandExecutor` 有 `send` 与 `sendKeyboard` 闭包。二进制中可定位到创建鼠标、滚轮、键盘事件和 `CGEventPost` 的调用。另有虚拟输入路由和远程执行相关类型，不能断言所有动作都经过同一个系统调用。〔M、D、F `0xe86c14 / 0xe87308`，A `0xad0b74 / 0xad98bc / 0xa98710 / 0xa964bc`〕

多条结果路径汇入同一个构造函数 `0x2992a4`，按 `command_id` 和 `status` 组织结果，再形成 `computer.command.results`。下表是看到的分支，非完整枚举。

| 回执 | 本机构造点 | 对调用方的含义 |
| --- | --- | --- |
| `succeeded` | `0x3a2f08` | 命令成功。字段是否填对仍需看页面结果 |
| `interrupted / user_input` | `0x3a2fbc` | 用户输入造成中断。不能假定之前的输入已撤销 |
| `skipped / stale_context` | `0x39f928`、`0x3a304c` | 依据已失效。应先重新观察 |
| `failed / invalid_command` | `0x39ec8c` | 命令本身无效。重发原命令无助于修正内容 |

另有 `computer.input.nack` 的构造路径。上述命令结果与视频交帧回调可以分别定位。仅凭这些构造点不能确认远端是否收到结果、收到后如何决定下一步。〔A `0x299414–0x29946c / 0x299974 / 0x299b60 / 0x29bfd8`〕

## 5. 哪些设计值得 JobApply 参考

**建议先让一批动作在没有新图时也能交代进度，再根据耗时决定要不要改变采集方式。** 以下是对当前代码的分析和可选方向，未变更 P-005 设计或任务状态。

### 先看一个能影响实际投递的例子

一批五个动作，第 3 步点开文件选择框。第 4 步开始前发现页面正被弹窗挡住。[ChromeVision.batch](../../backend/src/main/java/jobapply/tools/ChromeVision.java#L158) 会生成「已执行 3/5 步」的说明。但在同一文件的 [perform](../../backend/src/main/java/jobapply/tools/ChromeVision.java#L134) 中，若弹窗仍在，函数可能在截图前返回 `null`。进度说明原本依附于 [Frame.note](../../backend/src/main/java/jobapply/tools/BrowserSession.java#L29)，[无图分支](../../backend/src/main/java/jobapply/tools/BrowserFillTools.java#L143) 就只能给出暂未取得画面的提示。这是静态路径推演，尚未实机复现。

可直接借鉴本项目已有的 [macOS 动作回执](../../appbuild/macos/JobApply/DesktopWindow.swift#L195)。先保留已发出几步、在哪一步停下、停止原因，再附可选的观察结果。上述例子里理想的反馈是「已发出第 1–3 步，第 4–5 步未执行。文件选择框已打开，暂无新图」。模型就有依据先处理弹窗、重新观察，避免把前三步重做一遍。是否填对由下一次观察核验。

### 画面与命令各自保留什么

| 当前基础 | 可借鉴的最小变化 | 应保留的行为 |
| --- | --- | --- |
| [ChromeVision](../../backend/src/main/java/jobapply/tools/ChromeVision.java#L108) 已按目标和 `frame` 校验，批内特定步骤等 60 ms，普通输入或批尾通常再等 220 ms | 若等待占比高，按目标记住最近一份可用的脱敏画面与采集时间，优先取动作之后的合格画面。页面尚未更新时保留等待或重新观察的机会 | 首个新帧未必代表表单完成渲染。继续隔离每个岗位的标签页，只重取画面，不重放输入 |
| [DesktopCapture](../../appbuild/macos/JobApply/DesktopCapture.swift#L7) 按需截目标窗口，[DesktopTools](../../backend/src/main/java/jobapply/tools/DesktopTools.java#L138) 核对并消费最新 `frame`，[DesktopInput](../../appbuild/macos/JobApply/DesktopInput.swift#L261) 区分部分完成和未知 | 若要支持接管后继续，可把观察时的输入修订号与目标、帧号一起交给执行端。接管后旧坐标失效，继续前重新观察 | 保留用户显式恢复、当前窗口范围和既有隐私遮蔽。无需照搬整个桌面视频或远端时钟 |
| [AgentLoopEngine](../../backend/src/main/java/jobapply/harness/runtime/AgentLoopEngine.java#L89) 收完模型响应再顺序执行工具，按调用 ID 暂存图像。插话在轮间读取 | 先让本地观察能与页面变化重叠。若将来要边生成边执行，还需要模型协议给出可执行边界、取消语义和命令标识 | 界面文字增量不能直接当成可执行动作。每步继续执行现有提交限制和 C 级 `{KEY}` 规则，最终提交留给用户 |

### 怎样判断真的更快

`CommandTiming` 明列 `capture_to_ready_ms`、`ready_to_start_ms`、`execution_ms`。`AVASTiming.Stage` 还区分视频排队、首 token、提交、接受等阶段。它们为分段测量提供依据，未确认当前账号启用了哪些遥测。〔F `0xe8bab4 / 0xe74a98 / 0xe8a994`〕

若后续要评估 JobApply，可在**同一时钟**下按 `targetId / frame / callId / 步号` 关联以下时间点，只计时和记结果类别，不保存画面与填写内容。

| 耗时 | 在 JobApply 中如何近似测量 | 高时先排查 |
| --- | --- | --- |
| 画面到命令就绪 | 采集参考画面到拿到完整工具调用 | 图像处理、请求传输、模型等待和输出长度。该段包含多项开销 |
| 就绪到开始 | 完整调用可用到本步实际开始 | 前序步骤、队列、用户接管等待 |
| 执行 | 开始到本步输入结束 | 输入节奏、页面交互、桥接耗时 |
| 输入结束到可用新图 | 最后一步完成到拿到符合条件的新图，单列无图次数 | 固定等待、重绘、采集与遮蔽。这是建议给本项目加看的第四段 |

比较同一表单、同一起始状态下的整次耗时、各段中位数与 P95，同时看误填、重复输入、跳过和接管后的恢复。已有[交接记录](../dev-plans/P-005-handoff.md)里的从零填写与差异修补工作量不同，无法按轮数直接换算速度。[官方评测](https://openai.com/index/meet-skydive/)的 17 倍和 26 倍针对新信息出现到点击的反应时间，不能外推为 JobApply 整份申请的加速倍数。

## 6. 证据与复核方式

本次使用本机已安装的 REA 命令行。下表给出本次 Evidence ID，汇总视图采用父记录 ID。原始证据包和截取的发布代码未加入仓库。复查其他版本时先比对哈希，地址与压缩符号可能已变。

| 编号 | REA 操作与结果 | Evidence ID |
| --- | --- | --- |
| H | `inspect-plist`，ChatGPT 和 Skydive | `ev_adffe78d2084ca9ce45d953fc32dd526a4145db22cd1ecad7729510528837955`、`ev_2317b83a969475731a74cb1852b228237eef54aad9c585a0aab79cec4837d070` |
| M | `inspect-macho`，架构、依赖、导入和段表 | `ev_057698d921863a09b4e50141987d00751660b49d97e04cc7f57874001b3b2aee` |
| D | `inspect-native-dispatch-metadata`，类、协议、方法地址和成员名，另用 `demangle-swift` 核对类型名 | `ev_43cb65ca8e8b8566ccc211f85cda90a54929d8c6609c6be44944fcdc50c560d5`、`ev_3a15da07ba20941eb5a4e120f697e7c0e2d8179062612d4f82c2686ca5c67034` |
| J1 | `inspect-artifact`，宿主 `app.asar` 和 `webview.asar` 清单 | `ev_9b20aa9185801c4e1b7e6c54776f33b95e8d7f077fdbf73514adcd8d23d9399c`、`ev_a8ee6bfcf6f831ab1eeef79da6e5f0dc30b6bf1eaf447859b245aef1f5e5a2d6` |
| J2 | `analyze-javascript-application`，主进程成员整体受限，改用精确片段复核 | `ev_30d3714b0f5712ead1cdc00795e2b1c953984e8a3fea52849e96b0e59e9354cb`、`ev_afba4ae1fdcb2de6620aed8c0a5fd023e299a78a7c2fab609e60c87e8100985d` |
| J3 | `analyze-javascript-application`，侧栏入口 | `ev_a23ef46c8818f8ab8ef34d075465e52dcce650249c4bee00d99555ab74cb727c` |

**J 的范围。** `app.asar` 内 `.vite/build/early-bootstrap-916-9df7c52764eb9540.js` 的整文件哈希与清单一致。REA 记录 7 个外置伴随文件摘要冲突，按 `record-and-continue` 保留差异，未用它们作结论。整个 JS 成员分析触及别名状态上限，改取从 0 开始的字节区间 `[3451188, 3474955)`，覆盖 `eO5`、`eFr`、`eFm`，REA 访问 6,451 个语法节点。另人工核对原成员 `3753662` 附近的实例化逻辑，以及 `webview.asar` 内 `webview/assets/async/96686.93cdeb83d5.js` 的状态映射。局部分析无法覆盖全部运行时分派。

**F 和 A 是独立静态复核。** REA 调度元数据达到 20,000 条记录上限，部分 Swift 声明和成员偏移未解析。F 是按 M 的段表另读 `__swift5_fieldmd` 及其相对指针得到的类型与字段，标注十六进制**文件偏移**。A 是用 `otool`、`llvm-objdump`、导入表及 Objective-C 选择器复核的 ARM64 指令，标注值加 `0x100000000` 得到未滑移虚拟地址。它们不代表 REA 自动恢复了 Swift 源码。以下只读命令可从样本身份复核到一个具体的时间戳匹配分支。

```sh
export PATH="/opt/homebrew/bin:$PATH"
app=/Applications/ChatGPT.app/Contents/Resources/Skydive.app
bin="$app/Contents/MacOS/Skydive"
shasum -a 256 "$bin"
rea inspect-plist "$app" --json
rea inspect-macho "$bin" --json --filter-output normalized_result.uuid
rea inspect-native-dispatch-metadata "$bin" --max-records 20000 --json --filter-output evidence_id
xcrun llvm-objdump -d --start-address=0x10029c7ac --stop-address=0x10029c86c "$bin"
```

**仍未回答的问题。** 客户端足以解释采集节拍、本机编码准备、命令顺序和过期处理。实际协商参数、各模式的默认帧率、模型取帧策略、服务端推理并行度和各项优化对总耗时的贡献均未验证。不能从客户端的 WebRTC 实现推定普通模型 API 支持同样的实时会话。
