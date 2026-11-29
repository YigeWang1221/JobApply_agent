// 动作超时之后的检查（只读）：可见、在不在屏幕里、被谁盖住、只读 / 禁用 / 原生 select、还开着哪些弹出层。
// jobapply:diagnose
const el = await page.locator(args.target).elementHandle({timeout: 3000});
return await page.evaluate(DOM, {op: 'diagnose', el});
