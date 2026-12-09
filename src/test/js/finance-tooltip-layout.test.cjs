const { test } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

const staticDir = path.resolve(__dirname, "../../main/resources/static");
const financeCss = fs.readFileSync(path.join(staticDir, "finance.css"), "utf8");
const financeJs = fs.readFileSync(path.join(staticDir, "finance.js"), "utf8");

function extractBetween(source, start, end) {
  const from = source.indexOf(start);
  const to = source.indexOf(end, from + start.length);
  assert.ok(from >= 0 && to > from, `Missing block: ${start}`);
  return source.slice(from, to);
}

test("finance chart tooltip CSS caps width to content instead of stretching", () => {
  const rule = extractBetween(financeCss, ".finance-chart-tooltip {", "}");
  assert.match(rule, /width:\s*max-content;/);
  assert.match(rule, /max-width:\s*min\(320px,\s*calc\(100%\s*-\s*12px\)\);/);
});

test("positionChartTooltipAt clears right offset and clamps inside chart bounds", () => {
  const snippet = extractBetween(financeJs, "function positionChartTooltipAt(", "function renderDailyTrendChart(");
  const ctx = vm.createContext({ Math });
  vm.runInContext(snippet, ctx);

  const wrap = {
    getBoundingClientRect: () => ({ left: 100, top: 200, width: 950, height: 220 })
  };
  const tooltip = {
    hidden: false,
    offsetWidth: 235,
    offsetHeight: 125,
    style: { left: "", right: "6px", top: "" }
  };

  // Hovering near left edge: places right of cursor and resets right to auto
  ctx.positionChartTooltipAt(wrap, tooltip, 90, 90);
  assert.equal(tooltip.style.right, "auto");
  assert.equal(tooltip.style.left, "104px");
  assert.equal(tooltip.style.top, "66px");

  // Hovering near right/bottom edge: flips left of cursor and clamps vertically
  ctx.positionChartTooltipAt(wrap, tooltip, 860, 210);
  assert.equal(tooltip.style.right, "auto");
  assert.equal(tooltip.style.left, "611px");
  assert.equal(tooltip.style.top, "91px");
});

test("all three finance charts use shared tooltip positioning helpers", () => {
  const daily = extractBetween(financeJs, "function renderDailyTrendChart()", "function updatePageMetaText()");
  const monthly = extractBetween(financeJs, "function renderTrendChart()", "function renderBreakdown()");
  const drawer = extractBetween(financeJs, "function renderDrawerChart(months)", "return {");

  for (const [name, body] of [["daily", daily], ["monthly", monthly], ["drawer", drawer]]) {
    assert.match(body, /positionChartTooltipForEvent\(/, `${name} chart should position tooltip on pointer events`);
    assert.match(body, /positionChartTooltipForColumn\(/, `${name} chart should position tooltip on focus`);
  }
});
