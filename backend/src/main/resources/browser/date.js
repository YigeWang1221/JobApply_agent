// 设一个日期（YYYY-MM-DD / YYYY-MM / YYYY），返回结构化结果（status / how / verified / panel）。
// 原生 date / month 框直接设 ISO 值；能键入的框按占位符格式键入再 Tab；只读的框点开面板：面板里有输入框就键入，头部有原生
// 年 / 月 select 就直接切，否则点头部年份 / 月份切表、点不动就一步一次翻页，再点日期格；滚轮多列面板按列滚动后点击。
// 只点面板里的格子、头部的年月和翻页箭头，不点确定、今天、清除；要到日却只给了年月时翻到那个月、不点日期、关上面板，返回 need_day。
// jobapply:date
const deadline = Date.now() + 15000;
const pause = ms => new Promise(r => setTimeout(r, ms));
const m = /^(\d{4})(?:-(\d{1,2}))?(?:-(\d{1,2}))?$/.exec(String(args.date).trim());
if (!m) return {status: 'bad_date'};
const y = +m[1], mo = m[2] ? +m[2] : null, d = m[3] ? +m[3] : null;
const pad = n => String(n).padStart(2, '0');
const digits = s => String(s || '').replace(/\D+/g, ' ').trim().split(' ').filter(Boolean).map(Number);
const matches = s => {
  const n = digits(s);
  const yi = n.indexOf(y);
  if (yi < 0) return false;
  const rest = n.filter((v, i) => i !== yi);
  return (mo === null || rest.includes(mo)) && (d === null || rest.filter(v => v !== mo || mo === d).includes(d));
};
const target = await page.locator(args.target).elementHandle({timeout: 3000});
const field = (await target.evaluateHandle(el => el.matches('input,textarea') ? el : el.querySelector('input'))).asElement();
const readBack = async () => field ? field.evaluate(i => i.value) : target.evaluate(el => el.innerText || '');
const fieldInfo = field ? await field.evaluate(i => ({type: (i.type || '').toLowerCase(), readonly: i.readOnly,
  disabled: i.disabled, placeholder: i.getAttribute('placeholder') || '', value: i.value})) : null;
if (fieldInfo && fieldInfo.disabled) return {status: 'disabled'};
if (fieldInfo && ['date', 'month', 'datetime-local', 'week'].includes(fieldInfo.type)) {
  if (fieldInfo.type !== 'month' && d === null) return {status: 'need_day', how: 'native'};
  if (mo === null) return {status: 'need_month'};
  const iso = fieldInfo.type === 'month' ? y + '-' + pad(mo) : y + '-' + pad(mo) + '-' + pad(d)
    + (fieldInfo.type === 'datetime-local' ? 'T00:00' : '');
  await field.fill(iso, {timeout: 3000});
  return {status: 'set', how: 'native', verified: matches(await readBack())};
}
const format = (sample) => {
  const s = String(sample || '');
  const r = /(yyyy|YYYY)(.*?)(mm|MM)(?:(.*?)(dd|DD))?(.*)$/.exec(s);
  if (r) {
    let out = y + r[2];
    if (mo === null) return null;
    out += pad(mo);
    if (r[5]) { if (d === null) return null; out += r[4] + pad(d); }
    return out + (r[6] && !/[a-z]/i.test(r[6]) ? r[6] : '');
  }
  const v = /^(\d{4})(\D+)(\d{1,2})(?:(\D+)(\d{1,2}))?(\D*)$/.exec(s);
  if (v && mo !== null && (!v[5] || d !== null)) return y + v[2] + pad(mo) + (v[5] ? v[4] + pad(d) : '') + v[6];
  return null;
};
const pre = await page.evaluateHandle(DOM, {op: 'popups', el: target});
const findPanel = async (ms) => {
  for (const end = Date.now() + ms; Date.now() < Math.min(end, deadline); await pause(100)) {
    const h = (await page.evaluateHandle(DOM, {op: 'popup', el: target, pre})).asElement();
    if (h) return h;
  }
  return null;
};
// 只给了年月、框却要到日（占位符或现有值带日）：不键入半个日期，去面板翻到那个月再返回 need_day
const dayMissing = mo !== null && d === null && !!fieldInfo
  && (/dd/i.test(fieldInfo.placeholder) || /^\d{4}\D+\d{1,2}\D+\d{1,2}/.test(fieldInfo.value));
let typedTried = false;
if (fieldInfo && !fieldInfo.readonly && !dayMissing) {
  const text = format(fieldInfo.placeholder) || format(fieldInfo.value)
    || (mo === null ? String(y) : y + '-' + pad(mo) + (d === null ? '' : '-' + pad(d)));
  await field.click({timeout: 3000});
  await field.fill('', {timeout: 2000});
  await page.keyboard.type(text, {delay: 20});
  await page.keyboard.press('Tab');
  await pause(300);
  if (matches(await readBack())) return {status: 'set', how: 'typed', verified: true};
  typedTried = true;
}
let panel = await findPanel(200);
if (!panel) {
  await (field || target).click({timeout: 3000});
  panel = await findPanel(3000);
}
if (!panel) panel = (await page.evaluateHandle(DOM, {op: 'popup', el: target, pre: []})).asElement();
if (!panel) return dayMissing ? {status: 'need_day', how: 'none'} : {status: 'no_panel', typedTried};
const panelOpen = () => page.evaluate(DOM, {op: 'open', el: field || target, popup: panel});
// 滚轮面板（年 / 月 / 日分列滚动）：列的划分和月份、日的解析都在 DOM 里，这里只比较数字
const loadColumns = async () => await page.evaluate(DOM, {op: 'dateColumns', popup: panel}) || [];
const overlayColumns = async (v) => {
  if (v && v.kind !== 'unknown' && v.kind !== 'columns') return v;
  const cols = await loadColumns();
  if (cols.length < 1 || cols.length > 3) return v;
  if (!cols.some(c => c.part === 'year' || c.part === 'month' || c.part === 'day')) return v;
  return Object.assign({}, v, {kind: 'columns', cells: cols.flatMap(c => c.texts).slice(0, 60)});
};
const view = () => page.evaluate(DOM, {op: 'dateView', popup: panel});
// 面板刚出现时可能还在淡入、格子还没渲染：每 100 毫秒看一次，最多约 1.2 秒，认出是哪种表就马上往下走
const viewNow = async () => {
  let v = await view();
  for (const end = Date.now() + 1200; v.kind === 'unknown' && Date.now() < Math.min(end, deadline);) {
    await pause(100);
    v = await view();
  }
  return overlayColumns(v);
};
const get = async (o) => (await page.evaluateHandle(DOM, {popup: panel, ...o})).asElement();
// need_day 时把面板关上（按一次 Escape）：开着的面板常盖住日期框，问完用户再设完整日期时点不开它
const closePanel = async () => {
  if (await panelOpen()) {
    const focus = (await get({op: 'dateInput'})) || field || target;
    await focus.focus().catch(() => {});
    await page.keyboard.press('Escape');
    for (const end = Date.now() + 600; Date.now() < end && (await panelOpen());) await pause(100);
  }
  return !(await panelOpen());
};
let startKind = null;
const inner = await get({op: 'dateInput'});
if (inner && mo !== null) {
  const ph = await inner.evaluate(i => i.getAttribute('placeholder') || i.value || '');
  const text = format(ph);
  if (text) {
    await inner.fill('', {timeout: 2000});
    await inner.focus();
    await page.keyboard.type(text, {delay: 20});
    await pause(300);
  }
}
const click = async (h) => { await h.click({timeout: 3000}); await pause(200); };
// 面板头部有原生年 / 月 select 时直接切过去
const selectHeader = async (part, want) => {
  if (want === null) return false;
  const h = await get({op: 'dateHeaderSelect', part, want});
  if (!h) return false;
  const picked = await page.evaluate(DOM, {op: 'dateHeaderOption', el: h, part, want});
  if (picked === null || picked === undefined) return false;
  await h.selectOption(picked);
  await pause(200);
  return true;
};
const numbersOf = (col, part) => col.texts.map((t, i) => part === 'year' ? parseInt(t, 10)
  : part === 'month' ? (col.months[i] || parseInt(t, 10)) : col.days[i]);
const pickColumn = async (part, wantNum) => {
  if (wantNum === null || wantNum === undefined) return true;
  let dir = null;
  for (let round = 0; round < 40 && Date.now() < deadline; round++) {
    const cols = await loadColumns();
    const col = cols.find(c => c.part === part) || cols[{year: 0, month: 1, day: 2}[part]];
    if (!col) return false;
    const nums = numbersOf(col, part);
    const index = nums.indexOf(wantNum);
    if (index >= 0) {
      const hit = col.texts[index];
      await page.evaluate(DOM, {op: 'scrollItem', popup: panel, level: col.index, index, text: hit});
      const h = (await page.evaluateHandle(DOM, {op: 'item', popup: panel, level: col.index, index, text: hit})).asElement();
      if (h) {
        await h.click({timeout: 3000});
        await pause(150);
        return true;
      }
    }
    const known = nums.filter(n => Number.isFinite(n) && n > 0);
    const cur = known.length ? known[Math.floor(known.length / 2)] : null;
    if (dir === null) dir = (cur !== null && wantNum < cur) ? -1 : 1;
    await page.mouse.move(col.x, col.y);
    await page.mouse.wheel(0, dir * Math.max(160, col.height * 0.7));
    await pause(150);
    const after = await loadColumns();
    const next = after.find(c => c.part === part) || after[col.index];
    const grew = next && next.texts.some(t => !col.texts.includes(t));
    if (!grew && round === 2) dir = -dir;
  }
  return false;
};
let last = null;
let labelDead = false;
for (let step = 0; step < 40 && Date.now() < deadline; step++) {
  if (!(await panelOpen())) {
    const value = await readBack();
    return {status: matches(value) ? 'set' : 'closed', how: startKind === 'columns' ? 'wheel' : 'panel',
      verified: matches(value)};
  }
  const now = await viewNow();
  last = now;
  if (startKind === null) startKind = now.kind;
  let h = null;
  if (now.kind !== 'columns' && mo !== null && (now.year !== y || now.month !== mo)) {
    const yChanged = now.year !== y && await selectHeader('year', y);
    const mChanged = now.month !== mo && await selectHeader('month', mo);
    if (yChanged || mChanged) {
      const after = await viewNow();
      if (after.year !== now.year || after.month !== now.month || after.kind !== now.kind) continue;
    }
  }
  if (now.kind === 'columns') {
    await pickColumn('year', y);
    if (mo !== null) await pickColumn('month', mo);
    const hasDay = (await loadColumns()).some(c => c.part === 'day');
    if (d === null && hasDay) return {status: 'need_day', how: 'wheel', closed: await closePanel()};
    if (d !== null && hasDay) await pickColumn('day', d);
    const after = await view();
    const value = await readBack();
    return {status: after.confirm ? 'needs_confirm' : matches(value) ? 'set' : (await panelOpen() ? 'open' : 'closed'),
      how: 'wheel', verified: matches(value)};
  }
  if (now.kind === 'day') {
    if (mo === null) {
      h = await get({op: 'dateLabel', part: now.year === y ? 'month' : 'year'});
    } else if (now.year === y && now.month === mo) {
      // 要到日的面板只给了年月：已经翻到那个月，不点任何日期，关上面板，交回模型去问用户是哪一天
      if (d === null) return {status: 'need_day', how: 'panel', closed: await closePanel()};
      h = await get({op: 'dateCell', kind: 'day', want: d});
      if (!h) break;
      await click(h);
      if (!(await panelOpen())) continue;
      const after = await view();
      const value = await readBack();
      return {status: after.confirm ? 'needs_confirm' : matches(value) ? 'set' : 'open', how: 'panel',
        verified: matches(value)};
    } else {
      // 先点头部的年 / 月切到年份表、月份表；点了视图不变（头部点不动）就一步一次翻页：年份不对翻年，年份对了翻月
      if (!labelDead) {
        h = await get({op: 'dateLabel', part: now.year === y ? 'month' : 'year'});
        if (h) {
          await click(h);
          const after = await viewNow();
          if (after.kind !== now.kind || after.year !== now.year || after.month !== now.month) continue;
          labelDead = true;
        }
      }
      h = await get({op: 'dateArrow', dir: now.year === y ? mo - now.month : y - now.year, big: now.year !== y});
    }
  } else if (now.kind === 'month') {
    if (now.year === y || now.year === null) {
      if (mo === null) break;
      h = await get({op: 'dateCell', kind: 'month', want: mo});
      if (!h) break;
      await click(h);
      // 面板一开始是日期表（要到日的控件），是系统自己切到月份表的：点了月份会回到日期表，接着走
      if (d === null && startKind !== 'day') {
        const open = await panelOpen();
        const after = open ? await view() : null;
        const value = await readBack();
        return {status: after && after.confirm ? 'needs_confirm' : matches(value) ? 'set' : open ? 'open' : 'closed',
          how: 'panel', verified: matches(value)};
      }
      continue;
    } else if (Math.abs(y - now.year) <= 3) {
      h = await get({op: 'dateArrow', dir: y - now.year, big: true});
    } else {
      h = await get({op: 'dateLabel', part: 'year'});
      if (!h) h = await get({op: 'dateArrow', dir: y - now.year, big: true});
    }
  } else if (now.kind === 'year') {
    h = await get({op: 'dateCell', kind: 'year', want: y});
    if (h) {
      await click(h);
      if (mo === null) {
        const value = await readBack();
        return {status: matches(value) ? 'set' : 'open', how: 'panel', verified: matches(value)};
      }
      continue;
    }
    const years = now.inView.map(t => parseInt(t, 10)).filter(n => n > 999);
    h = await get({op: 'dateArrow', dir: years.length && y < Math.min(...years) ? -1 : 1, big: true});
  } else if (now.kind === 'decade') {
    h = await get({op: 'dateCell', kind: 'decade', want: y});
    if (!h) {
      const ys = now.inView.map(t => parseInt(t, 10)).filter(n => n > 999);
      h = await get({op: 'dateArrow', dir: ys.length && y < Math.min(...ys) ? -1 : 1, big: true});
    }
  }
  if (!h) break;
  await click(h);
}
return {status: 'not_found', how: last && last.kind === 'columns' ? 'wheel' : 'panel', typedTried,
  panel: last && {kind: last.kind, header: last.header, cells: (last.cells || []).slice(0, 40)}};
