// 运行中发消息的方式（P-004）：插话（steer，C010：Agent 下一步就看到）或排队（queue：等本轮运行结束后作为新消息发出）。
// 选择记在 localStorage 的 jobapply.interjectMode（"steer" | "queue"，缺省 "steer"）；设置「通用」页读写同一个键作为默认值
export type InterjectMode = "steer" | "queue";

export const INTERJECT_MODE_KEY = "jobapply.interjectMode";

export function readInterjectMode(): InterjectMode {
  try {
    return localStorage.getItem(INTERJECT_MODE_KEY) === "queue" ? "queue" : "steer";
  } catch {
    return "steer";
  }
}

export function writeInterjectMode(mode: InterjectMode) {
  try {
    localStorage.setItem(INTERJECT_MODE_KEY, mode);
  } catch {
    // 存不下（隐私模式等）时只在这次页面里生效
  }
}
