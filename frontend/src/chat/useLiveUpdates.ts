import { useEffect, useRef, useState } from "react";
import type { Activity } from "../api";
import { eventsUrl, subscribe, type Connection, type LiveEvent } from "./eventStream";

const COALESCE_MS = 250;
// 保底：通知丢了只影响延迟。只在页面上有东西在跑时才查，不是主路径
const SAFETY_POLL_MS = 30000;
// 断开超过这么久才在页面上提示「重新连接中」
const RECONNECT_HINT_MS = 3000;

export type LiveScope = { session: string } | { job: string };

// 一段流式回复（P002-T03）：一次模型调用推来的正文和思考。settled：这次调用已经收完、落盘了（收到这一页自己的
// activity / step / message / status，或 caught_up / reset），等下一次重读拿到持久化的消息时再拿掉，不闪、不重复
export interface StreamSegment {
  id: number;
  text: string;
  thinking: string;
  settled: boolean;
}

// Session 页 / 申请工作台怎么拿到新内容（C006-fix 第 1 节）：订阅 /api/events?session= 或 ?job=。
// activity 直接用（只认这一页自己的）；delta 拼进流式气泡（只认这一页自己的，不重读）；其它事件合并成一次重新读取；
// caught_up（接上了，可能漏过东西）和 reset（后端重启）也重读
export function useLiveUpdates(scope: LiveScope, running: boolean, reload: () => Promise<void>) {
  const [activity, setActivity] = useState<Activity | null | undefined>(undefined);
  const [streaming, setStreaming] = useState<StreamSegment[]>([]);
  // 流式段的真相放在这里（同步可读），每次改完交一份给界面
  const segmentsRef = useRef<StreamSegment[]>([]);
  const [reconnecting, setReconnecting] = useState(false);
  const reloadRef = useRef(reload);
  useEffect(() => {
    reloadRef.current = reload;
  }, [reload]);

  const sessionId = "session" in scope ? scope.session : null;
  const jobId = "job" in scope ? scope.job : null;
  const url = eventsUrl(scope);

  useEffect(() => {
    let timer: number | undefined;
    let hint: number | undefined;
    let nextId = 1;
    const show = (next: StreamSegment[]) => {
      segmentsRef.current = next;
      setStreaming(next);
    };
    // 重读开始时已经收完的段：重读回来后，持久化的消息已经在视图里，这些段和新视图同一次渲染里拿掉
    const refetch = () => {
      window.clearTimeout(timer);
      timer = window.setTimeout(() => {
        const done = new Set(segmentsRef.current.filter((s) => s.settled).map((s) => s.id));
        void reloadRef.current().then(() => {
          if (done.size > 0) {
            show(segmentsRef.current.filter((s) => !done.has(s.id)));
          }
        }, () => undefined);
      }, COALESCE_MS);
    };
    const settle = () => {
      const segments = segmentsRef.current;
      if (segments.some((s) => !s.settled)) {
        show(segments.map((s) => s.settled ? s : { ...s, settled: true }));
      }
    };
    const append = (kind: "text" | "thinking", text: string) => {
      const segments = segmentsRef.current;
      const last = segments[segments.length - 1];
      if (last && !last.settled) {
        show([...segments.slice(0, -1),
          kind === "text" ? { ...last, text: last.text + text } : { ...last, thinking: last.thinking + text }]);
      } else {
        show([...segments, { id: nextId++, text: kind === "text" ? text : "", thinking: kind === "thinking" ? text : "",
          settled: false }]);
      }
    };
    const onEvent = (event: LiveEvent) => {
      // Session 页只认 Session 自己的循环（没有 job）；它启动的申请线程的事件不算这一页的
      const mine = jobId ? event.job === jobId : event.session === sessionId && !event.job;
      if (event.type === "delta") {
        if (mine) {
          if (event.kind === "restart") {
            show(segmentsRef.current.filter((s) => s.settled));
          } else if ((event.kind === "text" || event.kind === "thinking") && event.text) {
            append(event.kind, event.text);
          }
        }
        return;
      }
      if (event.type === "activity") {
        if (mine) {
          setActivity(event.activity ?? null);
          // 开始新一次模型调用、开始执行工具或结束：上一次调用的回复已经落盘
          settle();
        }
        return;
      }
      if (event.type === "caught_up" || event.type === "reset") {
        // 以重读回来的视图为准
        setActivity(undefined);
        settle();
      } else if (mine && (event.type === "step" || event.type === "message" || event.type === "status")) {
        settle();
      }
      refetch();
    };
    const onState = (state: Connection) => {
      window.clearTimeout(hint);
      if (state === "open") {
        setReconnecting(false);
      } else {
        hint = window.setTimeout(() => setReconnecting(true), RECONNECT_HINT_MS);
      }
    };
    const unsubscribe = subscribe(url, onEvent, onState);
    return () => {
      window.clearTimeout(timer);
      window.clearTimeout(hint);
      unsubscribe();
      setReconnecting(false);
      segmentsRef.current = [];
      setStreaming([]);
    };
  }, [url, sessionId, jobId]);

  useEffect(() => {
    if (!running) {
      return;
    }
    const timer = window.setInterval(() => void reloadRef.current(), SAFETY_POLL_MS);
    return () => window.clearInterval(timer);
  }, [running]);

  // 不在跑时推送给的 activity 和流式段作废，免得停止后还显示「正在…」或半截回复（这时视图里已经是落盘的消息）
  useEffect(() => {
    if (!running) {
      setActivity(undefined);
      segmentsRef.current = [];
      setStreaming([]);
    }
  }, [running]);

  return { activity, streaming, reconnecting };
}

// 侧栏、全局 / Project Dashboard：订阅全局 /api/events（整个应用共用一条连接），台账或状态变了就重读；
// 另留一个很慢的保底刷新
const GLOBAL_COALESCE_MS = 500;
const GLOBAL_SAFETY_MS = 60000;

export function useGlobalChanges(reload: () => Promise<void> | void) {
  const reloadRef = useRef(reload);
  useEffect(() => {
    reloadRef.current = reload;
  }, [reload]);

  useEffect(() => {
    let timer: number | undefined;
    const unsubscribe = subscribe(eventsUrl(), (event) => {
      if (event.type === "changed" || event.type === "status" || event.type === "caught_up" || event.type === "reset") {
        window.clearTimeout(timer);
        timer = window.setTimeout(() => void reloadRef.current(), GLOBAL_COALESCE_MS);
      }
    });
    const safety = window.setInterval(() => void reloadRef.current(), GLOBAL_SAFETY_MS);
    return () => {
      window.clearTimeout(timer);
      window.clearInterval(safety);
      unsubscribe();
    };
  }, []);
}
