function (args, words) {
  // 每次只处理一个控件。复杂面板由模型根据画面操作。
  let pending;
  const matches = (value, zh, en) => {
    const text = value.normalize('NFKC').toLowerCase().replace(/\s+/g, ' ');
    const compact = text.replaceAll(' ', '');
    return zh.some(word => compact.includes(word))
      || new RegExp('(?:^|[^\\p{L}\\p{N}])(?:' + en.join('|') + ')', 'u').test(text);
  };
  const hard = value => matches(value, words.hardZh, words.hardEn);
  const caption = el => [el.innerText, el.title, el.getAttribute('aria-label'), el.getAttribute('alt'),
    el.matches('input[type=button],input[type=submit]') ? el.value : '',
    ...Array.from(el.labels || [], label => label.innerText),
    ...(el.getAttribute('aria-labelledby') || '').split(/\s+/).map(id => document.getElementById(id)?.innerText)
  ].filter(Boolean).join(' ');
  const safe = el => {
    const control = el.control || el;
    if (control.matches(':disabled,[aria-disabled=true],embed,object,input[type=image]')) return false;
    const label = caption(el) + (control === el ? '' : ' ' + caption(control));
    const name = control.matches('input[type=submit]') && !control.value ? 'Submit' : label;
    const around = el.closest('dialog,[role=dialog],[role=alertdialog]');
    return !hard(name) && !(matches(name, words.confirmZh, words.confirmEn) && around && hard(caption(around)));
  };
  const editable = el => !el.matches(':disabled,[aria-disabled=true],[aria-readonly=true]') && !el.readOnly &&
    (el.isContentEditable || el.matches('textarea') ||
      (el.matches('input') && ['text','search','tel','url','email','number'].includes(el.type)));
  const allowed = () => {
    const {kind, el, x, y} = pending;
    if (!el.isConnected || window !== window.top) return false;
    if (kind === 'replace') return document.activeElement === el && editable(el);
    const hit = document.elementFromPoint(x, y);
    if (!hit || !el.contains(hit) || !safe(el) || !safe(hit)) return false;
    // 图标和内嵌文案随控件一起检查。不能从大容器的中心点误点另一个按钮。
    for (let node = hit; node && node !== document.body; node = node.parentElement) {
      if (!node.matches('button,a[href],[role=button],[role=link],label,input,[onclick]')) continue;
      if (!safe(node)) return false;
      if (node !== el && el.contains(node) && node !== el.control &&
          node.matches('button,a[href],[role=button],[role=link],input[type=button]')) return false;
    }
    return true;
  };
  const tap = el => {
    el.scrollIntoView({block: 'center', inline: 'nearest', behavior: 'instant'});
    const r = el.getBoundingClientRect();
    const x = (Math.max(0, r.left) + Math.min(innerWidth, r.right)) / 2;
    const y = (Math.max(0, r.top) + Math.min(innerHeight, r.bottom)) / 2;
    pending = {kind: 'tap', el, x, y};
    return allowed() ? {kind: 'tap', x, y} : {kind: 'blocked'};
  };
  const replace = el => {
    if (!editable(el)) return {kind: 'blocked'};
    el.focus();
    pending = {kind: 'replace', el};
    if (!allowed()) return {kind: 'blocked'};
    if (el.isContentEditable) {
      const range = document.createRange();
      range.selectNodeContents(el);
      const selection = getSelection();
      selection.removeAllRanges();
      selection.addRange(range);
    } else el.select();
    return {kind: 'replace'};
  };
  const field = this.matches('input,textarea,select') || this.isContentEditable ? this
    : this.closest('label')?.control || this;
  const checked = () => field.checked ?? (field.getAttribute('aria-checked') === 'true');
  const setValue = value => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set.call(field, value);
    field.dispatchEvent(new Event('input', {bubbles: true, composed: true}));
    field.dispatchEvent(new Event('change', {bubbles: true}));
    return {kind: 'done', verified: field.isConnected && field.value === value};
  };
  const prepare = () => {
    if (!this.isConnected || window !== window.top || field.matches(':disabled,[aria-disabled=true]'))
      return {kind: 'blocked'};
    switch (args.action) {
      case 'click': return tap(this);
      case 'textbox': return replace(field);
      case 'checkbox':
      case 'radio': {
        const role = args.action;
        if (!field.matches('input[type=' + role + '],[role=' + role + ']') ||
            role === 'checkbox' && !['true','false'].includes(args.value)) return {kind: 'blocked'};
        if (checked() === (args.value !== 'false')) return {kind: 'done', verified: true};
        if (role === 'radio' && args.value === 'false') return {kind: 'blocked'};
        return tap(this);
      }
      case 'slider':
        if (!field.matches('input[type=range]') || !args.value.trim() || !Number.isFinite(Number(args.value)))
          return {kind: 'blocked'};
        return setValue(args.value);
      case 'date': {
        if (!field.matches('input[type=date],input[type=month],input[type=datetime-local]') || field.readOnly)
          return {kind: 'visual'};
        const [year, month, day] = args.date.split('-');
        if (!month || !day && field.type !== 'month') return {kind: 'incomplete'};
        const value = year + '-' + month.padStart(2, '0') + (field.type === 'month' ? '' : '-' + day.padStart(2, '0'))
          + (field.type === 'datetime-local' ? 'T00:00' : '');
        const probe = field.cloneNode(false);
        probe.value = value;
        return probe.value === value ? setValue(value) : {kind: 'invalid'};
      }
      case 'select': {
        if (!field.matches('select')) return {kind: 'visual'};
        const options = [...field.options].filter(o => !o.matches(':disabled'));
        const normalize = s => s.normalize('NFKC').trim().toLowerCase();
        const match = args.values.map(v => options.filter(o => normalize(o.label) === normalize(v)));
        if (!match.length || !field.multiple && match.length > 1 || match.some(m => m.length !== 1))
          return {kind: 'options', options: options.slice(0, 50).map(o => o.label)};
        const wanted = new Set(match.flat());
        for (const o of field.options) o.selected = wanted.has(o);
        field.dispatchEvent(new Event('input', {bubbles: true, composed: true}));
        field.dispatchEvent(new Event('change', {bubbles: true}));
        return {kind: 'done', verified: field.isConnected && [...field.options].every(o => o.selected === wanted.has(o))};
      }
      default: return {kind: 'blocked'};
    }
  };
  return {prepare, allowed, checked};
}
