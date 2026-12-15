# 开发边界

这里记录本项目不允许跨越的底线。边界变了就改本文件，并在 [`docs/dev-plans/changelog.md`](docs/dev-plans/changelog.md)（或当前任务记录）留一条。

## 不替用户点最终提交
- 最终提交永远由用户本人在本机 Chrome 里完成；硬提交词按钮、文本框 Enter / `submit: true` / 空格提交由程序拦截。
- 允许模型使用坐标点击和通用鼠标控制，包括移动、点击、双击、拖拽和滚动。所有鼠标操作都必须遵守最终提交限制。
- 不向模型开放执行任意 JS 的工具。

## 密钥与 C 级明文不外泄
- `storage/settings/.env`、`storage/settings/personal.env` 及任何 `.env*` / 密钥文件，代理不读、不改、不建；验证只看变量名、行数或退出码。
- 密钥、令牌、连接串及 C 级字段明文不进 Git、源码、提示词、模型请求、日志、事件、报告和文档；`{KEY}` 占位符只在发给浏览器填表那一刻替换。
- 本地真实模型 / 真实浏览器调试仅在用户监控下手动执行，不进入 `mvn -B clean verify`。

## 外部边界
- 参考仓库（`../Eco_Agent/`、`../OpenMAIC/`、`../deepagents/`、`../deep-agents-ui/`、`../langgraphjs/`、`~/.hermes/hermes-agent`）与 `~/Desktop/remote_drop/` 只读不复制、不改文件、不读密钥/配置/日志，写入 `docs/` 时抽象化。
- 未经用户当次指令，不替用户注册或登录第三方账号、不发邮件、不修改本仓库以外的项目。

## 协作边界
- 一步只完成用户点名的那一件事；没写进当次任务的需求不擅自追加；代理不代替用户宣布验收。
- 没跑过的验证在 `dev-tree.md` / `docs/dev-plans/changelog.md` 写「未运行」，不改写成通过。
