import { ApiError, errorText } from "../../api";
import { t } from "../../i18n";
import { checkedTime } from "../../status";

// 申请工作台各块共用的常量和小函数（P-003 E 从 JobPage.tsx 拆出）

// 中断（应用重启前还在跑）和等你一样：回复后接着做。排队和在跑一样：能停止、不能回复
export const WAITING = new Set(["waiting_user", "ready", "failed", "interrupted"]);

// 事件时间（C023-A）：本地时间，中文 MM-DD HH:mm，英文 Dec 26, 14:05，不显示 ISO 串；解析不了就原样
export function shortTime(at: string): string {
  return checkedTime(at);
}

// 409（线程正在运行、浏览器被别的 Job 占着）、400（例如回答了 C 级问题）都把后端的原话显示出来
export function describe(error: unknown): string {
  if (error instanceof ApiError) {
    return t(`${error.status}：${error.message}`, `${error.status}: ${error.message}`);
  }
  return errorText(error);
}
