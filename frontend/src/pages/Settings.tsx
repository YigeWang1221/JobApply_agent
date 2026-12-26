import { useEffect, useRef, useState, type MouseEvent } from "react";
import { closeSettings, replaceRoute, type SettingsTab } from "../route";
import { Icon, type IconName } from "../chat/icons";
import { t, texts, type Text } from "../i18n";
import { shell } from "../shell";
import Assets from "./Assets";
import CheckSettings from "./CheckSettings";
import GeneralSettings from "./GeneralSettings";
import ModelSettings from "./ModelSettings";
import PersonalSettings from "./PersonalSettings";
import RagSettings from "./RagSettings";
import SkillSettings from "./SkillSettings";
import StorageLocationSettings from "./StorageLocation";
import ToolCallSettings from "./ToolCallSettings";
import UsageSettings from "./UsageSettings";
import WebSearchSettings from "./WebSearchSettings";
import WorkerSettings from "./WorkerSettings";

type Sub = "models" | "run" | "personal" | "data";

// 「模型」标签内的子页签（C025）：模型 / 运行 / 敏感信息 / 经验检索与数据位置
const SUBS: [Sub, Text][] = [
  ["models", { zh: "模型", en: "Models" }], ["run", { zh: "运行", en: "Runs" }],
  ["personal", { zh: "敏感信息", en: "Sensitive info" }],
  ["data", { zh: "经验检索与数据位置", en: "Experience search & data location" }],
];

const SUB_KEY = "jobapply.settings.sub";

function storedSub(): Sub {
  try {
    const value = localStorage.getItem(SUB_KEY);
    return SUBS.some(([id]) => id === value) ? (value as Sub) : "models";
  } catch {
    return "models";
  }
}

// 「运行」子页：同时申请（C012）、工具调用上限（C018）、Skill 管理（P-002）。新的运行类设置卡片加在这里
function RunSettings() {
  return (
    <>
      <WorkerSettings />
      <ToolCallSettings />
      <CheckSettings />
      <SkillSettings />
    </>
  );
}

// 设置浮窗左侧的分类（P-004）：通用、模型（C004-A，子页签见上）、Web Search（T05）、资料（原件、来源、整理与确认、
// 事实与画像）、用量（P-002）
const TABS: [SettingsTab, IconName][] = [
  ["general", "gear"], ["models", "think"], ["search", "web"], ["profile", "file"], ["usage", "monitor"],
];

const TITLES: Record<SettingsTab, string> = texts({
  general: { zh: "通用", en: "General" },
  models: { zh: "模型", en: "Models" },
  search: { zh: "Web Search", en: "Web Search" },
  profile: { zh: "资料", en: "Profile" },
  usage: { zh: "用量", en: "Usage" },
});

// 设置（P-004 改为类 ChatGPT 的悬浮窗口）：半透明遮罩上的居中模态框，左边竖排分类、右边内容（内容多时在框里滚动）。
// 仍是 #/settings/<分类> 路由；Esc、点遮罩、右上角 × 都关掉，回到打开前那一页（App 在下面照常渲染它）
export default function Settings({ tab }: { tab: SettingsTab }) {
  const [sub, setSub] = useState<Sub>(storedSub);
  const body = useRef<HTMLDivElement>(null);
  const dialog = useRef<HTMLDivElement>(null);
  // 遮罩上按下、又在遮罩上松开才算点遮罩（在框里拖选文字拖到外面松手不关）
  const downOnBack = useRef(false);

  function choose(next: Sub) {
    setSub(next);
    try {
      localStorage.setItem(SUB_KEY, next);
    } catch {
      // 记不住也照常切换
    }
  }

  // Esc 关闭；框里另有确认框（.dialogback）开着时让那个框先处理，不连带关掉设置
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== "Escape" || e.defaultPrevented || document.querySelector(".dialogback")) {
        return;
      }
      closeSettings();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  // 打开时把焦点放进框里（Tab 键从框里开始走）；换分类时内容回到顶部
  useEffect(() => {
    dialog.current?.focus();
  }, []);
  useEffect(() => {
    body.current?.scrollTo({ top: 0 });
  }, [tab]);

  return (
    <div className="settings-back"
      onMouseDown={(e) => { downOnBack.current = e.target === e.currentTarget; }}
      onMouseUp={(e) => {
        if (downOnBack.current && e.target === e.currentTarget) {
          closeSettings();
        }
        downOnBack.current = false;
      }}>
      <div ref={dialog} className="settings-modal" role="dialog" aria-modal="true" aria-label={t("设置", "Settings")} tabIndex={-1}>
        <nav className="settings-nav" role="tablist" aria-orientation="vertical" aria-label={t("设置分类", "Settings categories")}>
          <div className="settings-nav-title" onMouseDown={dragWindow}>{t("设置", "Settings")}</div>
          {TABS.map(([id, icon]) => (
            <button key={id} role="tab" aria-selected={tab === id} className={tab === id ? "active" : ""}
              onClick={() => replaceRoute({ kind: "settings", tab: id })}>
              <Icon name={icon} size={15} />{TITLES[id]}
            </button>
          ))}
        </nav>
        <div className="settings-main">
          <div className="settings-head" onMouseDown={dragWindow}>
            <h2>{TITLES[tab]}</h2>
            <button className="iconbtn settings-close" title={t("关闭（Esc）", "Close (Esc)")} aria-label={t("关闭设置", "Close settings")} onClick={closeSettings}>
              <Icon name="cross" size={16} />
            </button>
          </div>
          <div ref={body} className="settings-body">
            {tab === "general" ? <GeneralSettings />
              : tab === "models" ? (
                <>
                  <nav className="subtabs" role="tablist">
                    {SUBS.map(([id, label]) => (
                      <button key={id} role="tab" aria-selected={sub === id} className={sub === id ? "active" : ""}
                        onClick={() => choose(id)}>
                        {t(label)}
                      </button>
                    ))}
                  </nav>
                  {sub === "models" && <ModelSettings />}
                  {sub === "run" && <RunSettings />}
                  {sub === "personal" && <PersonalSettings />}
                  {sub === "data" && <><RagSettings /><StorageLocationSettings /></>}
                </>
              ) : tab === "search" ? <WebSearchSettings />
              : tab === "usage" ? <UsageSettings /> : <Assets />}
          </div>
        </div>
      </div>
    </div>
  );
}

// macOS 融合标题栏下浮窗盖住了顶部拖拽区：在框的标题空白处按下也能拖动窗口
function dragWindow(e: MouseEvent<HTMLElement>) {
  if (e.button === 0 && shell.available() && e.target === e.currentTarget) {
    shell.startDrag();
  }
}
