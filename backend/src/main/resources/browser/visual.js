// 本帧的画面遮蔽、操作前底线检查与用户介入计数。只返回遮蔽矩形和检查结果，输入由 CDP 发送。
(words => {
  const url = location.href;
  const matches = (zh, en) => {
    const english = en.length ? new RegExp('(?:^|[^\\p{L}\\p{N}])(?:' + en.join('|') + ')', 'u') : null;
    return value => {
      if (!value) return false;
      const text = String(value).normalize('NFKC').toLowerCase().replace(/\s+/g, ' ');
      const compact = text.replaceAll(' ', '');
      return zh.some(word => compact.includes(word)) || (english ? english.test(text) : false);
    };
  };
  const hard = matches(words.hardZh, words.hardEn);
  const confirm = matches(words.confirmZh, words.confirmEn);
  const classC = matches(words.cZh, words.cEn);
  const secretWord = /密码|验证码|密钥|口令|password|passcode|one[-_ ]?time[-_ ]?code|verification code|api[ _-]?key|access[ _-]?token|secret/i;
  const sensitiveWord = text => !!text && (classC(text) || secretWord.test(text));

  const fieldSelector = 'input,textarea,select,[contenteditable=true],[contenteditable=""],[role=textbox],' +
    '[role=combobox],[role=checkbox],[role=radio],[role=switch],[role=spinbutton],[role=listbox]';
  const interactiveSelector = 'button,a[href],[role=button],[role=link],input,select,textarea,label,' +
    '[role=option],[role=menuitem],[role=tab],[role=checkbox],[role=radio],[role=combobox]';

  const labelledBy = el => (el.getAttribute('aria-labelledby') || '').split(/\s+/)
    .map(id => id && document.getElementById(id)?.innerText).filter(Boolean);

  const directLabels = el => [
    ...Array.from(el.labels || [], l => l.innerText),
    el.getAttribute('aria-label'),
    ...labelledBy(el),
    el.getAttribute('placeholder'),
    el.title,
    (el.getAttribute('name') || '').replace(/[-_]/g, ' '),
    el.getAttribute('autocomplete'),
    el.closest('fieldset')?.querySelector(':scope > legend')?.innerText
  ].filter(Boolean).join(' ').trim();

  const privateField = el => {
    if (!el || el.nodeType !== 1) return false;
    const target = el.control || el;
    if (target.matches('input[type=password]')) return true;
    if (!target.matches(fieldSelector)) return false;
    if (sensitiveWord(directLabels(target))) return true;
    return el !== target && sensitiveWord(el.innerText);
  };

  const bounds = rect => [rect.left, rect.top, rect.right, rect.bottom];
  const visible = r => r.width > 0 && r.height > 0 && r.right > 0 && r.bottom > 0 && r.left < innerWidth && r.top < innerHeight;

  // 仅遮蔽密码框与直接标签命中 C 级/密码词的表单控件矩形，保持页面其余内容清晰可读。
  const prepare = () => {
    if (!document.body) return null;
    const masks = [];
    for (const el of document.querySelectorAll(fieldSelector)) {
      if (!el.matches('input[type=password]') && !privateField(el)) continue;
      const style = getComputedStyle(el);
      if (style.display === 'none' || style.visibility === 'hidden') continue;
      const rect = el.getBoundingClientRect();
      if (visible(rect)) masks.push(bounds(rect));
    }
    const docHeight = Math.max(document.documentElement?.scrollHeight || 0, document.body.scrollHeight || 0, innerHeight);
    return {width: innerWidth, height: innerHeight, scrollY: Math.round(scrollY), scrollHeight: Math.round(docHeight), masks};
  };

  // 全页概览用：返回文档总宽高与文档坐标下的脱敏矩形。
  const prepareFull = () => {
    if (!document.body) return null;
    const docWidth = Math.max(document.documentElement?.scrollWidth || 0, document.body.scrollWidth || 0, innerWidth);
    const docHeight = Math.max(document.documentElement?.scrollHeight || 0, document.body.scrollHeight || 0, innerHeight);
    const sx = scrollX, sy = scrollY;
    const masks = [];
    for (const el of document.querySelectorAll(fieldSelector)) {
      if (!el.matches('input[type=password]') && !privateField(el)) continue;
      const style = getComputedStyle(el);
      if (style.display === 'none' || style.visibility === 'hidden') continue;
      const rect = el.getBoundingClientRect();
      if (rect.width > 0 && rect.height > 0) {
        masks.push([rect.left + sx, rect.top + sy, rect.right + sx, rect.bottom + sy]);
      }
    }
    return {
      width: Math.round(docWidth), height: Math.round(docHeight),
      viewWidth: innerWidth, viewHeight: innerHeight,
      scrollX: Math.round(sx), scrollY: Math.round(sy),
      masks
    };
  };

  const controlName = el => {
    if (!el || el.nodeType !== 1) return '';
    const submitValue = el.matches('input[type=submit]')
      ? (el.value || 'Submit')
      : el.matches('input[type=button],input[type=reset]') ? el.value : '';
    const isContainer = el.matches('html,body,form,main,section,article')
      || (!el.matches(interactiveSelector) && !!el.querySelector('button,input,form'));
    return [
      isContainer ? '' : el.innerText,
      el.getAttribute('aria-label'),
      ...labelledBy(el),
      el.title,
      el.getAttribute('alt'),
      submitValue
    ].filter(Boolean).join(' ').trim();
  };

  const check = (action, x, y) => {
    if (location.href !== url) return 'stale';
    if (action === 'move' || action === 'scroll') return 'ok';
    if (action === 'type' || action === 'key') {
      const active = document.activeElement;
      if (active && (active.matches('input[type=password]') || privateField(active))) {
        return 'rejected';
      }
      return 'ok';
    }
    const hit = document.elementFromPoint(x, y);
    if (!hit) return 'stale';
    const el = hit.closest(interactiveSelector) || hit;
    const linked = el.control || el;
    if (linked.matches('input[type=password]') || privateField(linked) || privateField(el)) {
      return 'rejected';
    }
    // 普通输入类控件点击仅用于聚焦或展开，不会直接提交。
    const nonSubmitInput = linked.matches('textarea,select,[contenteditable=true],[contenteditable=""],[role=textbox],[role=spinbutton]')
      || (linked.matches('[role=combobox]') && !linked.matches('button,a[href]'))
      || (linked.matches('input') && !['submit', 'button', 'image', 'reset'].includes(linked.type));
    if (nonSubmitInput) return 'ok';

    const parts = [controlName(el)];
    if (linked !== el) parts.push(controlName(linked));
    if (hit !== el && hit !== linked) parts.push(controlName(hit));
    const name = parts.filter(Boolean).join(' ').trim();
    if (hard(name)) return 'rejected';
    const dialog = el.closest('dialog,[role=dialog],[role=alertdialog]');
    if (dialog && confirm(name)) {
      const dialogText = [dialog.innerText, dialog.getAttribute('aria-label'), ...labelledBy(dialog)]
        .filter(Boolean).join(' ');
      if (hard(dialogText)) return 'rejected';
    }
    return 'ok';
  };

  // 用户介入（P-006 T02）：观察之后页面上出现的真人点按、按键、滚轮记一笔；系统自己发 CDP 输入的那一小段（ours）不算。
  let userInput = 0;
  let ours = false;
  const inputKinds = ['pointerdown', 'keydown', 'wheel'];
  const onUser = e => { if (e.isTrusted && !ours) userInput++; };
  for (const kind of inputKinds) addEventListener(kind, onUser, {capture: true, passive: true});
  const dispose = () => { for (const kind of inputKinds) removeEventListener(kind, onUser, {capture: true}); };
  const idle = () => { ours = false; };
  const checkStep = (action, x, y) => {
    if (userInput > 0) return 'user';
    const status = check(action, x, y);
    if (status === 'ok') ours = true;
    return status;
  };

  return {prepare, prepareFull, check: checkStep, idle, dispose};
})
