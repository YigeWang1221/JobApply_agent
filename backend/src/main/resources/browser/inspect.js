// 填写之前的只读检查：一次查完这些 ref 的标签、type、readonly、disabled、是不是原生 select、能不能键入。
// jobapply:inspect
const out = {};
for (const target of args.targets) {
  try {
    const el = await page.locator(target).elementHandle({timeout: 1500});
    if (el) out[target] = await page.evaluate(DOM, {op: 'inspect', el});
  } catch (e) {
    // 找不到的字段照常交给 MCP，由它报错
  }
}
return out;
