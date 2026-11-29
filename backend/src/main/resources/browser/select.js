// 选下拉里的一项，返回结构化结果（status / level / options / verified …），给模型的话由 Java 按 status 拼。
// 原生 select：按规范化文字找到选项原文就返回 native（由 MCP 的 browser_select_option 去选）。别的下拉：真实点击打开 →
// 等新出现的弹出层 → 一层一层按「完全相同 → 规范化后相同 → 唯一的包含」找值并点击（没找到先 scrollTop，动不了再用
// 真实鼠标滚轮；能输入的下拉没找到时输入第一层的值过滤）→ 读回显示的值是否对得上，还开着就按一次 Escape。
// 有歧义或没找到时不点，返回这一层能看到的选项原文。不点按钮、不按回车。
// jobapply:select
const deadline = Date.now() + 15000;
const pause = ms => new Promise(r => setTimeout(r, ms));
const norm = s => String(s || '').normalize('NFKC').toLowerCase().replace(/\s+/g, '');
const pick = (texts, want) => {
  const w = norm(want);
  let hit = texts.map((t, i) => i).filter(i => texts[i] === want);
  if (hit.length === 0) hit = texts.map((t, i) => i).filter(i => norm(texts[i]) === w);
  if (hit.length === 0 && w) hit = texts.map((t, i) => i).filter(i => norm(texts[i]).includes(w));
  if (hit.length === 0 && w) hit = texts.map((t, i) => i).filter(i => norm(texts[i]) && w.includes(norm(texts[i])));
  if (hit.length === 1) return {index: hit[0]};
  return hit.length > 1 ? {ambiguous: hit.map(i => texts[i])} : {};
};
const trigger = await page.locator(args.target).elementHandle({timeout: 3000});
const info = await page.evaluate(DOM, {op: 'trigger', el: trigger});
if (info.native) {
  const labels = info.options.filter(o => !o.disabled).map(o => o.label);
  const matched = [];
  for (const want of args.values) {
    const p = pick(labels, want);
    if (p.index === undefined) {
      return {status: p.ambiguous ? 'ambiguous' : 'not_found', kind: 'native', level: 0, name: info.name,
        candidates: p.ambiguous || [], options: labels.slice(0, 50), more: labels.length > 50};
    }
    matched.push(labels[p.index]);
  }
  return {status: 'native', values: matched};
}
const pre = await page.evaluateHandle(DOM, {op: 'popups', el: trigger});
let popup = null;
const findPopup = async (ms) => {
  for (const end = Date.now() + ms; Date.now() < Math.min(end, deadline); await pause(100)) {
    const h = await page.evaluateHandle(DOM, {op: 'popup', el: trigger, pre});
    const found = h.asElement();
    if (found) return found;
  }
  return null;
};
if (info.expanded) {
  popup = (await page.evaluateHandle(DOM, {op: 'popup', el: trigger, pre: []})).asElement();
}
if (!popup) {
  await trigger.click({timeout: 3000});
  popup = await findPopup(info.editable ? 800 : 3000);
  if (!popup) popup = (await page.evaluateHandle(DOM, {op: 'popup', el: trigger, pre: []})).asElement();
}
const isOpen = () => page.evaluate(DOM, {op: 'open', el: trigger, popup});
// 列表刚出现时可能还在淡入、选项还没渲染：每 100 毫秒看一次，最多约 1.2 秒，有选项就马上往下走
const waitItems = async (level) => {
  let view = await page.evaluate(DOM, {op: 'level', popup, level});
  for (const end = Date.now() + 1200; view.texts.length === 0 && Date.now() < Math.min(end, deadline);) {
    await pause(100);
    view = await page.evaluate(DOM, {op: 'level', popup, level});
  }
  return view;
};
const searchBox = async () => (await page.evaluateHandle(DOM, {op: 'search', el: trigger, popup})).asElement();
const typeFilter = async (text) => {
  const box = await searchBox();
  if (!box) return false;
  await box.fill('', {timeout: 2000});
  await box.focus();
  await page.keyboard.type(text, {delay: 40});
  await pause(300);
  // 输入后列表可能重画成新的容器：这里看手上的弹出层本身还在不在（不看 aria-expanded），不在就重新找
  if (!popup || !(await page.evaluate(DOM, {op: 'open', popup}))) popup = await findPopup(3000);
  if (!popup) return true;
  let last = null;
  for (let stable = 0, end = Date.now() + 3000; stable < 2 && Date.now() < Math.min(end, deadline); await pause(200)) {
    const now = JSON.stringify((await page.evaluate(DOM, {op: 'level', popup, level: 0})).texts);
    stable = now !== '[]' && now === last ? stable + 1 : 0;
    last = now;
  }
  return true;
};
let typed = false;
if (args.search || (!popup && info.editable)) typed = await typeFilter(args.values[0]);
if (!popup) {
  return {status: 'no_popup', name: info.name};
}
// 还开着就把焦点放回触发元素、按一次 Escape；返回的「关了没有」照实说
const close = async () => {
  if (await isOpen()) {
    await trigger.focus().catch(() => {});
    await page.keyboard.press('Escape');
    for (const end = Date.now() + 600; Date.now() < end && (await isOpen());) await pause(100);
  }
  return !(await isOpen());
};
const chosen = [];
const verify = async () => {
  const shown = norm(await page.evaluate(DOM, {op: 'shown', el: trigger}));
  return chosen.length > 0 && shown.includes(norm(chosen[chosen.length - 1]));
};
for (let level = 0; level < args.values.length; level++) {
  const want = args.values[level];
  let seen = [];
  let found = null;
  let foundText = '';
  let scrolled = false;
  if (await page.evaluate(DOM, {op: 'scroll', popup, level, top: true})) await pause(150);
  for (let round = 0; round < 80 && Date.now() < deadline; round++) {
    const view = round === 0 ? await waitItems(level) : await page.evaluate(DOM, {op: 'level', popup, level});
    for (const t of view.texts) if (!seen.includes(t)) seen.push(t);
    const p = pick(view.texts, want);
    if (p.ambiguous) {
      const closed = await close();
      return {status: 'ambiguous', kind: 'custom', level, name: info.name, levels: chosen.length, candidates: p.ambiguous,
        options: seen.slice(0, 50), more: seen.length > 50, closed};
    }
    if (p.index !== undefined) {
      foundText = view.texts[p.index];
      found = (await page.evaluateHandle(DOM, {op: 'item', popup, level, index: p.index, text: foundText})).asElement();
      if (found) break;
      continue;
    }
    if (await page.evaluate(DOM, {op: 'scroll', popup, level})) {
      scrolled = true;
      await pause(150);
      continue;
    }
    const rect = await page.evaluate(DOM, {op: 'colRect', popup, level});
    if (rect) {
      const before = view.texts.slice();
      await page.mouse.move(rect.x, rect.y);
      await page.mouse.wheel(0, Math.max(160, rect.height * 0.7));
      await pause(150);
      const wheeled = await page.evaluate(DOM, {op: 'level', popup, level});
      if (wheeled.texts.some(t => !before.includes(t))) {
        scrolled = true;
        continue;
      }
    }
    if (level === 0 && !typed && (await searchBox())) {
      typed = await typeFilter(want);
      seen = [];
      continue;
    }
    break;
  }
  if (!found) {
    const closed = await close();
    return {status: 'not_found', kind: 'custom', level, name: info.name, levels: chosen.length,
      options: seen.slice(0, 50), more: seen.length > 50 || scrolled && seen.length >= 50, closed};
  }
  const before = await page.evaluate(DOM, {op: 'level', popup, level: level + 1});
  await found.click({timeout: 3000});
  chosen.push(foundText);
  if (level + 1 < args.values.length) {
    for (let end = Date.now() + 2500; Date.now() < Math.min(end, deadline); await pause(100)) {
      const after = await page.evaluate(DOM, {op: 'level', popup, level: level + 1});
      if (!(await isOpen())) break;
      if (after.columns > level + 1 || JSON.stringify(after.texts) !== JSON.stringify(before.texts)) break;
    }
    if (!(await isOpen())) {
      return {status: 'closed_early', kind: 'custom', level, name: info.name, levels: chosen.length,
        verified: await verify()};
    }
  }
}
await pause(250);
if (await isOpen()) {
  const after = await page.evaluate(DOM, {op: 'level', popup, level: args.values.length});
  if (after.columns > args.values.length && after.texts.length > 0 && !(await verify())) {
    return {status: 'need_more_levels', kind: 'custom', name: info.name, levels: chosen.length, chosen,
      level: args.values.length, options: after.texts.slice(0, 50), more: after.texts.length > 50, closed: false};
  }
}
const closed = await close();
return {status: 'selected', kind: 'custom', name: info.name, levels: chosen.length, closed, verified: await verify()};
