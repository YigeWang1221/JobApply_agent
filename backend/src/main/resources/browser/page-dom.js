// 共用的页面函数 DOM（传给 page.evaluate，在页面里执行）：按 input.op 做一件只读的事，或者返回一个元素给 Playwright 去点。
// 弹出层 = 可见的、position: fixed / absolute 的容器，里面有选项类元素（option、menuitem、treeitem、gridcell、li、td）；不按组件库的类名认。
// 「可见」照 Playwright 的规则：有大小、不是 visibility: hidden、不是 display: none；不看透明度（antd 3 淡入时 opacity 是 0）。
// 开着还是关着先看触发元素的 aria-expanded（op: 'open'），没有这个属性时才看弹出层可不可见。
// 日期面板（date*）、滚轮列（dateColumns）的月份解析只在这里有一份（monthOf）。
const DOM = (input) => {
  const shown = n => {
    if (!n || !n.isConnected || n.nodeType !== 1) return false;
    const b = n.getBoundingClientRect(), s = getComputedStyle(n);
    return b.width > 0 && b.height > 0 && s.visibility !== 'hidden' && s.display !== 'none';
  };
  const expandedOf = el => {
    if (!el || !el.isConnected) return null;
    const own = el.getAttribute('aria-expanded') !== null ? el : el.querySelector('[aria-expanded]');
    const box = own || el.closest('[role=combobox][aria-expanded],[aria-haspopup][aria-expanded]');
    const v = box ? box.getAttribute('aria-expanded') : null;
    return v === 'true' ? true : v === 'false' ? false : null;
  };
  const textOf = n => String(n.innerText || n.textContent || n.getAttribute('title') || '').replace(/\s+/g, ' ').trim();
  const OPTION = '[role=option],[role=menuitem],[role=menuitemradio],[role=menuitemcheckbox],[role=treeitem],[role=gridcell],li,td';
  const STRONG = '[role=option],[role=menuitem],[role=menuitemradio],[role=menuitemcheckbox],[role=treeitem],[role=gridcell]';
  const BAD = 'button,[role=button],input,textarea,select,a[href]';
  const floating = n => {
    for (let p = n.parentElement; p && p !== document.body && p !== document.documentElement; p = p.parentElement) {
      const pos = getComputedStyle(p).position;
      if (pos === 'fixed' || pos === 'absolute') return p;
    }
    return null;
  };
  const items = c => {
    const all = [...c.querySelectorAll(OPTION)].filter(o => shown(o) && !o.closest('thead'));
    return all.filter(o => !all.some(x => x !== o && o.contains(x))
      && !o.matches(BAD) && !o.querySelector('button,[role=button],input,textarea,select'));
  };
  const popups = (el, min) => {
    const out = [];
    const seen = new Set();
    let n = 0;
    for (const o of document.querySelectorAll(OPTION)) {
      if (++n > 4000) break;
      if (!shown(o)) continue;
      const c = floating(o);
      if (!c || seen.has(c)) continue;
      seen.add(c);
      if (!shown(c) || c.closest('header,nav') || (el && (c.contains(el) || el.contains(c)))) continue;
      const found = items(c);
      if (found.some(i => i.matches(STRONG)) || found.length >= (min || 1)) out.push(c);
    }
    for (const d of document.querySelectorAll('[role=dialog],[role=alertdialog],[role=listbox],[role=menu],[role=tree],[role=grid]')) {
      if (shown(d) && !out.some(c => c.contains(d) || d.contains(c)) && !(el && d.contains(el))) {
        const pos = getComputedStyle(d).position;
        const f = pos === 'fixed' || pos === 'absolute' ? d : floating(d);
        if (f && !out.includes(f) && !(el && f.contains(el))) out.push(f);
      }
    }
    return out.filter(c => !out.some(o => o !== c && o.contains(c)));
  };
  const columns = c => {
    const groups = [];
    for (const i of items(c)) {
      const parent = i.closest('ul,ol,[role=listbox],[role=menu],[role=tree],[role=group],[role=grid],table') || i.parentElement;
      let g = groups.find(x => x.parent === parent);
      if (!g) groups.push(g = {parent, items: []});
      g.items.push(i);
    }
    return groups;
  };
  const column = (c, level) => {
    const cols = columns(c);
    return cols.length === 0 ? null : cols[Math.min(level, cols.length - 1)];
  };
  const brief = n => n && {
    tag: n.tagName.toLowerCase(), role: n.getAttribute('role') || '', text: textOf(n).slice(0, 60),
    cls: String(typeof n.className === 'string' ? n.className : '').trim().slice(0, 80), position: getComputedStyle(n).position
  };
  const inputOf = el => el.matches('input,textarea') ? el : el.querySelector('input,textarea');
  // 月份解析只有这一份：「3月」「03」「三月」「十二月」「Mar」「March」都认成 1–12，认不出为 null（先去掉空白）
  const MONTHS = ['jan', 'feb', 'mar', 'apr', 'may', 'jun', 'jul', 'aug', 'sep', 'oct', 'nov', 'dec'];
  const ZH = ['一', '二', '三', '四', '五', '六', '七', '八', '九', '十', '十一', '十二'];
  const monthOf = raw => {
    const t = String(raw || '').replace(/\s+/g, '');
    let r = /^(\d{1,2})月$/.exec(t) || /^0?(\d{1,2})$/.exec(t);
    if (r && +r[1] >= 1 && +r[1] <= 12) return +r[1];
    r = /^([一二三四五六七八九十]{1,3})月$/.exec(t);
    if (r && ZH.indexOf(r[1]) >= 0) return ZH.indexOf(r[1]) + 1;
    const i = MONTHS.indexOf(t.slice(0, 3).toLowerCase());
    return i >= 0 && /^[a-z]{3,9}\.?$/i.test(t) ? i + 1 : null;
  };
  const named = t => !/^\d+$/.test(String(t || '').replace(/\s+/g, ''));
  const dayOf = t => { const r = /^(\d{1,2})日?$/.exec(String(t || '').trim()); return r && +r[1] >= 1 && +r[1] <= 31 ? +r[1] : null; };
  // 日期面板：格子、头部文字、表的种类（day / month / year / decade）、头部显示的年月
  const STOP = /^(确定|确认|提交|完成|ok|confirm|submit|done|今天|此刻|现在|today|now|清除|清空|clear)$/i;
  const hit = n => {
    const r = n.getBoundingClientRect();
    const t = document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2);
    return !!t && (t === n || n.contains(t) || t.contains(n));
  };
  const top = list => { const h = list.filter(hit); return h.length ? h : list; };
  const panelOf = p => {
    const cells = top([...p.querySelectorAll('td,[role=gridcell]')].filter(c => shown(c) && !c.closest('thead')
      && !c.querySelector('td,[role=gridcell]')));
    const header = top([...p.querySelectorAll('*')].filter(n => shown(n) && !n.closest('td,[role=gridcell],thead,tfoot')
      && n.children.length === 0 && textOf(n)));
    const hasInView = cells.some(c => /in-view/.test(String(c.className)));
    const off = c => hasInView && !/in-view/.test(String(c.className)) || /(^|[\s_-])(prev|next|last|old|new|other|outside|disabled)(-month|-year|-decade)?([\s_-]|$)|is-disabled|not-in-view|out-of-range/i
      .test(String(c.className) + ' ' + String(c.parentElement && c.parentElement.className))
      && !/in-view/.test(String(c.className))
      || c.getAttribute('aria-disabled') === 'true';
    const texts = cells.map(textOf);
    const kind = (() => {
      if (texts.filter(t => /^\d{4}\s*[-–~]\s*\d{4}$/.test(t)).length >= 3) return 'decade';
      if (texts.filter(t => /^\d{4}\s*年?$/.test(t)).length >= 6) return 'year';
      if (texts.filter(t => monthOf(t) !== null && named(t)).length >= 12) return 'month';
      if (texts.filter(t => /^\d{1,2}$/.test(t)).length >= 28) return 'day';
      if (cells.length <= 16 && texts.filter(t => monthOf(t) !== null).length >= 12) return 'month';
      return 'unknown';
    })();
    let year = null, month = null;
    for (const n of header) {
      const t = textOf(n);
      const r = /(\d{4})\s*年?\s*(?:[-/.]?\s*(\d{1,2})\s*月?)?$/.exec(t);
      if (r && year === null && !/\d{4}\s*[-–~]\s*\d{4}/.test(t)) { year = +r[1]; if (r[2]) month = +r[2]; continue; }
      if (month === null && named(t) && monthOf(t) !== null) month = monthOf(t);
    }
    for (const s of [...p.querySelectorAll('select')].filter(shown)) {
      const o = (s.selectedOptions && s.selectedOptions[0]) || s.options[s.selectedIndex];
      const t = o ? String(o.label || o.text || o.value || '').trim() : '';
      if (year === null && /^\d{4}\s*年?$/.test(t)) { year = parseInt(t, 10); continue; }
      if (month === null && monthOf(t) !== null) month = monthOf(t);
    }
    return {cells, header, texts, kind, year, month, off};
  };
  const clean = n => n && !STOP.test(textOf(n)) ? n : null;
  const optionIs = (o, part, want) => {
    const t = String(o.label || o.text || o.value || '');
    if (part === 'year') return parseInt(t, 10) === want || parseInt(o.value, 10) === want;
    return monthOf(t) === want || monthOf(o.value) === want;
  };
  // 滚轮面板的一列是年、月还是日
  const partOf = texts => {
    const list = texts.map(t => String(t).trim());
    const years = list.filter(t => /^\d{4}年?$/.test(t)).length;
    const months = list.filter(t => /月$/.test(t.replace(/\s+/g, '')) || (monthOf(t) !== null && named(t))).length;
    const days = list.filter(t => dayOf(t) !== null).length;
    if (years >= 1 && years >= months && years >= days) return 'year';
    if (months >= 1 && months >= days) return 'month';
    if (days >= 1) return 'day';
    return null;
  };
  const {op, el, pre, popup, level} = input;
  switch (op) {
    case 'trigger': {
      const field = inputOf(el);
      return {
        native: el.tagName === 'SELECT',
        multiple: !!el.multiple,
        options: el.tagName === 'SELECT' ? [...el.options].map(o => ({label: o.label, value: o.value, disabled: o.disabled})) : [],
        expanded: expandedOf(el) === true,
        name: el.getAttribute('aria-label') || (el.labels && el.labels[0] ? textOf(el.labels[0]) : '')
          || (field && field.getAttribute('placeholder')) || textOf(el).slice(0, 40),
        editable: !!field && !field.readOnly && !field.disabled && field.type !== 'hidden' && shown(field)
      };
    }
    case 'popups': return popups(el);
    case 'popup': {
      const old = pre || [];
      const ids = [el.getAttribute('aria-controls'), el.getAttribute('aria-owns')].filter(Boolean)
        .flatMap(v => v.split(/\s+/));
      for (const id of ids) {
        const t = document.getElementById(id);
        if (t && shown(t) && items(t).length) return floating(t) && !floating(t).contains(el) ? floating(t) : t;
      }
      const now = popups(el).filter(c => !old.includes(c));
      return now.length ? now[now.length - 1] : null;
    }
    case 'open': {
      const ex = expandedOf(el);
      return ex !== null ? ex : !!popup && shown(popup);
    }
    case 'level': {
      const col = popup && shown(popup) ? column(popup, level) : null;
      const cols = popup && shown(popup) ? columns(popup).length : 0;
      return {columns: cols, texts: col ? col.items.map(textOf) : []};
    }
    case 'item': {
      const col = popup && shown(popup) ? column(popup, level) : null;
      const i = col ? col.items[input.index] : null;
      return i && textOf(i) === input.text ? i : null;
    }
    case 'scroll': {
      const col = popup && shown(popup) ? column(popup, level) : null;
      if (!col) return false;
      for (let s = col.items[0]; s && s !== popup.parentElement; s = s.parentElement) {
        const st = getComputedStyle(s);
        if (s.scrollHeight > s.clientHeight + 4 && /auto|scroll/.test(st.overflowY)) {
          if (input.top) { const moved = s.scrollTop > 0; s.scrollTop = 0; return moved; }
          const before = s.scrollTop;
          s.scrollTop = before + Math.max(40, s.clientHeight * 0.8);
          return s.scrollTop > before;
        }
      }
      return false;
    }
    case 'colRect': {
      const col = popup && shown(popup) ? column(popup, level) : null;
      const n = col && (col.parent || col.items[0]);
      if (!n) return null;
      const b = n.getBoundingClientRect();
      if (b.width <= 0 || b.height <= 0) return null;
      return {x: b.left + b.width / 2, y: b.top + b.height / 2, height: b.height};
    }
    case 'dateColumns': {
      // 滚轮面板最多三列：每列的文字、认出的年/月/日、每项的月份和日（交给脚本比较，脚本自己不解析月份）
      const cols = popup && shown(popup) ? columns(popup).slice(0, 3) : [];
      return cols.map((c, index) => {
        const n = c.parent || c.items[0];
        const b = n ? n.getBoundingClientRect() : {left: 0, top: 0, width: 0, height: 0};
        const texts = c.items.map(textOf);
        return {texts, part: partOf(texts), index, months: texts.map(monthOf), days: texts.map(dayOf),
          x: b.left + b.width / 2, y: b.top + b.height / 2, height: b.height};
      });
    }
    case 'dateView': {
      const v = panelOf(popup);
      return {kind: v.kind, year: v.year, month: v.month, cells: v.texts.slice(0, 60),
        inView: v.cells.filter(c => !v.off(c)).map(textOf), header: v.header.map(textOf).slice(0, 12),
        confirm: [...popup.querySelectorAll('button,a,[role=button],span')].some(b => shown(b)
          && /^(确定|确认|完成|ok|confirm|done)$/i.test(textOf(b)))};
    }
    case 'dateCell': {
      const v = panelOf(popup);
      const want = input.want;
      const i = v.cells.findIndex(c => !v.off(c) && (input.kind === 'month' ? monthOf(textOf(c)) === want
        : input.kind === 'decade' ? (() => { const r = /^(\d{4})\D+(\d{4})$/.exec(textOf(c)); return r && +r[1] <= want && want <= +r[2]; })()
        : input.kind === 'year' ? parseInt(textOf(c), 10) === want : textOf(c) === String(want)));
      return i >= 0 ? clean(v.cells[i]) : null;
    }
    case 'dateLabel': {
      const v = panelOf(popup);
      const n = v.header.find(h => input.part === 'year' ? /\d{4}/.test(textOf(h)) && !/\d{4}\s*[-–~]\s*\d{4}/.test(textOf(h))
        : monthOf(textOf(h)) !== null && !/^\d{4}/.test(textOf(h)));
      return clean(n && (n.closest('button,a,[role=button]') || n));
    }
    case 'dateArrow': {
      const all = top([...popup.querySelectorAll('button,a,[role=button],i,span')].filter(n => shown(n)
        && !n.closest('td,[role=gridcell]') && !STOP.test(textOf(n))));
      const desc = n => (String(n.className) + ' ' + (n.getAttribute('aria-label') || '') + ' ' + (n.getAttribute('title') || '')
        + ' ' + textOf(n)).toLowerCase();
      const dir = input.dir < 0 ? /prev|上一|前一|left|«|‹/ : /next|下一|后一|right|»|›/;
      const big = /year|super|decade|century|d-arrow|double|«|»|年/;
      const found = all.filter(n => dir.test(desc(n)) && (input.big ? big.test(desc(n)) : !big.test(desc(n))));
      let n = found[0];
      if (!n) {
        const box = popup.getBoundingClientRect();
        const band = all.filter(x => {
          const r = x.getBoundingClientRect();
          return r.top + r.height / 2 <= box.top + Math.max(64, box.height * 0.35);
        });
        const side = band.filter(x => {
          const r = x.getBoundingClientRect();
          return input.dir < 0 ? r.left < box.left + box.width * 0.35 : r.right > box.left + box.width * 0.65;
        });
        n = side.sort((a, b) => a.getBoundingClientRect().width - b.getBoundingClientRect().width)[0];
      }
      return n ? (n.closest('button,a,[role=button]') || n) : null;
    }
    case 'dateHeaderSelect': {
      for (const s of [...popup.querySelectorAll('select')].filter(shown)) {
        if ([...s.options].some(o => optionIs(o, input.part, input.want))) return s;
      }
      return null;
    }
    case 'dateHeaderOption': {
      const o = [...el.options].find(x => optionIs(x, input.part, input.want));
      return o && el.value !== o.value ? o.value : null;
    }
    case 'dateInput': {
      return [...popup.querySelectorAll('input')].find(i => shown(i) && !i.readOnly && !i.disabled) || null;
    }
    case 'scrollItem': {
      const col = popup && shown(popup) ? column(popup, level) : null;
      const i = col ? col.items[input.index] : null;
      if (!i || textOf(i) !== input.text) return false;
      i.scrollIntoView({block: 'center'});
      return true;
    }
    case 'search': {
      const a = document.activeElement;
      const ok = n => n && n.matches('input,textarea') && !n.readOnly && !n.disabled && shown(n);
      if (ok(a)) return a;
      const f = inputOf(el);
      if (ok(f)) return f;
      const inPopup = popup ? [...popup.querySelectorAll('input')].find(ok) : null;
      return inPopup || null;
    }
    case 'shown': {
      const f = inputOf(el);
      const v = f && f.value ? f.value : '';
      return (v || textOf(el)).slice(0, 200);
    }
    case 'inspect': {
      const t = el.matches('input,textarea,select') || el.isContentEditable ? el
        : (el.closest('label') && el.closest('label').control) || el;
      const tag = t.tagName.toLowerCase();
      const fillable = tag === 'textarea' || t.isContentEditable
        || (tag === 'input' && !/^(checkbox|radio|file|submit|button|reset|image|hidden)$/i.test(t.type || ''));
      return {tag, type: t.getAttribute('type') || '', role: el.getAttribute('role') || '',
        readonly: !!t.readOnly || t.getAttribute('aria-readonly') === 'true',
        disabled: !!t.disabled || t.getAttribute('aria-disabled') === 'true', nativeSelect: tag === 'select', fillable};
    }
    case 'diagnose': {
      el.scrollIntoView({block: 'center', inline: 'center'});
      const r = el.getBoundingClientRect();
      const visible = shown(el);
      const x = r.left + r.width / 2, y = r.top + r.height / 2;
      const inViewport = visible && x >= 0 && y >= 0 && x < innerWidth && y < innerHeight;
      const top = inViewport ? document.elementFromPoint(x, y) : null;
      const covered = !!top && top !== el && !el.contains(top);
      let layer = null;
      for (let n = top; covered && n && n !== document.body; n = n.parentElement) {
        const p = getComputedStyle(n).position;
        if (p === 'fixed' || p === 'sticky') { layer = n; break; }
      }
      const target = brief(el);
      const field = inputOf(el);
      target.type = el.getAttribute('type') || '';
      target.readonly = !!(field && field.readOnly) || el.getAttribute('aria-readonly') === 'true';
      target.disabled = !!el.disabled || !!(field && field.disabled) || el.getAttribute('aria-disabled') === 'true';
      target.nativeSelect = el.tagName === 'SELECT';
      target.expanded = el.getAttribute('aria-expanded') || '';
      target.haspopup = el.getAttribute('aria-haspopup') || '';
      return {visible, inViewport, covered, target, cover: covered ? brief(top) : null, layer: brief(layer),
        popups: popups(el, 2).slice(0, 3).map(brief)};
    }
  }
  return null;
};
