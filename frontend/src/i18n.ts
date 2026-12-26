import { useSyncExternalStore, type ReactNode } from "react";

// 界面语言（P-007 T01）：中英文写在一起，不建按键名查找的词典。选择记在 localStorage 的 jobapply:language，默认中文。
// 切换时 App 和 StorageGate 整体重新渲染，渲染中调用的 t() 都会取到新语言；页面不刷新、不重新挂载
export type Lang = "zh" | "en";

/** 写在模块顶层的文案：先存两种语言，显示时再用 t() 取。 */
export interface Text {
  zh: string;
  en: string;
}

const LANG_KEY = "jobapply:language";
const listeners = new Set<() => void>();
let lang: Lang = readLang();

function readLang(): Lang {
  try {
    return window.localStorage.getItem(LANG_KEY) === "en" ? "en" : "zh";
  } catch {
    return "zh";
  }
}

function apply(next: Lang) {
  lang = next;
  document.documentElement.lang = locale();
  listeners.forEach((listener) => listener());
}

/** 启动时调一次：设好 <html lang>，并跟随别的窗口里的切换。 */
export function initLang() {
  apply(readLang());
  window.addEventListener("storage", (e) => {
    if (e.key === LANG_KEY) {
      apply(readLang());
    }
  });
}

export function getLang(): Lang {
  return lang;
}

export function setLang(next: Lang) {
  try {
    window.localStorage.setItem(LANG_KEY, next);
  } catch {
    // 本地存储不可用：只在这次打开里有效
  }
  apply(next);
}

function subscribe(listener: () => void) {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

/** 当前语言，切换时重新渲染。只有 App、StorageGate 和语言选项需要订阅；把文案放进 useMemo 时也用它当依赖。 */
export function useLang(): Lang {
  return useSyncExternalStore(subscribe, getLang);
}

/** 取当前语言的文案；英文为空时显示中文。句子里夹着标签时两边都写成 JSX。 */
export function t(text: Text): string;
export function t(zh: string, en: string): string;
export function t(zh: ReactNode, en: ReactNode): ReactNode;
export function t(zh: ReactNode | Text, en?: ReactNode): ReactNode {
  if (typeof zh === "object" && zh !== null && "zh" in zh) {
    return t(zh.zh, zh.en);
  }
  return lang === "en" && en ? en : zh;
}

/** 按键取文案的模块级对照表：读哪一项就按当时的语言取，用法和普通对象一样。不要展开或在模块顶层先读出来，那样会定死成一种语言。 */
export function texts<K extends string>(map: Record<K, Text>): Readonly<Record<K, string>> {
  const out = {} as Record<K, string>;
  for (const key of Object.keys(map) as K[]) {
    Object.defineProperty(out, key, { enumerable: true, get: () => t(map[key]) });
  }
  return out;
}

/** 英文的数量加名词：plural(1, "job") → "1 job"，plural(3, "reply", "replies") → "3 replies"。 */
export function plural(n: number, one: string, other = `${one}s`): string {
  return `${n} ${n === 1 ? one : other}`;
}

/** 日期、数字格式用的 locale。 */
export function locale(): "zh-CN" | "en-US" {
  return lang === "en" ? "en-US" : "zh-CN";
}
