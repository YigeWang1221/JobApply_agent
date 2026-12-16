# jobapply.config

## 模块职责

集中管理 Spring Bean 装配、YAML 配置属性绑定、多协议 LLM `ChatModel` 工厂与热重载注册表、ChatGPT 订阅额度（SIWC OAuth + Responses API）认证与推理适配，以及桌面端生命周期与存储根目录解析。

## 文件 / 子包地图

| 文件 | 职责 |
| --- | --- |
| `ApplicationConfiguration.java`、`SettingsConfiguration.java`、`ImportConfiguration.java`、`RagConfiguration.java` | Spring `@Configuration`：按功能域装配运行时、设置页、资料导入与经验检索 Bean |
| `StorageProperties.java`、`StorageLocation.java` | 绑定 `jobapply.storage.*`，按「命令行/环境变量 → `app.yaml` → 默认」解析并只读检查 storage 根目录 |
| `BrowserProperties.java`、`BrowserMcpProperties.java` | 绑定 `jobapply.browser` 的 Chrome CDP 端点与超时，以及 `jobapply.browser.mcp` 的 Playwright MCP 命令、参数和脚本。开发版与桌面版共用端点，桌面版使用包内 Node |
| `ApiProperties.java`、`HarnessProperties.java`、`ImportProperties.java`、`SearchProperties.java`、`WebProperties.java` | 绑定 `jobapply.api/harness/import/search/web` 配置记录 |
| `ModelFactory.java`、`ModelRegistry.java`、`ModelPresets.java`、`ModelCatalogClient.java` | 多提供方 `ChatModel` 工厂（`openai`/`anthropic`/`chatgpt`）、按用途缓存与热替换 `reload()`、厂商预设表与模型目录拉取 |
| `ModelSettingsService.java`、`PersonalSettingsService.java`、`ConnectionTester.java`、`SettingsException.java` | 模型与敏感信息设置编排、带测试工具的连通性验证、语义化设置异常（404/409/502） |
| `ChatGptAuth.java`、`ChatGptAccessTokens.java`、`ChatGptIdToken.java` | ChatGPT SIWC OAuth 浏览器授权、本地回调、token 刷新与 `id_token` JWKS（RS256/ES256）校验 |
| `ChatGptResponsesChatModel.java`、`ChatGptResponsesOptions.java`、`NonTransientAiException.java` | 基于 OpenAI Responses API（SSE `store:false, stream:true`）的 ChatGPT 套餐模型实现与不可重试错误；`call()` 收完再解析，`stream()` 边收边发正文 / 思考摘要分片（P002-T03） |
| `GeminiThoughtSignatures.java`、`OpenCodeSession.java` | OkHttp 拦截器：为 Gemini 补全/缓存工具调用 `thought_signature`、为 OpenCode 注入 `x-opencode-session` |
| `OpenBrowser.java`、`ShellWatch.java`、`package-info.java` | 桌面端就绪后打开浏览器、macOS Swift 外壳标准输入关闭时自动退出后端、包说明 |

## 核心对外接口 / 入口

- `ApplicationConfiguration.browserSession` 从 `ComputerUseSettingsFile` 读取开关。默认关闭时沿用 Playwright MCP，开启时投递只用直连 Chrome 的 Computer Use。只有连接 Playwright 时才生成 MCP 启动脚本，`spring.ai.mcp.client.enabled=false` 避免 Spring 自动连接和注册客户端工具。
- `ModelFactory.create(Endpoint, Duration)` / `withTools(Endpoint, List<ToolCallback>)`：显式传入 `baseUrl`、`apiKey`、`headers`、`thinking` 与 `chatGptTokens` 构建独立 `ChatModel`。
- `ModelRegistry`：`main()`、`auxiliaryOrMain()`、`forUsage(String)`、`reload()`，按 `models.yaml` 延迟构建模型并在设置保存后热替换；`contextWindow(String usage)`（P-002）返回 `assignments.<用途>.context_window` 覆盖值，没写时按模型名取 `ModelPresets.contextWindow`（含 `deepseek-v4` = 512k、`gpt-5`/`gpt-6` = 400k，认不出为 `DEFAULT_CONTEXT_WINDOW = 128_000`）。设置页「模型」可选填写或清空 `contextWindow`（`0` 显式清空回退默认，未传时由 `ModelSettingsService.keepWindow` 沿用已有覆盖值）。
- `ChatGptAuth`：实现 `ChatGptAccessTokens`，提供浏览器授权启动、状态轮询、登出与自动刷新令牌。
- `StorageLocation.resolve(ConfigurableEnvironment, StorageProperties)`：启动时确定 `storage/` 根目录与 `needsChoice` 状态。

## 关键不变量与注意事项

- **工具画面（P-005）**：主模型需支持看图与调用工具。OpenAI 和 Anthropic 走 Spring AI 的 `UserMessage.getMedia()`，ChatGPT Responses 经 `userItem` 生成 `input_image`。带画面请求失败时，`ModelFactory.observationError` 对回显图片数据的异常仅返回简要说明。为避免原始回显先写入日志，关闭 `AnthropicChatModel` 自带的重复日志，保留 JobApply 错误反馈。
- **Web Search（P-004 T05）**：`ApplicationConfiguration.webSearch` 用 `WebSearchSettingsFile`（`persistence`）的 `provider` / `key` 两个回调构造 `WebSearch`，每次搜索前读，设置改了立即生效；`SearchProperties` 只剩 `searxng-url`（Brave key 也改在设置里填，`.env` 的 `BRAVE_API_KEY` 与同名环境变量继续认）。
- **启动零副作用**：`ApplicationConfiguration`、`SettingsConfiguration`、`ImportConfiguration`、`RagConfiguration` 在应用启动时不连接 Chrome、不读写 `storage/`（未选数据目录时不建立默认文件夹）、不预创建 `ChatModel` 或下载 RAG 模型。
- **禁止 SDK 隐式回退环境变量**：`ModelFactory.create` 必须显式传入 `baseUrl` 与 `apiKey`（本地模型传 `""` 而非 `null`），避免 Spring AI SDK 回退读取进程 `OPENAI_API_KEY`/`ANTHROPIC_BASE_URL`；`withTools` 必须显式设置 `model` 防止合并选项时被 SDK 默认模型名覆盖。
- **ChatGPT SIWC 与 Responses 约束**：`ChatGptResponsesChatModel` 固定 `store:false`、`stream:true` 且忽略 `temperature`/`maxTokens`/`topP`；`system` 消息合入 `instructions`；通过内存 LRU 表按工具调用 ID 补回加密推理项（`reasoning.encrypted_content`）。
- **主循环流式（P002-T03）**：`withTools(ChatModel, …)` 在调用线程上把 `x-opencode-session` 写进单次请求头（OpenAI `customHeaders`、Anthropic `httpHeaders`），因为异步流式请求的拦截器跑在 SDK 线程上拿不到 `ScopedValue`；`GeminiThoughtSignatures` 对 `text/event-stream` 响应边转交边复制，读到流尾时按 `choices[].delta.tool_calls` 记签名。
- **思考强度与签名适配**：`ModelFactory.thinkingBody` 仅在 `openai` 格式下针对 `deepseek`（`thinking.type` + `reasoning_effort`）与 `gemini`（`reasoning_effort`）注入 `extraBody`，`chatgpt` 格式发 `reasoning.effort`；`GeminiThoughtSignatures` 仅拦截 `generativelanguage.googleapis.com` 并回填签名或占位符 `skip_thought_signature_validator`。

## 验证命令

在 `backend/` 目录执行：

```bash
JAVA_HOME=/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home mvn -B clean test
```
