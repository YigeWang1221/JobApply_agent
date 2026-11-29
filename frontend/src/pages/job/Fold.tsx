import { useState, type ReactNode } from "react";
import { Icon } from "../../chat/icons";

// 右栏的一块（C023-E）：一行折叠头（箭头 + 标题 + 一行状态 / 计数），下面是内容。level 2 是块里的第二层。
// remember 给了时，用户点过的开 / 合记在 localStorage（每块一个键）；数据决定默认值的子层不记
const FOLD_KEY = "jobapply.jobPanel.fold.";

export function Fold({ title, meta, open: initial, remember, level = 1, variant, children }: {
  title: ReactNode;
  meta?: ReactNode;
  open: boolean;
  remember?: string;
  level?: 1 | 2;
  variant?: "action";
  children: ReactNode;
}) {
  const [open, setOpen] = useState(() => {
    if (remember) {
      try {
        const saved = localStorage.getItem(FOLD_KEY + remember);
        if (saved !== null) {
          return saved === "1";
        }
      } catch {
        // 读不到就用默认
      }
    }
    return initial;
  });
  const toggle = () => {
    const next = !open;
    setOpen(next);
    if (remember) {
      try {
        localStorage.setItem(FOLD_KEY + remember, next ? "1" : "0");
      } catch {
        // 记不住也照常开合
      }
    }
  };
  return (
    <section className={`fold l${level}${variant ? ` fold-${variant}` : ""}${open ? " open" : ""}`}>
      <button type="button" className="foldhead" aria-expanded={open} onClick={toggle}>
        <span className={`chev${open ? " open" : ""}`}><Icon name="chevron" size={12} /></span>
        <span className="foldtitle">{title}</span>
        {meta !== undefined && meta !== null && meta !== "" && <span className="foldmeta">{meta}</span>}
      </button>
      {open && <div className="foldbody">{children}</div>}
    </section>
  );
}
