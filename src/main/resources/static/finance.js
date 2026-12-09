const API = "/api/finance";

const INT_FMT = new Intl.NumberFormat("zh-CN");
const USD_FMT = new Intl.NumberFormat("en-US", {
  style: "currency",
  currency: "USD",
  minimumFractionDigits: 2,
  maximumFractionDigits: 2,
});
const CNY_FMT = new Intl.NumberFormat("zh-CN", {
  minimumFractionDigits: 2,
  maximumFractionDigits: 2,
});
const CNY_INT_FMT = new Intl.NumberFormat("zh-CN", {
  maximumFractionDigits: 0,
});

function escapeHtml(value) {
  return String(value ?? "").replace(/[&<>"']/g, (ch) => ({
    "&": "&amp;",
    "<": "&lt;",
    ">": "&gt;",
    '"': "&quot;",
    "'": "&#39;",
  })[ch]);
}

function num(value) {
  const n = Number(value);
  return Number.isFinite(n) ? n : 0;
}

function usd(value) {
  if (value == null || !Number.isFinite(Number(value))) return "—";
  return USD_FMT.format(Number(value));
}

function cny(value, compact = false) {
  if (value == null || !Number.isFinite(Number(value))) return "—";
  const n = Number(value);
  const abs = Math.abs(n);
  const sign = n < 0 ? "-" : "";
  if (compact && abs >= 10000) {
    return `${sign}¥${(abs / 10000).toFixed(2)}万`;
  }
  return `${sign}¥${CNY_FMT.format(abs)}`;
}

function cnyShort(value) {
  if (value == null || !Number.isFinite(Number(value))) return "—";
  const n = Number(value);
  const abs = Math.abs(n);
  const sign = n < 0 ? "-" : "";
  return `${sign}¥${CNY_INT_FMT.format(Math.round(abs))}`;
}

function pct(value, digits = 1) {
  if (value == null || !Number.isFinite(Number(value))) return "—";
  return `${(Number(value) * 100).toFixed(digits)}%`;
}

function intText(value) {
  return INT_FMT.format(Math.round(num(value)));
}

function safeImageUrl(value) {
  if (!value) return "";
  try {
    const parsed = new URL(value);
    if (parsed.protocol === "https:" || parsed.protocol === "http:") return parsed.href;
  } catch {
    // ignore malformed URLs
  }
  return "";
}

async function fetchJson(path, { signal, method = "GET", body } = {}) {
  const options = { cache: "no-store", signal, method };
  if (body != null) {
    options.headers = { "Content-Type": "application/json" };
    options.body = JSON.stringify(body);
  }
  const response = await fetch(`${API}${path}`, options);
  const payload = await response.json().catch(() => null);
  if (!response.ok || !payload || payload.success === false) {
    throw new Error(payload?.message || `财务数据请求失败（${response.status}）`);
  }
  return payload.data;
}

function deltaBadge(current, previous, mode = "percent") {
  if (previous == null) return "";
  const cur = num(current);
  const prev = num(previous);
  if (mode === "percent") {
    if (Math.abs(prev) < 0.01) return "";
    const ratio = (cur - prev) / Math.abs(prev);
    const cls = ratio > 0.001 ? "up" : ratio < -0.001 ? "down" : "flat";
    const arrow = ratio > 0.001 ? "+" : "";
    return `<span class="finance-delta ${cls}">环比 ${arrow}${(ratio * 100).toFixed(1)}%</span>`;
  }
  const diff = cur - prev;
  const cls = diff > 0.01 ? "up" : diff < -0.01 ? "down" : "flat";
  const sign = diff > 0 ? "+" : "";
  if (mode === "pp") {
    return `<span class="finance-delta ${cls}">${sign}${(diff * 100).toFixed(1)}pp</span>`;
  }
  return `<span class="finance-delta ${cls}">环比 ${sign}${cnyShort(diff)}</span>`;
}

function svgHatchDefs(prefix) {
  return `
    <defs>
      <pattern id="${prefix}HatchBlue" width="6" height="6" patternUnits="userSpaceOnUse" patternTransform="rotate(45)">
        <rect width="6" height="6" fill="rgba(22,104,214,0.10)"/>
        <line x1="0" y1="0" x2="0" y2="6" stroke="rgba(22,104,214,0.42)" stroke-width="2.2"/>
      </pattern>
      <pattern id="${prefix}HatchGreen" width="6" height="6" patternUnits="userSpaceOnUse" patternTransform="rotate(45)">
        <rect width="6" height="6" fill="rgba(11,125,95,0.18)"/>
        <line x1="0" y1="0" x2="0" y2="6" stroke="#0b7d5f" stroke-width="2.4"/>
      </pattern>
      <pattern id="${prefix}HatchRed" width="6" height="6" patternUnits="userSpaceOnUse" patternTransform="rotate(45)">
        <rect width="6" height="6" fill="rgba(208,52,58,0.18)"/>
        <line x1="0" y1="0" x2="0" y2="6" stroke="#d0343a" stroke-width="2.4"/>
      </pattern>
    </defs>
  `;
}

function sourcePillHtml(tag, show) {
  if (!show || !tag || tag === "财务正式") return "";
  let cls = "manual";
  if (tag.includes("缺失") || tag.includes("未齐")) cls = "missing";
  else if (tag.includes("预估") || tag.includes("推算") || tag.includes("部分")) cls = "est";
  else if (tag.includes("领星") || tag.includes("实测") || tag.includes("实扣") || tag.includes("已同步订单")) cls = tag.includes("WFS") ? "wfs" : "actual";
  return `<span class="finance-src-pill ${cls}">${escapeHtml(tag)}</span>`;
}

function dataCoverage(label, status, cutoff, wfs = false, coveredDays, totalDays) {
  const tone = status === "实测" ? (wfs ? "wfs" : "actual") : (status === "缺数据" ? "missing" : "est");
  const date = cutoff ? ` · 截至 ${cutoff}` : "";
  const days = coveredDays != null && totalDays ? ` · 覆盖 ${coveredDays}/${totalDays} 天` : "";
  return `<li>${escapeHtml(label)}<span class="finance-src-pill ${tone}">${escapeHtml(status)}</span><span class="finance-coverage-date">${escapeHtml(date + days)}</span></li>`;
}

function observedCoverage(cutoff, start, end, coveredDays, totalDays) {
  if (coveredDays != null && totalDays) {
    return coveredDays <= 0 ? "缺数据" : (coveredDays < totalDays ? "部分同步" : "实测");
  }
  if (!cutoff || (start && cutoff < start)) return "缺数据";
  return end && cutoff < end ? "部分同步" : "实测";
}

function wfsCoverage(coveredDays, totalDays, actualUsed) {
  if (coveredDays > 0 && coveredDays < totalDays) return "实扣 + 预估";
  return (coveredDays != null && coveredDays === totalDays && totalDays > 0) || actualUsed ? "实测" : "费率预估";
}

function financePeriodLabel(meta) {
  return meta.selectedAllEstimate ? "未结账预估" : meta.selectedHasEstimate ? "含未结账预估" : "财务正式";
}

function pendingPeriodLabel(stage) {
  return stage === "IN_PROGRESS_ESTIMATE" ? "未结账预估 · 进行中" : "未结账预估";
}

function basisText(value) {
  return ({
    FINANCE_HIST: "历史财务",
    PROFIT_ASSUMPTION: "手工采购/头程",
    ASSUMPTION_FINANCE_FREIGHT: "产品库采购+财务头程",
    STORE_FALLBACK: "店铺均值",
    FINANCE_STORE_MIX: "款级 + 店铺历史",
    ACTUAL_RETURN: "月度实退明细",
    ACTUAL_PLUS_RATE: "实退+费率估算",
    MANUAL: "手工退款率",
    MANUAL_FALLBACK: "手工退款率",
    MANUAL_LOW_SAMPLE: "手工退款率(低样本)",
    SYSTEM: "系统退款率",
    CUMULATIVE: "系统累计退款率",
    ITEM_PROMOTION: "已确认活动佣金",
    ITEM_PROMOTION_MIX: "活动 + 标准佣金",
    STANDARD_TIER: "标准阶梯",
    NO_SALES: "无销量",
    SKU_ASSUMPTION: "工作台设定",
  })[value] || "";
}

const WEEKDAYS_ZH = ["周日", "周一", "周二", "周三", "周四", "周五", "周六"];

function parseIsoUtc(iso) {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(String(iso || "").trim());
  if (!m) return null;
  return Date.UTC(Number(m[1]), Number(m[2]) - 1, Number(m[3]));
}

function formatIsoUtc(utcMs) {
  const d = new Date(utcMs);
  const y = d.getUTCFullYear();
  const m = String(d.getUTCMonth() + 1).padStart(2, "0");
  const day = String(d.getUTCDate()).padStart(2, "0");
  return `${y}-${m}-${day}`;
}

function shiftIsoDate(iso, deltaDays) {
  const ms = parseIsoUtc(iso);
  if (ms == null) return "";
  return formatIsoUtc(ms + deltaDays * 86400000);
}

function todayIsoLocal() {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
}

function weekdayZh(iso) {
  const ms = parseIsoUtc(iso);
  if (ms == null) return "";
  return WEEKDAYS_ZH[new Date(ms).getUTCDay()];
}

function diffIsoDaysInclusive(startIso, endIso) {
  const s = parseIsoUtc(startIso);
  const e = parseIsoUtc(endIso);
  if (s == null || e == null) return 0;
  return Math.round((e - s) / 86400000) + 1;
}

function setDateFieldValue(input, value) {
  if (!input) return;
  const v = value || "";
  input.value = v;
  input.setAttribute("value", v);
}

function parseCommissionRules(text) {
  return text.trim().split(/\r?\n/).filter((line) => line.trim()).map((line, index) => {
    const fields = line.trim().split(/[\t,，]/).map((field) => field.trim());
    const [itemId, startDate, endDate, price, rateText] = fields;
    const validDate = (value) => /^\d{4}-\d{2}-\d{2}$/.test(value)
      && Number.isFinite(Date.parse(value)) && new Date(value).toISOString().slice(0, 10) === value;
    const maximumPriceUsd = Number(price);
    const isPercent = rateText?.endsWith("%");
    const rateValue = isPercent ? rateText.slice(0, -1) : rateText;
    const rate = Number(rateValue) / (isPercent ? 100 : 1);
    const decimal = /^\d+(\.\d+)?$/;
    if (fields.length !== 5 || !/^\d+$/.test(itemId) || !validDate(startDate) || !validDate(endDate)
        || endDate < startDate || !decimal.test(price) || !Number.isFinite(maximumPriceUsd) || maximumPriceUsd <= 0
        || !decimal.test(rateValue) || !Number.isFinite(rate) || rate < 0 || rate > 1) {
      throw new Error(`第 ${index + 1} 条格式有误。请填写 Item ID、开始日期、结束日期、最高成交价和佣金率（例如 2%）。`);
    }
    return { itemId, startDate, endDate, maximumPriceUsd, rate };
  });
}

export function createFinanceView({ notify = () => {}, openInventory } = {}) {
  const state = {
    viewMode: "period", // "period" | "custom"
    data: null,
    customData: null,
    overviewRequest: null,
    customRequest: null,
    drawerRequest: null,
    drawerDetail: null,
    clearanceSaving: false,
    appliedEstimateParams: null,
    promotionRules: null,
    pendingPromotionRules: [],
    savingPromotionRules: false,
    startMonth: null,
    endMonth: null,
    includeEstimate: true,
    customStartDate: null,
    customEndDate: null,
    overrideExchangeRate: null,
    overrideOffsiteFeeCny: null,
    activePreset: "latest",
    customPreset: "30d",
    customRangeStart: null,
    customRangeEnd: null,
    customOnlySettledAd: true,
    customPreferManualRefund: true,
    customFx: null,
    customOffsite: null,
    chartMode: "all", // "all" | "range"
    profitFilter: "all", // "all" | "profit" | "loss"
    hideClearance: true,
    categoryFilter: "",
    seasonFilter: "",
    statusFilter: "",
    search: "",
    sortKey: "profitCny",
    sortDir: "desc",
    initialized: false,
  };

  const el = (id) => document.getElementById(id);

  function activePayload() {
    return state.viewMode === "custom" ? state.customData : state.data;
  }

  function reloadActiveView() {
    if (state.viewMode === "custom") {
      loadCustomRange();
    } else {
      loadRange(state.startMonth, state.endMonth);
    }
  }

  function clearEstimateOverrides() {
    state.customStartDate = null;
    state.customEndDate = null;
    state.overrideExchangeRate = null;
    state.overrideOffsiteFeeCny = null;
  }

  function estimateRequestParams() {
    const params = new URLSearchParams({ includeEstimate: String(state.includeEstimate) });
    if (state.customStartDate && state.customEndDate) {
      params.set("customStartDate", state.customStartDate);
      params.set("customEndDate", state.customEndDate);
    }
    if (state.overrideExchangeRate) params.set("exchangeRate", state.overrideExchangeRate);
    if (state.overrideOffsiteFeeCny != null) params.set("offsiteFeeCny", state.overrideOffsiteFeeCny);
    return params;
  }

  function showValidationMessage(input, status, message = "") {
    if (!input) return;
    input.setCustomValidity(message);
    input.setAttribute("aria-invalid", String(Boolean(message)));
    if (status) status.textContent = message;
  }

  function bindEventsOnce() {
    if (state.initialized) return;
    state.initialized = true;

    el("financeViewMode")?.addEventListener("click", (event) => {
      const btn = event.target.closest("[data-fin-mode]");
      if (!btn) return;
      setViewMode(btn.dataset.finMode);
    });

    el("financeCustomPresets")?.addEventListener("click", (event) => {
      const btn = event.target.closest("[data-custom-preset]");
      if (!btn) return;
      applyCustomPreset(btn.dataset.customPreset);
    });

    const customForm = el("financeCustomControls");
    customForm?.addEventListener("input", (event) => {
      showValidationMessage(el("financeCustomEndDate"), el("financeCustomStatus"));
      if (event.target?.id === "financeCustomStartDate" || event.target?.id === "financeCustomEndDate") {
        state.customPreset = "manual";
        updateCustomPresetButtons();
      }
    });
    customForm?.addEventListener("submit", (event) => {
      event.preventDefault();
      const startInput = el("financeCustomStartDate");
      const endInput = el("financeCustomEndDate");
      const statusEl = el("financeCustomStatus");
      const startVal = startInput?.value || "";
      const endVal = endInput?.value || "";
      if (!startVal || !endVal) {
        showValidationMessage(endInput, statusEl, "请选择完整的开始与结束日期");
        endInput?.reportValidity();
        return;
      }
      if (endVal < startVal) {
        showValidationMessage(endInput, statusEl, "结束日期不能早于开始日期");
        endInput?.reportValidity();
        return;
      }
      if (diffIsoDaysInclusive(startVal, endVal) > 366) {
        showValidationMessage(endInput, statusEl, "自定义时间跨度最多支持 366 天");
        endInput?.reportValidity();
        return;
      }
      state.customRangeStart = startVal;
      state.customRangeEnd = endVal;
      state.customOnlySettledAd = Boolean(el("financeCustomOnlySettledAd")?.checked);
      state.customPreferManualRefund = Boolean(el("financeCustomPreferManualRefund")?.checked);
      const fxVal = el("financeCustomFx")?.value?.trim();
      state.customFx = fxVal ? fxVal : null;
      const offsiteVal = el("financeCustomOffsite")?.value?.trim();
      state.customOffsite = offsiteVal !== "" && offsiteVal != null ? offsiteVal : null;
      loadCustomRange();
    });

    el("financeCustomReset")?.addEventListener("click", () => {
      state.customPreset = "30d";
      state.customRangeStart = null;
      state.customRangeEnd = null;
      state.customOnlySettledAd = true;
      state.customPreferManualRefund = true;
      state.customFx = null;
      state.customOffsite = null;
      showValidationMessage(el("financeCustomEndDate"), el("financeCustomStatus"));
      loadCustomRange();
    });

    el("financeCustomOnlySettledAd")?.addEventListener("change", (event) => {
      state.customOnlySettledAd = event.target.checked;
      if (state.customPreset && state.customPreset !== "manual" && state.customPreset !== "lastMonth") {
        applyCustomPreset(state.customPreset);
      } else {
        loadCustomRange();
      }
    });

    el("financeCustomPreferManualRefund")?.addEventListener("change", (event) => {
      state.customPreferManualRefund = event.target.checked;
      loadCustomRange();
    });

    el("financeIncludeEstimate")?.addEventListener("change", (event) => {
      state.includeEstimate = event.target.checked;
      clearEstimateOverrides();
      if (!state.includeEstimate && state.activePreset.startsWith("est:")) {
        state.activePreset = "latest";
        const lastFinal = state.data?.meta?.latestFinalMonth || null;
        loadRange(lastFinal, lastFinal);
      } else {
        loadRange(state.startMonth, state.endMonth);
      }
    });

    el("financeStartMonth")?.addEventListener("change", () => {
      state.activePreset = "custom";
      clearEstimateOverrides();
      state.startMonth = el("financeStartMonth").value;
      state.endMonth = el("financeEndMonth").value;
      loadRange(state.startMonth, state.endMonth);
    });

    el("financeEndMonth")?.addEventListener("change", () => {
      state.activePreset = "custom";
      clearEstimateOverrides();
      state.startMonth = el("financeStartMonth").value;
      state.endMonth = el("financeEndMonth").value;
      loadRange(state.startMonth, state.endMonth);
    });

    el("financePresets")?.addEventListener("click", (event) => {
      const btn = event.target.closest("[data-fin-preset]");
      if (!btn || !state.data?.meta?.availableMonths?.length) return;
      applyPreset(btn.dataset.finPreset);
    });

    const estimateBar = el("financeEstimateBar");
    estimateBar?.addEventListener("input", () => showValidationMessage(el("financeEstEndDate"), el("financeEstimateStatus")));
    estimateBar?.addEventListener("submit", (event) => {
      event.preventDefault();
      const start = el("financeEstStartDate");
      const end = el("financeEstEndDate");
      if (start && end && end.value < start.value) {
        showValidationMessage(end, el("financeEstimateStatus"), "结束日期不能早于开始日期");
        end.reportValidity();
        return;
      }
      state.customStartDate = start?.value || null;
      state.customEndDate = end?.value || null;
      state.overrideExchangeRate = el("financeEstFx")?.value || null;
      state.overrideOffsiteFeeCny = el("financeEstOffsite")?.value || null;
      loadRange(state.startMonth, state.endMonth);
    });
    estimateBar?.addEventListener("click", (event) => {
      if (event.target.closest("#financeEstReset")) {
        clearEstimateOverrides();
        loadRange(state.startMonth, state.endMonth);
      }
    });

    el("financeChartMode")?.addEventListener("click", (event) => {
      const btn = event.target.closest("[data-chart-mode]");
      if (!btn) return;
      state.chartMode = btn.dataset.chartMode;
      renderTrendChart();
    });

    el("financeProfitFilter")?.addEventListener("click", (event) => {
      const btn = event.target.closest("[data-profit-filter]");
      if (!btn) return;
      state.profitFilter = btn.dataset.profitFilter;
      renderStyleTable();
    });

    el("financeToggleClearance")?.addEventListener("click", () => {
      state.hideClearance = !state.hideClearance;
      if (state.hideClearance && isClearanceStatus(state.statusFilter)) {
        state.statusFilter = "";
        const sel = el("financeStatusFilter");
        if (sel) sel.value = "";
      }
      renderStyleTable();
    });

    el("financeCategoryFilter")?.addEventListener("change", (event) => {
      state.categoryFilter = event.target.value;
      renderStyleTable();
    });

    el("financeSeasonFilter")?.addEventListener("change", (event) => {
      state.seasonFilter = event.target.value;
      renderStyleTable();
    });

    el("financeStatusFilter")?.addEventListener("change", (event) => {
      state.statusFilter = event.target.value;
      if (isClearanceStatus(state.statusFilter) && state.hideClearance) {
        state.hideClearance = false;
      }
      renderStyleTable();
    });

    el("financeStyleSearch")?.addEventListener("input", (event) => {
      state.search = event.target.value.trim();
      renderStyleTable();
    });

    el("financeStyleHead")?.addEventListener("click", (event) => {
      const th = event.target.closest("th[data-sort]");
      if (!th) return;
      const key = th.dataset.sort;
      if (state.sortKey === key) {
        state.sortDir = state.sortDir === "desc" ? "asc" : "desc";
      } else {
        state.sortKey = key;
        state.sortDir = key === "parentSku" ? "asc" : "desc";
      }
      renderStyleTable();
    });

    el("financeStyleBody")?.addEventListener("click", (event) => {
      const trigger = event.target.closest("[data-style-sku]");
      if (!trigger) return;
      openStyleDrawer(trigger.dataset.styleSku);
    });

    const drawer = el("financeStyleDrawer");
    drawer?.addEventListener("click", (event) => {
      const clearanceTrigger = event.target.closest("[data-finance-clearance]");
      if (clearanceTrigger) {
        event.preventDefault();
        toggleStyleClearance(state.drawerDetail?.parentSku,
          clearanceTrigger.dataset.financeClearance === "true");
        return;
      }
      const inventoryTrigger = event.target.closest("[data-finance-inventory]");
      if (inventoryTrigger && openInventory) {
        drawer.close();
        openInventory(inventoryTrigger.dataset.financeInventory);
        return;
      }
      if (event.target === drawer) drawer.close();
    });
    drawer?.addEventListener("close", () => {
      if (!drawer.open) state.drawerRequest?.abort();
    });
    bindPromotionRules();
  }

  function bindPromotionRules() {
    const panel = el("financePromotionRules");
    const input = el("financePromotionInput");
    const preview = el("financePromotionPreview");
    const save = el("financePromotionSave");
    const status = el("financePromotionStatus");
    const confirmDelete = el("financePromotionDelete");
    if (!panel || !input || !preview || !save || !status) return;
    let deletion = null;

    const clearPreview = () => {
      state.pendingPromotionRules = [];
      preview.hidden = true;
      preview.innerHTML = "";
      save.hidden = true;
    };
    input.addEventListener("input", () => {
      showValidationMessage(input, status);
      clearPreview();
    });
    panel.addEventListener("toggle", async () => {
      if (!panel.open || state.promotionRules !== null) return;
      status.textContent = "正在读取已录入的减佣规则…";
      try {
        const rules = await fetchJson("/commission-rules");
        if (state.promotionRules === null) {
          state.promotionRules = rules;
          renderPromotionRules();
          status.textContent = "";
        }
      } catch (error) {
        status.textContent = error.message;
      }
    });
    el("financePromotionForm")?.addEventListener("submit", (event) => {
      event.preventDefault();
      try {
        state.pendingPromotionRules = parseCommissionRules(input.value);
        if (!state.pendingPromotionRules.length) throw new Error("请至少填写一条已确认的活动规则。");
        const uniqueRules = new Set(state.pendingPromotionRules.map((rule) =>
          `${rule.itemId}|${rule.startDate}|${rule.endDate}`));
        if (uniqueRules.size !== state.pendingPromotionRules.length) throw new Error("同一批中存在重复的 Item ID 和有效期，请保留一条。");
      } catch (error) {
        clearPreview();
        showValidationMessage(input, status, error.message);
        input.reportValidity();
        return;
      }
      const rows = state.pendingPromotionRules;
      const shortList = rows.slice(0, 5).map((rule) =>
        `<li>${escapeHtml(rule.itemId)} · ${escapeHtml(rule.startDate)} 至 ${escapeHtml(rule.endDate)} · ≤ ${usd(rule.maximumPriceUsd)} · ${pct(rule.rate, 2)}</li>`).join("");
      preview.innerHTML = `<p>待保存 ${intText(rows.length)} 条${rows.length > 5 ? "（前 5 条）" : ""}。同 Item 和有效期的规则将更新。</p><ul>${shortList}</ul>`;
      preview.hidden = false;
      save.textContent = `保存 ${intText(rows.length)} 条规则`;
      save.hidden = false;
      status.textContent = "";
    });
    save.addEventListener("click", async () => {
      if (state.savingPromotionRules || !state.pendingPromotionRules.length) return;
      state.savingPromotionRules = true;
      save.disabled = true;
      input.readOnly = true;
      const rules = state.pendingPromotionRules;
      try {
        state.promotionRules = await fetchJson("/commission-rules", { method: "POST", body: rules });
        input.value = "";
        clearPreview();
        renderPromotionRules();
        status.textContent = `已保存 ${intText(rules.length)} 条，正在按规则重算预估。`;
        reloadActiveView();
      } catch (error) {
        status.textContent = error.message;
      } finally {
        state.savingPromotionRules = false;
        save.disabled = false;
        input.readOnly = false;
      }
    });
    el("financePromotionSaved")?.addEventListener("click", (event) => {
      const trigger = event.target.closest("[data-fin-promotion-delete]");
      if (!trigger || state.savingPromotionRules || !confirmDelete || confirmDelete.open) return;
      const rule = state.promotionRules?.find(({ id }) => String(id) === trigger.dataset.finPromotionDelete);
      if (!rule) return;
      deletion = { rule, trigger };
      el("financePromotionDeleteMessage").textContent = `Item ${rule.itemId} · ${rule.startDate} 至 ${rule.endDate}`;
      confirmDelete.showModal();
    });
    confirmDelete?.addEventListener("close", async () => {
      const confirmed = confirmDelete.returnValue === "delete";
      confirmDelete.returnValue = "";
      const selected = deletion;
      deletion = null;
      if (!confirmed || !selected || state.savingPromotionRules) return;
      const { rule, trigger } = selected;
      state.savingPromotionRules = true;
      trigger.disabled = true;
      try {
        state.promotionRules = await fetchJson(`/commission-rules/${encodeURIComponent(rule.id)}`, { method: "DELETE" });
        renderPromotionRules();
        status.textContent = "已删除规则，正在重算预估。";
        reloadActiveView();
      } catch (error) {
        status.textContent = error.message;
        trigger.disabled = false;
      } finally {
        state.savingPromotionRules = false;
      }
    });
  }

  function renderPromotionRules() {
    const target = el("financePromotionSaved");
    const rules = state.promotionRules || [];
    if (!target) return;
    target.innerHTML = rules.length ? `
      <div class="finance-table-scroll">
        <table class="finance-table">
          <caption>已录入的活动减佣规则</caption>
          <thead><tr><th scope="col">Item ID</th><th scope="col">有效期</th><th scope="col">最高成交价</th><th scope="col">佣金率</th><th scope="col">操作</th></tr></thead>
          <tbody>${rules.map((rule) => `<tr><th scope="row" class="mono">${escapeHtml(rule.itemId)}</th>
            <td>${escapeHtml(rule.startDate)} 至 ${escapeHtml(rule.endDate)}</td>
            <td>${usd(rule.maximumPriceUsd)}</td><td>${pct(rule.rate, 2)}</td>
            <td><button class="finance-est-reset" type="button" data-fin-promotion-delete="${escapeHtml(rule.id)}" aria-label="删除 ${escapeHtml(rule.itemId)} ${escapeHtml(rule.startDate)} 至 ${escapeHtml(rule.endDate)} 的规则">删除</button></td>
          </tr>`).join("")}</tbody>
        </table>
      </div>
    ` : '<p class="finance-panel-sub">当前店铺暂无已录入的减佣规则。</p>';
  }

  function applyPreset(preset) {
    const meta = state.data?.meta;
    const months = meta?.availableMonths || [];
    if (!months.length) return;
    state.activePreset = preset;
    clearEstimateOverrides();

    const actualMonths = months.filter((m) => !m.estimated);
    const lastActual = (actualMonths[actualMonths.length - 1] || months[months.length - 1]).month;
    const lastAny = months[months.length - 1].month;
    const first = months[0].month;

    let start = lastActual;
    let end = lastActual;
    if (preset === "latest") {
      start = lastActual;
      end = lastActual;
    } else if (preset.startsWith("est:")) {
      const m = preset.slice(4);
      start = m;
      end = m;
    } else if (preset === "3m") {
      const pool = actualMonths.length ? actualMonths : months;
      start = pool[Math.max(0, pool.length - 3)].month;
      end = pool[pool.length - 1].month;
    } else if (preset === "6m") {
      const pool = actualMonths.length ? actualMonths : months;
      start = pool[Math.max(0, pool.length - 6)].month;
      end = pool[pool.length - 1].month;
    } else if (preset === "all") {
      start = first;
      end = lastAny;
    } else if (/^y(\d{4})$/.test(preset)) {
      const year = preset.slice(1);
      const yearMonths = months.filter((m) => m.month.startsWith(`${year}-`));
      if (yearMonths.length) {
        start = yearMonths[0].month;
        end = yearMonths[yearMonths.length - 1].month;
      }
    }
    loadRange(start, end);
  }

  function setViewMode(mode) {
    const next = mode === "custom" ? "custom" : "period";
    if (state.viewMode === next) return;
    state.viewMode = next;
    syncViewModeChrome();
    if (next === "custom") {
      if (!state.customData) {
        loadCustomRange();
      } else {
        renderAll();
      }
    } else if (!state.data) {
      loadRange(state.startMonth, state.endMonth);
    } else {
      renderAll();
    }
  }

  function syncViewModeChrome() {
    const isCustom = state.viewMode === "custom";
    el("financeViewMode")?.querySelectorAll("[data-fin-mode]").forEach((btn) => {
      const active = btn.dataset.finMode === state.viewMode;
      btn.classList.toggle("active", active);
      btn.setAttribute("aria-pressed", String(active));
    });
    const titleEl = el("financeRangeTitle");
    if (titleEl) titleEl.textContent = isCustom ? "自定义时间利润" : "财务账期";
    const incWrap = el("financeIncludeEstimateWrap");
    if (incWrap) incWrap.hidden = isCustom;
    const periodControls = el("financePeriodControls");
    if (periodControls) periodControls.hidden = isCustom;
    const customControls = el("financeCustomControls");
    if (customControls) customControls.hidden = !isCustom;
    const chartMode = el("financeChartMode");
    if (chartMode) chartMode.hidden = isCustom;

    const trendTitle = el("financeTrendTitle");
    if (trendTitle) trendTitle.textContent = isCustom ? "每日营收与毛利趋势" : "账号月度营收与毛利趋势";
    const trendSub = el("financeTrendSub");
    if (trendSub) {
      trendSub.textContent = isCustom
        ? "悬停或使用方向键查看单日订单、广告、WFS 与毛利明细。"
        : "选择图中月份可切换账期。";
    }
    const trendLegend = el("financeTrendLegend");
    if (trendLegend) {
      trendLegend.innerHTML = isCustom
        ? `
          <span class="finance-legend-item"><span class="finance-legend-swatch rev"></span>营收(¥)</span>
          <span class="finance-legend-item"><span class="finance-legend-swatch pos"></span>盈利</span>
          <span class="finance-legend-item"><span class="finance-legend-swatch neg"></span>亏损</span>
          <span class="finance-legend-item"><span class="finance-legend-swatch line"></span>利润率</span>
          <span class="finance-legend-item"><span class="finance-legend-swatch unsettled"></span>广告未齐</span>
        `
        : `
          <span class="finance-legend-item"><span class="finance-legend-swatch rev"></span>营收(¥)</span>
          <span class="finance-legend-item"><span class="finance-legend-swatch pos"></span>盈利</span>
          <span class="finance-legend-item"><span class="finance-legend-swatch neg"></span>亏损</span>
          <span class="finance-legend-item"><span class="finance-legend-swatch est"></span>预估</span>
          <span class="finance-legend-item"><span class="finance-legend-swatch line"></span>利润率</span>
        `;
    }
    const trendFoot = el("financeTrendFoot");
    if (trendFoot) {
      trendFoot.innerHTML = isCustom
        ? `
          <span>按每日已同步订单、广告结算及 WFS 账单拆解，柱顶橙点表示当日广告未同步</span>
          <span>自定义周期按交易日口径实时核算，不绑定沃尔玛 28 天回款账期</span>
        `
        : `
          <span>空心圆点表示只有店铺汇总，斜纹柱为未结账预估</span>
          <span>月份为沃尔玛回款账期标签，自然月对比请按交易日期筛选</span>
        `;
    }
  }

  function customAnchorDate() {
    const meta = state.customData?.meta;
    const latestOrder = meta?.latestOrderDate || state.data?.meta?.estimateContext?.latestOrderDate;
    const latestAd = meta?.latestAdDate || state.data?.meta?.estimateContext?.latestAdDate;
    if (state.customOnlySettledAd && latestAd) {
      if (latestOrder && latestOrder < latestAd) return latestOrder;
      return latestAd;
    }
    return latestOrder || latestAd || todayIsoLocal();
  }

  function updateCustomPresetButtons() {
    el("financeCustomPresets")?.querySelectorAll("[data-custom-preset]").forEach((btn) => {
      const active = btn.dataset.customPreset === state.customPreset;
      btn.classList.toggle("active", active);
      btn.setAttribute("aria-pressed", String(active));
    });
  }

  function applyCustomPreset(preset) {
    state.customPreset = preset;
    const anchor = customAnchorDate();
    let start = anchor;
    let end = anchor;
    if (preset === "7d") {
      start = shiftIsoDate(anchor, -6);
    } else if (preset === "14d") {
      start = shiftIsoDate(anchor, -13);
    } else if (preset === "30d") {
      start = shiftIsoDate(anchor, -29);
    } else if (preset === "60d") {
      start = shiftIsoDate(anchor, -59);
    } else if (preset === "thisMonth") {
      start = `${anchor.slice(0, 7)}-01`;
      end = anchor;
    } else if (preset === "lastMonth") {
      const [y, m] = anchor.split("-").map(Number);
      const prevEndMs = Date.UTC(y, m - 1, 0);
      const prevEndDate = new Date(prevEndMs);
      start = `${prevEndDate.getUTCFullYear()}-${String(prevEndDate.getUTCMonth() + 1).padStart(2, "0")}-01`;
      end = formatIsoUtc(prevEndMs);
    }
    state.customRangeStart = start;
    state.customRangeEnd = end;
    setDateFieldValue(el("financeCustomStartDate"), start);
    setDateFieldValue(el("financeCustomEndDate"), end);
    updateCustomPresetButtons();
    loadCustomRange();
  }

  async function loadCustomRange() {
    state.customRequest?.abort();
    const request = new AbortController();
    state.customRequest = request;

    const params = new URLSearchParams({
      onlySettledAdDays: String(state.customOnlySettledAd),
      preferManualOnLowSample: String(state.customPreferManualRefund),
    });
    if (state.customRangeStart) params.set("startDate", state.customRangeStart);
    if (state.customRangeEnd) params.set("endDate", state.customRangeEnd);
    if (state.customFx) params.set("exchangeRate", state.customFx);
    if (state.customOffsite != null && state.customOffsite !== "") {
      params.set("offsiteFeeCny", state.customOffsite);
    }

    const scope = el("financeScopeMeta");
    scope?.setAttribute("aria-busy", "true");
    if (scope && !state.customData) scope.textContent = "正在按自定义时间核算利润…";

    try {
      const data = await fetchJson(`/custom-range?${params}`, { signal: request.signal });
      if (request.signal.aborted) return;
      state.customData = data;
      if (data.meta?.requestedStartDate) state.customRangeStart = data.meta.requestedStartDate;
      if (data.meta?.requestedEndDate) state.customRangeEnd = data.meta.requestedEndDate;
      if (state.viewMode === "custom") {
        renderAll();
      }
    } catch (error) {
      if (!request.signal.aborted) {
        const message = error.message || "加载自定义周期利润数据失败";
        if (scope && !state.customData) scope.textContent = message;
        const statusEl = el("financeCustomStatus");
        if (statusEl) statusEl.textContent = message;
        notify(message);
      }
    } finally {
      if (state.customRequest === request) {
        state.customRequest = null;
        scope?.removeAttribute("aria-busy");
      }
    }
  }

  async function loadRange(startMonth, endMonth) {
    state.overviewRequest?.abort();
    const request = new AbortController();
    state.overviewRequest = request;
    const estimateParams = estimateRequestParams();
    const params = new URLSearchParams(estimateParams);
    if (startMonth) params.set("startMonth", startMonth);
    if (endMonth) params.set("endMonth", endMonth);
    const scope = el("financeScopeMeta");
    scope?.setAttribute("aria-busy", "true");
    if (scope && !state.data) scope.textContent = "正在加载财务利润数据…";

    try {
      const data = await fetchJson(`/overview?${params}`, { signal: request.signal });
      if (request.signal.aborted) return;
      state.data = data;
      state.appliedEstimateParams = estimateParams;
      state.startMonth = data.meta?.selectedStartMonth || null;
      state.endMonth = data.meta?.selectedEndMonth || null;
      if (state.viewMode === "period") {
        renderAll();
      }
    } catch (error) {
      if (!request.signal.aborted) {
        const message = error.message || "加载财务利润数据失败";
        if (scope && !state.data) scope.textContent = message;
        notify(message);
      }
    } finally {
      if (state.overviewRequest === request) {
        state.overviewRequest = null;
        scope?.removeAttribute("aria-busy");
      }
    }
  }

  function renderAll() {
    syncViewModeChrome();
    if (state.viewMode === "custom") {
      renderCustomAll();
      return;
    }
    const data = state.data;
    if (!data || !data.meta || !data.meta.availableMonths?.length) {
      renderEmptyView();
      return;
    }
    renderToolbar();
    renderEstimateBar();
    renderKpis();
    renderTrendChart();
    renderBreakdown();
    renderFilterOptions();
    renderStyleTable();
    updatePageMetaText();
  }

  function renderCustomAll() {
    const data = state.customData;
    if (!data || !data.meta) {
      renderEmptyCustomView("正在加载自定义周期数据…");
      return;
    }
    renderCustomToolbar();
    renderCustomSummaryBar();
    if (!data.kpi) {
      renderEmptyCustomView(data.meta.emptyReason || "所选时间区间暂无可核算数据");
      updatePageMetaText();
      return;
    }
    renderCustomKpis();
    renderDailyTrendChart();
    renderBreakdown();
    renderFilterOptions();
    renderStyleTable();
    updatePageMetaText();
  }

  function renderEmptyCustomView(reason) {
    const kpiGrid = el("financeKpiGrid");
    if (kpiGrid) {
      kpiGrid.innerHTML = `<div class="finance-empty" style="grid-column:1/-1"><strong>暂无可核算数据</strong>${escapeHtml(reason)}</div>`;
    }
    if (el("financeTrendChart")) el("financeTrendChart").innerHTML = `<div class="finance-empty">${escapeHtml(reason)}</div>`;
    if (el("financeBreakdownBody")) el("financeBreakdownBody").innerHTML = `<div class="finance-empty">暂无损益结构数据</div>`;
    if (el("financeStyleBody")) el("financeStyleBody").innerHTML = `<tr><td colspan="13" class="finance-empty">暂无款号利润明细</td></tr>`;
    if (el("financeStyleFoot")) el("financeStyleFoot").replaceChildren();
    if (el("financeStyleBadges")) el("financeStyleBadges").replaceChildren();
    if (el("financeMissingNotice")) el("financeMissingNotice").hidden = true;
  }

  function renderCustomToolbar() {
    const { meta } = state.customData;
    const accountBadge = el("financeAccountBadge");
    if (accountBadge) accountBadge.textContent = [meta.accountCode, meta.companyName].filter(Boolean).join(" · ");

    const scopeEl = el("financeScopeMeta");
    if (scopeEl) {
      if (meta.effectiveStartDate && meta.effectiveEndDate) {
        const rangeText = meta.effectiveStartDate === meta.effectiveEndDate
          ? `<strong>${escapeHtml(meta.effectiveStartDate)}</strong>（1 天）`
          : `<strong>${escapeHtml(meta.effectiveStartDate)} 至 ${escapeHtml(meta.effectiveEndDate)}</strong> · 共 ${meta.effectiveDays} 天`;
        const excl = meta.excludedUnsettledAdDays > 0
          ? ` · 已排除 ${meta.excludedUnsettledAdDays} 天未结算广告日`
          : "";
        scopeEl.innerHTML = `<span class="finance-tag est">自定义周期</span> ${rangeText} · 汇率 <span class="mono">${num(meta.exchangeRateUsed).toFixed(4)}</span>${excl}`;
      } else {
        scopeEl.innerHTML = `<span class="finance-tag est">自定义周期</span> ${escapeHtml(meta.emptyReason || "请选择起止日期")}`;
      }
    }

    setDateFieldValue(el("financeCustomStartDate"), meta.requestedStartDate || state.customRangeStart || "");
    setDateFieldValue(el("financeCustomEndDate"), meta.requestedEndDate || state.customRangeEnd || "");
    const onlyAdEl = el("financeCustomOnlySettledAd");
    if (onlyAdEl) onlyAdEl.checked = Boolean(meta.onlySettledAdDays);
    const lowSampleEl = el("financeCustomPreferManualRefund");
    if (lowSampleEl) lowSampleEl.checked = Boolean(meta.preferManualOnLowSample);
    const fxEl = el("financeCustomFx");
    if (fxEl && document.activeElement !== fxEl) {
      fxEl.value = meta.exchangeRateUsed != null ? num(meta.exchangeRateUsed).toFixed(4) : "";
    }
    const offEl = el("financeCustomOffsite");
    if (offEl && document.activeElement !== offEl) {
      offEl.value = meta.offsiteFeeCnyUsed != null ? num(meta.offsiteFeeCnyUsed).toFixed(2) : "0.00";
    }
    const statusEl = el("financeCustomStatus");
    if (statusEl) statusEl.textContent = "";
    updateCustomPresetButtons();
  }

  function renderCustomSummaryBar() {
    const bar = el("financeEstimateBar");
    const meta = state.customData?.meta;
    if (!bar || !meta) return;
    bar.hidden = false;

    const calRange = meta.calibrationMonths?.length
      ? `${meta.calibrationMonths[0]}~${meta.calibrationMonths[meta.calibrationMonths.length - 1]}`
      : "工作台参数";

    const effDays = meta.effectiveDays || 0;
    const adStatus = observedCoverage(meta.latestAdDate, meta.effectiveStartDate, meta.effectiveEndDate, meta.adCoveredDays, effDays);
    const orderStatus = observedCoverage(meta.latestOrderDate, meta.effectiveStartDate, meta.effectiveEndDate);
    const coverageItems = effDays > 0
      ? [
          dataCoverage("订单", orderStatus, meta.latestOrderDate),
          dataCoverage("广告", adStatus, meta.latestAdDate, false, meta.adCoveredDays, effDays),
          dataCoverage("WFS 配送", wfsCoverage(meta.wfsCoveredDays, effDays, meta.wfsActualUsed),
            meta.wfsCoveredThrough, true, meta.wfsCoveredDays, effDays),
          dataCoverage("WFS 仓储", wfsCoverage(meta.storageCoveredDays, effDays, meta.storageActualUsed),
            meta.storageCoveredThrough, true, meta.storageCoveredDays, effDays),
          dataCoverage("月度退款", wfsCoverage(meta.returnCoveredDays, effDays, meta.returnActualUsed),
            meta.returnCoveredThrough, true, meta.returnCoveredDays, effDays),
        ].join("")
      : [
          dataCoverage("订单", meta.latestOrderDate ? "实测" : "缺数据", meta.latestOrderDate),
          dataCoverage("广告", meta.latestAdDate ? "实测" : "缺数据", meta.latestAdDate),
        ].join("");

    const notes = [];
    if (meta.excludedUnsettledAdDays > 0) {
      notes.push(`请求结束日 ${meta.requestedEndDate} 晚于最近广告结算日 ${meta.latestAdDate}，已自动排除 ${meta.excludedUnsettledAdDays} 天无广告结算日期（实际统计至 ${meta.effectiveEndDate}）。`);
    }
    if (meta.preferManualOnLowSample && meta.lowSampleFallbackSkuCount > 0) {
      notes.push(`已启用低样本保护：共 ${meta.lowSampleFallbackSkuCount} 个款号因系统累计销量不足 ${meta.minRefundSoldSample} 件，已自动采用手工退款率。`);
    }
    if (effDays > 0 && meta.adCoveredDays < effDays) {
      notes.push(`所选周期内有 ${effDays - meta.adCoveredDays} 天缺少广告记录，对应日期利润可能偏高。`);
    }
    if (meta.refundCostRecoveryRate != null) {
      if (num(meta.refundCostRecoveryRate) <= 0) {
        notes.push("采购与头程按财务口径 100% 销量计提（不扣退货货本回收）；头程优先采用已结财务实结单价。");
      } else {
        notes.push(`使用已维护采购成本时，退款货本回收按 ${pct(meta.refundCostRecoveryRate, 0)} 计算。`);
      }
    }

    const badgeText = effDays > 0
      ? `自定义周期 · ${effDays} 天`
      : "自定义周期 · 无有效日期";
    const rangeDetail = effDays > 0
      ? `统计区间 ${meta.effectiveStartDate} 至 ${meta.effectiveEndDate} · 费率校准 ${calRange}`
      : `请求区间 ${meta.requestedStartDate || "—"} 至 ${meta.requestedEndDate || "—"}`;

    bar.innerHTML = `
      <div class="finance-est-info">
        <span class="finance-est-badge is-custom">${escapeHtml(badgeText)}</span>
        <span>${escapeHtml(rangeDetail)}</span>
        <span class="finance-est-source-note">按交易日实时汇总已同步订单、广告、WFS 配送/仓储账单及月度实退明细（仅计卖家承担实退，未覆盖日自动按款级退款率补齐）。</span>
        <ul class="finance-coverage-list" aria-label="自定义周期数据覆盖">${coverageItems}</ul>
        ${notes.map((n) => `<span class="finance-coverage-note">${escapeHtml(n)}</span>`).join("")}
      </div>
    `;
  }

  function renderCustomKpis() {
    const { meta, kpi } = state.customData;
    const grid = el("financeKpiGrid");
    if (!grid || !kpi) return;

    const days = Math.max(1, meta.effectiveDays || 1);
    const profitPos = num(kpi.grossProfitCny) >= 0;
    const dailyProfitCny = num(kpi.grossProfitCny) / days;
    const dailyRevUsd = num(kpi.salesRevenueUsd) / days;
    const dailyQty = num(kpi.salesQty) / days;
    const supplyTotal = num(kpi.purchaseCostCny) + num(kpi.firstLegFreightCny);
    const offsiteVal = num(kpi.offsiteFeeCny);
    const offsiteNote = Math.abs(offsiteVal) >= 0.01
      ? ` · 站外 ${offsiteVal > 0 ? cnyShort(offsiteVal) : `冲回 ${cnyShort(Math.abs(offsiteVal))}`}`
      : "";
    const showOpProfit = meta.operatingProfitCny != null && Math.abs(num(kpi.inventoryReimbursementUsd)) >= 0.01;

    grid.innerHTML = `
      <article class="finance-kpi-card featured ${profitPos ? "is-profit" : "is-loss"}">
        <div class="finance-kpi-head">
          <span class="finance-kpi-label">周期毛利 (CNY)</span>
          <span class="finance-delta flat">共 ${days} 天</span>
        </div>
        <div class="finance-kpi-value ${profitPos ? "pos" : "neg"}">${cny(kpi.grossProfitCny)}</div>
        <div class="finance-kpi-sub">利润率 <span class="mono">${pct(kpi.profitMargin, 2)}</span> · 日均毛利 <span class="mono">${cnyShort(dailyProfitCny)}</span></div>
        ${showOpProfit ? `<div class="finance-kpi-sub" title="剔除一次性库存赔偿后的经营利润参考">经营参考 <span class="mono">${cny(meta.operatingProfitCny)}</span></div>` : ""}
      </article>

      <article class="finance-kpi-card">
        <div class="finance-kpi-head">
          <span class="finance-kpi-label">周期销售额 (USD)</span>
        </div>
        <div class="finance-kpi-value">${usd(kpi.salesRevenueUsd)}</div>
        <div class="finance-kpi-sub">折合 <span class="mono">${cnyShort(kpi.salesRevenueCny)}</span> · 日均 <span class="mono">${usd(dailyRevUsd)}</span> · 件均 <span class="mono">${usd(kpi.avgSellingPriceUsd)}</span></div>
      </article>

      <article class="finance-kpi-card">
        <div class="finance-kpi-head">
          <span class="finance-kpi-label">平台结算净额</span>
        </div>
        <div class="finance-kpi-value">${usd(kpi.netSettlementUsd)}</div>
        <div class="finance-kpi-sub">折合 <span class="mono">${cnyShort(kpi.netSettlementCny)}</span> · 结算率 <span class="mono">${pct(kpi.settlementRatio, 1)}</span></div>
      </article>

      <article class="finance-kpi-card">
        <div class="finance-kpi-head">
          <span class="finance-kpi-label">周期销量</span>
        </div>
        <div class="finance-kpi-value">${intText(kpi.salesQty)} <span class="finance-kpi-unit">件</span></div>
        <div class="finance-kpi-sub">日均 <span class="mono">${dailyQty.toFixed(1)}</span> 件 · 退款率 <span class="mono">${pct(kpi.unitRefundRate, 1)}</span> · 退款 <span class="mono">${intText(kpi.refundQty)}</span> 件</div>
      </article>

      <article class="finance-kpi-card">
        <div class="finance-kpi-head">
          <span class="finance-kpi-label">平台主要费率</span>
        </div>
        <div class="finance-rate-chips">
          <div class="finance-rate-chip"><span>WFS</span><strong>${pct(kpi.wfsFeeRate, 1)}</strong></div>
          <div class="finance-rate-chip"><span>佣金</span><strong>${pct(kpi.commissionRate, 1)}</strong></div>
          <div class="finance-rate-chip"><span>广告</span><strong>${pct(kpi.adSpendRate, 1)}</strong></div>
          <div class="finance-rate-chip"><span>仓储</span><strong>${pct(kpi.storageFeeRate, 1)}</strong></div>
        </div>
        <div class="finance-kpi-sub">退款额占收入 <span class="mono">${pct(kpi.refundAmountRate, 1)}</span></div>
      </article>

      <article class="finance-kpi-card">
        <div class="finance-kpi-head">
          <span class="finance-kpi-label">供应链成本 (CNY)</span>
        </div>
        <div class="finance-kpi-value">${cnyShort(supplyTotal)}</div>
        <div class="finance-kpi-sub">采购 <span class="mono">${pct(kpi.purchaseCostRate, 1)}</span> · 头程 <span class="mono">${pct(kpi.firstLegRate, 1)}</span>${offsiteNote}</div>
      </article>
    `;
  }

  function positionChartTooltipAt(wrap, tooltip, x, y) {
    if (!wrap || !tooltip || tooltip.hidden) return;
    const rect = wrap.getBoundingClientRect();
    tooltip.style.right = "auto";
    const tipW = tooltip.offsetWidth;
    const tipH = tooltip.offsetHeight;
    const maxLeft = Math.max(6, rect.width - tipW - 6);
    const preferredLeft = x + 14 + tipW > rect.width - 6 ? x - tipW - 14 : x + 14;
    const left = Math.max(6, Math.min(maxLeft, preferredLeft));
    const maxTop = Math.max(4, rect.height - tipH - 4);
    const top = Math.max(4, Math.min(maxTop, y - 24));
    tooltip.style.left = `${left}px`;
    tooltip.style.top = `${top}px`;
  }

  function positionChartTooltipForEvent(wrap, tooltip, event) {
    if (!wrap || !tooltip || tooltip.hidden || !event) return;
    const rect = wrap.getBoundingClientRect();
    positionChartTooltipAt(wrap, tooltip, event.clientX - rect.left, event.clientY - rect.top);
  }

  function positionChartTooltipForColumn(wrap, tooltip, col) {
    if (!wrap || !tooltip || tooltip.hidden || !col) return;
    const rect = wrap.getBoundingClientRect();
    const colRect = col.getBoundingClientRect();
    positionChartTooltipAt(
      wrap,
      tooltip,
      colRect.left - rect.left + colRect.width / 2,
      Math.max(28, colRect.top - rect.top + 24)
    );
  }

  function renderDailyTrendChart() {
    const wrap = el("financeTrendChart");
    const points = state.customData?.dailyTrend || [];
    if (!wrap) return;
    if (!points.length) {
      wrap.innerHTML = `<div class="finance-empty">所选区间暂无每日趋势数据</div>`;
      return;
    }

    const W = 820;
    const H = 296;
    const padL = 62;
    const padR = 50;
    const padT = 20;
    const padB = 46;
    const plotW = W - padL - padR;
    const plotH = H - padT - padB;

    const maxMoney = Math.max(
      200,
      ...points.map((p) => Math.max(num(p.salesRevenueCny), num(p.grossProfitCny), 0))
    );
    const minMoney = Math.min(0, ...points.map((p) => Math.min(num(p.grossProfitCny), 0)));
    const topMoney = maxMoney * 1.1;
    const bottomMoney = minMoney < 0 ? minMoney * 1.2 : 0;
    const totalMoneyRange = Math.max(1, topMoney - bottomMoney);
    const yMoney = (val) => padT + ((topMoney - val) / totalMoneyRange) * plotH;
    const zeroY = yMoney(0);

    const margins = points.filter((p) => num(p.salesRevenueCny) > 0).map((p) => num(p.profitMargin));
    const maxMargin = Math.max(0.25, ...(margins.length ? margins : [0.25]));
    const minMargin = Math.min(-0.25, ...(margins.length ? margins : [-0.25]));
    const marginTop = Math.min(1.0, Math.ceil(maxMargin * 10) / 10);
    const marginBottom = Math.max(-1.0, Math.floor(minMargin * 10) / 10);
    const marginSpan = Math.max(0.1, marginTop - marginBottom);
    const clampMargin = (v) => Math.max(marginBottom, Math.min(marginTop, v));
    const yMargin = (val) => padT + ((marginTop - clampMargin(val)) / marginSpan) * plotH;

    const step = plotW / points.length;
    const revBarW = Math.max(2, Math.min(22, step * 0.62));
    const profBarW = Math.max(1.5, Math.min(13, step * 0.38));

    const gridCount = 4;
    let gridSvg = "";
    for (let i = 0; i <= gridCount; i++) {
      const ratio = i / gridCount;
      const y = padT + ratio * plotH;
      const moneyTick = topMoney - ratio * totalMoneyRange;
      const marginTick = marginTop - ratio * marginSpan;
      gridSvg += `
        <line x1="${padL}" y1="${y.toFixed(1)}" x2="${W - padR}" y2="${y.toFixed(1)}" stroke="rgba(16,32,58,0.08)" stroke-dasharray="3 3"/>
        <text x="${padL - 8}" y="${(y + 4).toFixed(1)}" text-anchor="end" fill="#667994" font-size="10.5" font-family="var(--font-mono)">${formatAxisMoney(moneyTick)}</text>
        <text x="${W - padR + 8}" y="${(y + 4).toFixed(1)}" text-anchor="start" fill="#a9710b" font-size="10.5" font-family="var(--font-mono)">${(marginTick * 100).toFixed(0)}%</text>
      `;
    }
    gridSvg += `<line x1="${padL}" y1="${zeroY.toFixed(1)}" x2="${W - padR}" y2="${zeroY.toFixed(1)}" stroke="rgba(16,32,58,0.28)" stroke-width="1.2"/>`;

    const maxLabels = 10;
    const labelEvery = Math.max(1, Math.ceil(points.length / maxLabels));
    let barsSvg = "";
    const lineCoords = [];

    points.forEach((p, idx) => {
      const cx = padL + step * idx + step / 2;
      const revVal = num(p.salesRevenueCny);
      const profVal = num(p.grossProfitCny);
      const revTop = yMoney(Math.max(0, revVal));
      const revH = Math.max(0, zeroY - revTop);

      const profTop = profVal >= 0 ? yMoney(profVal) : zeroY;
      const profH = Math.max(1.2, Math.abs(yMoney(profVal) - zeroY));
      if (revVal > 0) {
        lineCoords.push({ x: cx, y: yMargin(num(p.profitMargin)), p });
      }

      const showLabel = idx % labelEvery === 0 || idx === points.length - 1;
      const shortDate = p.date.slice(5);
      const profFill = profVal >= 0 ? "#0b7d5f" : "#d0343a";
      const chartLabel = `${p.date} 营收 ${cny(p.salesRevenueCny)}，毛利 ${cny(p.grossProfitCny)}，利润率 ${pct(p.profitMargin, 1)}`;
      const unsettledDot = !p.adCovered
        ? `<circle cx="${cx.toFixed(1)}" cy="${Math.max(padT + 4, revTop - 5).toFixed(1)}" r="2.8" fill="#d97706" pointer-events="none"/>`
        : "";

      barsSvg += `
        <g class="finance-chart-col" tabindex="${idx === 0 ? "0" : "-1"}" role="graphics-symbol" aria-label="${escapeHtml(chartLabel)}" data-day-idx="${idx}">
          <rect class="fin-hit" x="${(padL + step * idx).toFixed(1)}" y="${padT}" width="${step.toFixed(1)}" height="${plotH + 22}" rx="3"/>
          <rect x="${(cx - revBarW / 2).toFixed(1)}" y="${revTop.toFixed(1)}" width="${revBarW.toFixed(1)}" height="${revH.toFixed(1)}" rx="${revBarW >= 6 ? 2.5 : 1}" fill="rgba(22,104,214,0.26)"/>
          <rect x="${(cx - profBarW / 2).toFixed(1)}" y="${profTop.toFixed(1)}" width="${profBarW.toFixed(1)}" height="${profH.toFixed(1)}" rx="${profBarW >= 4 ? 2 : 1}" fill="${profFill}"/>
          ${unsettledDot}
          ${showLabel ? `<text x="${cx.toFixed(1)}" y="${H - 12}" text-anchor="middle" fill="#4f6180" font-weight="550" font-size="10" font-family="var(--font-mono)">${shortDate}</text>` : ""}
        </g>
      `;
    });

    const pathD = lineCoords
      .map((pt, i) => `${i === 0 ? "M" : "L"}${pt.x.toFixed(1)},${pt.y.toFixed(1)}`)
      .join(" ");
    const showDots = points.length <= 45;
    const dotsSvg = showDots
      ? lineCoords.map((pt) => `<circle cx="${pt.x.toFixed(1)}" cy="${pt.y.toFixed(1)}" r="2.4" fill="#ffffff" stroke="#a9710b" stroke-width="1.8" pointer-events="none"/>`).join("")
      : "";

    wrap.innerHTML = `
      <svg class="finance-chart-svg" viewBox="0 0 ${W} ${H}" preserveAspectRatio="none" role="group" aria-label="自定义周期每日销售额与毛利趋势，可使用左右方向键浏览日期">
        ${gridSvg}
        ${barsSvg}
        ${pathD ? `<path d="${pathD}" fill="none" stroke="#a9710b" stroke-width="1.8" stroke-linejoin="round" stroke-linecap="round" pointer-events="none"/>` : ""}
        ${dotsSvg}
      </svg>
      <div class="finance-chart-tooltip" id="financeTrendTooltip" hidden></div>
    `;

    const tooltip = el("financeTrendTooltip");
    const columns = Array.from(wrap.querySelectorAll(".finance-chart-col"));
    columns.forEach((col) => {
      const idx = Number(col.dataset.dayIdx);
      const p = points[idx];
      const showTooltip = (event = null) => {
        if (!tooltip) return;
        const profCls = num(p.grossProfitCny) >= 0 ? "finance-num-pos" : "finance-num-neg";
        const supplyCny = num(p.purchaseCostCny) + num(p.firstLegCostCny);
        const adBadge = p.adCovered ? "广告实测" : "广告待同步";
        const wfsBadge = p.wfsActual ? "WFS实扣" : "WFS预估";
        tooltip.innerHTML = `
          <div class="tt-head">
            <span>${escapeHtml(p.date)} · ${escapeHtml(weekdayZh(p.date))}</span>
            <span class="tt-period">${escapeHtml(adBadge)} · ${escapeHtml(wfsBadge)}</span>
          </div>
          <div class="tt-row"><span>销售额</span><strong>${usd(p.salesRevenueUsd)} (${cnyShort(p.salesRevenueCny)})</strong></div>
          <div class="tt-row"><span>销量</span><strong>${intText(p.salesQty)} 件</strong></div>
          <div class="tt-row"><span>站内广告</span><strong>${usd(p.adSpendUsd)}</strong></div>
          <div class="tt-row"><span>WFS 配送</span><strong>${usd(p.wfsFeeUsd)}</strong></div>
          <div class="tt-row"><span>平台结算</span><strong>${usd(p.netSettlementUsd)} (${cnyShort(p.netSettlementCny)})</strong></div>
          <div class="tt-row"><span>采购 + 头程</span><strong>${cnyShort(supplyCny)}</strong></div>
          <div class="tt-row"><span>当日毛利</span><strong class="${profCls}">${cny(p.grossProfitCny)}</strong></div>
          <div class="tt-row"><span>当日利润率</span><strong class="${profCls}">${pct(p.profitMargin, 2)}</strong></div>
          ${!p.adCovered ? '<div class="tt-note">当日尚无广告结算记录，毛利可能偏高</div>' : ""}
        `;
        tooltip.hidden = false;
        if (event) {
          positionChartTooltipForEvent(wrap, tooltip, event);
        } else {
          positionChartTooltipForColumn(wrap, tooltip, col);
        }
      };
      col.addEventListener("mouseenter", (event) => showTooltip(event));
      col.addEventListener("focus", () => {
        wrap.querySelector('.finance-chart-col[tabindex="0"]')?.setAttribute("tabindex", "-1");
        col.setAttribute("tabindex", "0");
        showTooltip();
      });
      col.addEventListener("mousemove", (event) => {
        positionChartTooltipForEvent(wrap, tooltip, event);
      });
      col.addEventListener("mouseleave", () => {
        if (tooltip && document.activeElement !== col) tooltip.hidden = true;
      });
      col.addEventListener("blur", () => {
        if (tooltip) tooltip.hidden = true;
      });
      col.addEventListener("keydown", (event) => {
        if (event.key === "ArrowLeft" || event.key === "ArrowRight") {
          event.preventDefault();
          columns[idx + (event.key === "ArrowLeft" ? -1 : 1)]?.focus();
        }
      });
    });
  }

  function updatePageMetaText() {
    const pageMeta = document.getElementById("pageMeta");
    if (!pageMeta || !document.getElementById("view-finance")?.classList.contains("active")) return;
    if (state.viewMode === "custom") {
      const meta = state.customData?.meta;
      if (!meta) return;
      const acct = meta.accountCode || meta.companyName || "店铺";
      if (meta.effectiveStartDate && meta.effectiveEndDate) {
        pageMeta.textContent = `${acct} · 自定义时间 · ${meta.effectiveStartDate} 至 ${meta.effectiveEndDate}（${meta.effectiveDays} 天）`;
      } else {
        pageMeta.textContent = `${acct} · 自定义时间`;
      }
      return;
    }
    const meta = state.data?.meta;
    if (!meta) return;
    const tag = financePeriodLabel(meta);
    const rangeText = meta.selectedStartMonth === meta.selectedEndMonth
      ? `账期 ${meta.selectedStartMonth}${meta.selectedSettlementPeriod ? `（${meta.selectedSettlementPeriod}）` : ""}`
      : `账期 ${meta.selectedStartMonth} 至 ${meta.selectedEndMonth}（共 ${meta.selectedMonthCount} 期）`;
    pageMeta.textContent = `${meta.accountCode} · ${tag} · ${rangeText}`;
  }

  function renderEmptyView() {
    const accountBadge = el("financeAccountBadge");
    if (accountBadge) accountBadge.textContent = state.data?.meta?.accountCode || "";
    const scope = el("financeScopeMeta");
    if (scope) scope.textContent = "暂无可选账期";
    const kpiGrid = el("financeKpiGrid");
    if (kpiGrid) {
      kpiGrid.innerHTML = `<div class="finance-empty" style="grid-column:1/-1"><strong>暂无财务利润数据</strong>当前店铺工作区尚未导入月度财务利润表。</div>`;
    }
    if (el("financeEstimateBar")) el("financeEstimateBar").hidden = true;
    if (el("financeTrendChart")) el("financeTrendChart").innerHTML = '<div class="finance-empty">暂无月度趋势数据</div>';
    if (el("financeBreakdownBody")) el("financeBreakdownBody").innerHTML = '<div class="finance-empty">暂无损益数据</div>';
    if (el("financeStyleBody")) el("financeStyleBody").innerHTML = '<tr><td colspan="13" class="finance-empty">暂无款号利润明细</td></tr>';
    if (el("financeStyleFoot")) el("financeStyleFoot").replaceChildren();
    if (el("financeStyleBadges")) el("financeStyleBadges").replaceChildren();
    if (el("financeMissingNotice")) el("financeMissingNotice").hidden = true;
    if (el("financePresets")) el("financePresets").replaceChildren();
    if (el("financeStartMonth")) el("financeStartMonth").replaceChildren();
    if (el("financeEndMonth")) el("financeEndMonth").replaceChildren();
  }

  function renderToolbar() {
    const { meta, kpi } = state.data;
    const accountBadge = el("financeAccountBadge");
    if (accountBadge) accountBadge.textContent = [meta.accountCode, meta.companyName].filter(Boolean).join(" · ");
    const toggle = el("financeIncludeEstimate");
    if (toggle) toggle.checked = Boolean(meta.includeEstimate);

    const scopeEl = el("financeScopeMeta");
    if (scopeEl) {
      const isSingle = meta.selectedStartMonth === meta.selectedEndMonth;
      const modeTag = `<span class="finance-tag${meta.selectedHasEstimate ? " est" : ""}">${financePeriodLabel(meta)}</span> `;
      const rangeLabel = isSingle
        ? `${modeTag}账期 <strong>${escapeHtml(meta.selectedStartMonth)}</strong>${meta.selectedSettlementPeriod ? `（${escapeHtml(meta.selectedSettlementPeriod)}）` : ""}`
        : `${modeTag}账期 <strong>${escapeHtml(meta.selectedStartMonth)} 至 ${escapeHtml(meta.selectedEndMonth)}</strong> · 共 ${meta.selectedMonthCount} 期`;
      const fxText = kpi ? ` · ${isSingle ? "汇率" : "加权汇率"} <span class="mono">${num(kpi.avgExchangeRate).toFixed(4)}</span>` : "";
      const estCount = (meta.estimatedMonths || []).length;
      const estSummary = estCount > 0 ? ` + ${estCount} 期未结账预估` : "";
      scopeEl.innerHTML = `${rangeLabel}${fxText} · 财务正式 ${meta.totalStoreMonths} 期${estSummary}`;
    }

    const presetsEl = el("financePresets");
    if (presetsEl) {
      const focusedPreset = presetsEl.contains(document.activeElement)
        ? document.activeElement.dataset.finPreset
        : undefined;
      const estOptions = (meta.availableMonths || []).filter((m) => m.estimated);
      const presetDefs = [
        { id: "latest", label: `最新正式(${(meta.latestFinalMonth || "").slice(5)}月)`, est: false },
        ...estOptions.map((m) => ({
          id: `est:${m.month}`,
          label: `${m.month.slice(5)}月账期 · ${pendingPeriodLabel(m.estimateStage)}`,
          est: true,
        })),
        { id: "3m", label: "近3月正式", est: false },
        { id: "6m", label: "近6月正式", est: false },
        ...(meta.availableYears || []).map((y) => ({ id: `y${y}`, label: `${y}年`, est: false })),
        { id: "all", label: "全部", est: false },
      ];
      presetsEl.innerHTML = presetDefs
        .map((p) => {
          const active = state.activePreset === p.id;
          return `<button class="finance-preset-btn ${p.est ? "is-estimate" : ""} ${active ? "active" : ""}" type="button" data-fin-preset="${escapeHtml(p.id)}" aria-pressed="${active}">${escapeHtml(p.label)}</button>`;
        })
        .join("");
      if (focusedPreset) {
        Array.from(presetsEl.querySelectorAll("[data-fin-preset]"))
          .find((btn) => btn.dataset.finPreset === focusedPreset)?.focus({ preventScroll: true });
      }
    }

    const startSelect = el("financeStartMonth");
    const endSelect = el("financeEndMonth");
    if (startSelect && endSelect) {
      const buildOpts = (selected) => meta.availableMonths
        .slice()
        .reverse()
        .map((m) => {
          let suffix = "";
          if (m.estimated) {
            suffix = ` · ${pendingPeriodLabel(m.estimateStage)}${m.settlementPeriod ? ` (${m.settlementPeriod})` : ""}`;
          } else if (!m.hasStyleDetail) {
            suffix = " · 无单款";
          } else if (m.settlementPeriod) {
            suffix = ` (${m.settlementPeriod})`;
          }
          return `<option value="${escapeHtml(m.month)}" ${m.month === selected ? "selected" : ""}>${escapeHtml(m.month + suffix)}</option>`;
        })
        .join("");
      startSelect.innerHTML = buildOpts(meta.selectedStartMonth);
      endSelect.innerHTML = buildOpts(meta.selectedEndMonth);
    }
  }

  function renderEstimateBar() {
    const bar = el("financeEstimateBar");
    const ctx = state.data?.meta?.estimateContext;
    if (!bar) return;
    if (!ctx) {
      bar.hidden = true;
      bar.innerHTML = "";
      return;
    }

    bar.hidden = false;
    const isInProgress = ctx.stage === "IN_PROGRESS_ESTIMATE";
    const customDateRange = state.appliedEstimateParams?.has("customStartDate");
    const badgeText = ctx.customDatesEditable
      ? (customDateRange
          ? `未结账预估 · 自定义 ${ctx.elapsedDays} 天`
          : `${pendingPeriodLabel(ctx.stage)} · ${isInProgress ? `${ctx.elapsedDays}/${ctx.plannedDays}` : ctx.elapsedDays} 天`)
      : `未结账预估账期 ${(ctx.includedEstimateMonths || []).join("、")}`;

    const calRange = ctx.calibrationMonths?.length
      ? `${ctx.calibrationMonths[0]}~${ctx.calibrationMonths[ctx.calibrationMonths.length - 1]}`
      : "历史财务";
    const adCutoff = ctx.adCoveredThrough || ctx.latestAdDate;
    const adStatus = observedCoverage(adCutoff, ctx.periodStart, ctx.periodEnd, ctx.adCoveredDays, ctx.coverageDays);
    const coverageItems = [
      dataCoverage("订单", observedCoverage(ctx.latestOrderDate, ctx.periodStart, ctx.periodEnd), ctx.latestOrderDate),
      dataCoverage("广告", adStatus, adCutoff, false, ctx.adCoveredDays, ctx.coverageDays),
      dataCoverage("WFS 配送", wfsCoverage(ctx.wfsCoveredDays, ctx.coverageDays, ctx.wfsActualUsed),
        ctx.wfsCoveredThrough, true, ctx.wfsCoveredDays, ctx.coverageDays),
      dataCoverage("WFS 仓储", wfsCoverage(ctx.storageCoveredDays, ctx.coverageDays, ctx.storageActualUsed),
        ctx.storageCoveredThrough, true, ctx.storageCoveredDays, ctx.coverageDays),
      dataCoverage("月度退款", wfsCoverage(ctx.returnCoveredDays, ctx.coverageDays, ctx.returnActualUsed),
        ctx.returnCoveredThrough, true, ctx.returnCoveredDays, ctx.coverageDays),
    ].join("");

    const dateInputs = ctx.customDatesEditable
      ? `
        <div class="finance-est-field">
          <label for="financeEstStartDate">开始日期</label>
          <input id="financeEstStartDate" type="date" required value="${escapeHtml(ctx.periodStart || "")}">
        </div>
        <div class="finance-est-field">
          <label for="financeEstEndDate">结束日期</label>
          <input id="financeEstEndDate" type="date" required aria-describedby="financeEstimateStatus" value="${escapeHtml(ctx.periodEnd || "")}">
        </div>
      `
      : "";
    const offsiteInput = ctx.customDatesEditable
      ? `
        <div class="finance-est-field">
          <label for="financeEstOffsite">本期站外费（¥）</label>
          <input id="financeEstOffsite" type="number" step="0.01" value="${num(ctx.offsiteFeeCnyUsed).toFixed(2)}">
        </div>
      `
      : "";

    bar.innerHTML = `
      <div class="finance-est-info">
        <span class="finance-est-badge ${isInProgress ? "in-progress" : ""}">${escapeHtml(badgeText)}</span>
        <span>${ctx.customDatesEditable ? "交易日期" : "最近一期未结账预估"} ${escapeHtml(ctx.periodStart)} 至 ${escapeHtml(ctx.periodEnd)} · 费率校准 ${escapeHtml(calRange)}</span>
        <span class="finance-est-source-note">未结账部分的销量和美元销售额来自已同步订单。退款按费率估算，配送与仓储按账单覆盖计入，净回款和毛利为预估。</span>
        <ul class="finance-coverage-list" aria-label="未结账账期数据覆盖">${coverageItems}</ul>
        ${ctx.refundCostRecoveryRate != null ? '<span class="finance-coverage-note">' + (num(ctx.refundCostRecoveryRate) <= 0 ? '采购与头程按财务口径 100% 销量计提（不扣退货货本回收）；已导入月度退货表的日期直接采用卖家承担实退明细。' : ('使用已维护采购成本时，退款货本回收按 ' + pct(ctx.refundCostRecoveryRate, 0) + ' 估算。')) + '</span>' : ""}
        ${adStatus !== "实测" ? '<span class="finance-coverage-note">所选预估区间的部分广告费用待同步，利润可能偏高。</span>' : ""}
      </div>
      <form class="finance-est-controls" aria-label="重算财务预估" method="get" action="/api/finance/overview">
        ${dateInputs}
        <div class="finance-est-field">
          <label for="financeEstFx">预估汇率</label>
          <input id="financeEstFx" type="number" step="0.0001" min="0.0001" value="${num(ctx.exchangeRateUsed).toFixed(4)}">
        </div>
        ${offsiteInput}
        <button class="finance-est-apply" id="financeEstApply" type="submit">重算预估</button>
        <button class="finance-est-reset" id="financeEstReset" type="button">恢复默认</button>
        <span class="finance-coverage-note" id="financeEstimateStatus" role="status"></span>
      </form>
    `;
  }

  function renderKpis() {
    const { meta, kpi } = state.data;
    const previousKpi = meta.selectedHasEstimate ? null : state.data.previousKpi;
    const grid = el("financeKpiGrid");
    if (!grid || !kpi) return;

    const { selectedAllEstimate, selectedHasEstimate } = meta;
    const estimateLabel = (label) => selectedAllEstimate ? `预估${label}`
      : selectedHasEstimate ? `${label}（含预估）` : label;
    const profitLabel = selectedHasEstimate ? estimateLabel("毛利") : "财务毛利";
    const salesLabel = selectedAllEstimate ? "未结账订单销量" : selectedHasEstimate ? "销量（含未结账订单）" : "销量";
    const revenueLabel = selectedAllEstimate ? "未结账订单销售额" : selectedHasEstimate ? "销售额（含未结账订单）" : "销售收入";
    let salesSource = selectedAllEstimate ? "按已同步订单统计" : "";
    if (selectedHasEstimate && !selectedAllEstimate) {
      const selectedMonths = (state.data.monthlyTrend || []).filter((month) => month.inSelectedRange);
      const formalMonths = selectedMonths.filter((month) => !month.estimated);
      const pendingMonths = selectedMonths.filter((month) => month.estimated);
      const formalQty = formalMonths.reduce((sum, month) => sum + num(month.salesQty), 0);
      const pendingQty = pendingMonths.reduce((sum, month) => sum + num(month.salesQty), 0);
      salesSource = formalMonths.length && pendingMonths.length && formalQty + pendingQty === num(kpi.salesQty)
        ? `正式 ${intText(formalQty)} 件 · 未结账订单 ${intText(pendingQty)} 件`
        : "正式账期销量 + 未结账已同步订单";
    }
    const operatingProfit = meta.estimateContext?.operatingProfitCny;
    const profitPos = num(kpi.grossProfitCny) >= 0;
    const supplyTotal = num(kpi.purchaseCostCny) + num(kpi.firstLegFreightCny);
    const offsiteVal = num(kpi.offsiteFeeCny);
    const offsiteNote = Math.abs(offsiteVal) >= 0.01
      ? ` · 站外 ${offsiteVal > 0 ? cnyShort(offsiteVal) : `冲回 ${cnyShort(Math.abs(offsiteVal))}`}`
      : "";

    grid.innerHTML = `
      <article class="finance-kpi-card featured ${profitPos ? "is-profit" : "is-loss"}">
        <div class="finance-kpi-head">
          <span class="finance-kpi-label">${profitLabel} (CNY)</span>
          ${deltaBadge(kpi.grossProfitCny, previousKpi?.grossProfitCny, "cny")}
        </div>
        <div class="finance-kpi-value ${profitPos ? "pos" : "neg"}">${cny(kpi.grossProfitCny)}</div>
        <div class="finance-kpi-sub">${estimateLabel("利润率")} <span class="mono">${pct(kpi.profitMargin, 2)}</span> ${deltaBadge(kpi.profitMargin, previousKpi?.profitMargin, "pp")}</div>
        ${operatingProfit != null ? `<div class="finance-kpi-sub" title="预估段利润扣除单列的库存赔偿，采购成本中已有的冲回按原口径保留">预估段经营参考 <span class="mono">${cny(operatingProfit)}</span></div>` : ""}
      </article>

      <article class="finance-kpi-card">
        <div class="finance-kpi-head">
          <span class="finance-kpi-label">${revenueLabel} (USD)</span>
          ${deltaBadge(kpi.salesRevenueUsd, previousKpi?.salesRevenueUsd, "percent")}
        </div>
        <div class="finance-kpi-value">${usd(kpi.salesRevenueUsd)}</div>
        <div class="finance-kpi-sub">${selectedAllEstimate ? "按预估汇率折合" : "折合"} <span class="mono">${cnyShort(kpi.salesRevenueCny)}</span> · 件均售价 <span class="mono">${usd(kpi.avgSellingPriceUsd)}</span></div>
      </article>

      <article class="finance-kpi-card">
        <div class="finance-kpi-head">
          <span class="finance-kpi-label">${estimateLabel("平台结算净额")}</span>
          ${deltaBadge(kpi.netSettlementUsd, previousKpi?.netSettlementUsd, "percent")}
        </div>
        <div class="finance-kpi-value">${usd(kpi.netSettlementUsd)}</div>
        <div class="finance-kpi-sub">折合 <span class="mono">${cnyShort(kpi.netSettlementCny)}</span> · 结算率 <span class="mono">${pct(kpi.settlementRatio, 1)}</span></div>
      </article>

      <article class="finance-kpi-card">
        <div class="finance-kpi-head">
          <span class="finance-kpi-label">${salesLabel}</span>
          ${deltaBadge(kpi.salesQty, previousKpi?.salesQty, "percent")}
        </div>
        <div class="finance-kpi-value">${intText(kpi.salesQty)} <span class="finance-kpi-unit">件</span></div>
        ${salesSource ? `<div class="finance-kpi-sub">${salesSource}</div>` : ""}
        <div class="finance-kpi-sub">${estimateLabel("退款率")} <span class="mono">${pct(kpi.unitRefundRate, 1)}</span> · ${estimateLabel("退款")} <span class="mono">${intText(kpi.refundQty)}</span> 件 · ${estimateLabel("退货")} <span class="mono">${intText(kpi.returnQty)}</span> 件</div>
      </article>

      <article class="finance-kpi-card">
        <div class="finance-kpi-head">
          <span class="finance-kpi-label">${selectedHasEstimate ? "平台主要费率（含预估）" : "平台主要费率"}</span>
        </div>
        <div class="finance-rate-chips">
          <div class="finance-rate-chip"><span>WFS</span><strong>${pct(kpi.wfsFeeRate, 1)}</strong></div>
          <div class="finance-rate-chip"><span>佣金</span><strong>${pct(kpi.commissionRate, 1)}</strong></div>
          <div class="finance-rate-chip"><span>广告</span><strong>${pct(kpi.adSpendRate, 1)}</strong></div>
          <div class="finance-rate-chip"><span>仓储</span><strong>${pct(kpi.storageFeeRate, 1)}</strong></div>
        </div>
        <div class="finance-kpi-sub">${estimateLabel("退款额")}占收入 <span class="mono">${pct(kpi.refundAmountRate, 1)}</span></div>
      </article>

      <article class="finance-kpi-card">
        <div class="finance-kpi-head">
          <span class="finance-kpi-label">${estimateLabel("供应链成本")} (CNY)</span>
        </div>
        <div class="finance-kpi-value">${cnyShort(supplyTotal)}</div>
        <div class="finance-kpi-sub">采购 <span class="mono">${pct(kpi.purchaseCostRate, 1)}</span> · 头程 <span class="mono">${pct(kpi.firstLegRate, 1)}</span>${offsiteNote}</div>
      </article>
    `;
  }

  function renderTrendChart() {
    const wrap = el("financeTrendChart");
    const modeEl = el("financeChartMode");
    if (!wrap || !state.data?.monthlyTrend?.length) return;

    if (modeEl) {
      modeEl.querySelectorAll("[data-chart-mode]").forEach((btn) => {
        const active = btn.dataset.chartMode === state.chartMode;
        btn.classList.toggle("active", active);
        btn.setAttribute("aria-pressed", String(active));
      });
    }

    const allPoints = state.data.monthlyTrend;
    const points = state.chartMode === "range"
      ? allPoints.filter((p) => p.inSelectedRange)
      : allPoints;
    if (!points.length) {
      wrap.innerHTML = `<div class="finance-empty">所选区间暂无月度趋势数据</div>`;
      return;
    }
    const focusedMonth = wrap.querySelector(".finance-chart-col:focus")?.dataset.month;
    const firstFocusableMonth = points.find((point) => point.month === focusedMonth)?.month
      || points.find((point) => point.inSelectedRange)?.month
      || points[0].month;

    const W = 820;
    const H = 296;
    const padL = 62;
    const padR = 50;
    const padT = 20;
    const padB = 46;
    const plotW = W - padL - padR;
    const plotH = H - padT - padB;

    const maxMoney = Math.max(
      1000,
      ...points.map((p) => Math.max(num(p.salesRevenueCny), num(p.grossProfitCny), 0))
    );
    const minMoney = Math.min(0, ...points.map((p) => Math.min(num(p.grossProfitCny), 0)));
    const topMoney = maxMoney * 1.08;
    const bottomMoney = minMoney < 0 ? minMoney * 1.18 : 0;
    const totalMoneyRange = Math.max(1, topMoney - bottomMoney);
    const yMoney = (val) => padT + ((topMoney - val) / totalMoneyRange) * plotH;
    const zeroY = yMoney(0);

    const maxMargin = Math.max(0.25, ...points.map((p) => num(p.profitMargin)));
    const minMargin = Math.min(-0.25, ...points.map((p) => num(p.profitMargin)));
    const marginTop = Math.ceil(maxMargin * 10) / 10;
    const marginBottom = Math.floor(minMargin * 10) / 10;
    const marginSpan = Math.max(0.1, marginTop - marginBottom);
    const yMargin = (val) => padT + ((marginTop - val) / marginSpan) * plotH;

    const step = plotW / points.length;
    const revBarW = Math.max(6, Math.min(20, step * 0.54));
    const profBarW = Math.max(4, Math.min(12, step * 0.32));

    const gridCount = 4;
    let gridSvg = "";
    for (let i = 0; i <= gridCount; i++) {
      const ratio = i / gridCount;
      const y = padT + ratio * plotH;
      const moneyTick = topMoney - ratio * totalMoneyRange;
      const marginTick = marginTop - ratio * marginSpan;
      gridSvg += `
        <line x1="${padL}" y1="${y.toFixed(1)}" x2="${W - padR}" y2="${y.toFixed(1)}" stroke="rgba(16,32,58,0.08)" stroke-dasharray="3 3"/>
        <text x="${padL - 8}" y="${(y + 4).toFixed(1)}" text-anchor="end" fill="#667994" font-size="10.5" font-family="var(--font-mono)">${formatAxisMoney(moneyTick)}</text>
        <text x="${W - padR + 8}" y="${(y + 4).toFixed(1)}" text-anchor="start" fill="#a9710b" font-size="10.5" font-family="var(--font-mono)">${(marginTick * 100).toFixed(0)}%</text>
      `;
    }
    gridSvg += `<line x1="${padL}" y1="${zeroY.toFixed(1)}" x2="${W - padR}" y2="${zeroY.toFixed(1)}" stroke="rgba(16,32,58,0.28)" stroke-width="1.2"/>`;

    const showEveryLabel = points.length > 18 ? 3 : points.length > 12 ? 2 : 1;
    let barsSvg = "";
    const lineCoords = [];

    points.forEach((p, idx) => {
      const cx = padL + step * idx + step / 2;
      const revVal = num(p.salesRevenueCny);
      const profVal = num(p.grossProfitCny);
      const revTop = yMoney(Math.max(0, revVal));
      const revH = Math.max(0, zeroY - revTop);

      const profTop = profVal >= 0 ? yMoney(profVal) : zeroY;
      const profH = Math.max(1.5, Math.abs(yMoney(profVal) - zeroY));
      const marginY = yMargin(num(p.profitMargin));
      lineCoords.push({ x: cx, y: marginY, p });

      const dimmed = state.chartMode === "all" && !p.inSelectedRange;
      const showLabel = idx % showEveryLabel === 0 || idx === points.length - 1 || p.estimated;
      const shortMonth = p.estimated ? `${p.month.slice(5)}估` : p.month.slice(2);

      const revFill = p.estimated
        ? "url(#finMainHatchBlue)"
        : (p.inSelectedRange ? "rgba(22,104,214,0.30)" : "rgba(22,104,214,0.18)");
      const profFill = p.estimated
        ? (profVal >= 0 ? "url(#finMainHatchGreen)" : "url(#finMainHatchRed)")
        : (profVal >= 0 ? "#0b7d5f" : "#d0343a");
      const estStroke = p.estimated
        ? `stroke="${profVal >= 0 ? "#0b7d5f" : "#d0343a"}" stroke-width="1.1" stroke-dasharray="2.5 1.5"`
        : "";
      const revStroke = p.estimated
        ? `stroke="rgba(22,104,214,0.55)" stroke-width="0.9" stroke-dasharray="2.5 1.5"`
        : "";

      const chartLabel = `${p.month} ${p.estimated ? pendingPeriodLabel(p.estimateStage) : "财务正式"}，${p.estimated ? "预估毛利" : "毛利"} ${cny(p.grossProfitCny)}，选择账期`;
      barsSvg += `
        <g class="finance-chart-col ${dimmed ? "is-dimmed" : ""}" tabindex="${p.month === firstFocusableMonth ? "0" : "-1"}" role="button" aria-label="${escapeHtml(chartLabel)}" data-trend-idx="${idx}" data-month="${escapeHtml(p.month)}">
          <rect class="fin-hit" x="${(padL + step * idx).toFixed(1)}" y="${padT}" width="${step.toFixed(1)}" height="${plotH + 22}" rx="4"/>
          <rect x="${(cx - revBarW / 2).toFixed(1)}" y="${revTop.toFixed(1)}" width="${revBarW.toFixed(1)}" height="${revH.toFixed(1)}" rx="3" fill="${revFill}" ${revStroke}/>
          <rect x="${(cx - profBarW / 2).toFixed(1)}" y="${profTop.toFixed(1)}" width="${profBarW.toFixed(1)}" height="${profH.toFixed(1)}" rx="2.5" fill="${profFill}" ${estStroke}/>
          ${!p.hasStyleDetail && !p.estimated ? `<circle cx="${cx.toFixed(1)}" cy="${H - padB + 9}" r="3" fill="#ffffff" stroke="#a9710b" stroke-width="1.5"/>` : ""}
          ${showLabel ? `<text x="${cx.toFixed(1)}" y="${H - 12}" text-anchor="middle" fill="${p.estimated ? "#1655b8" : (p.inSelectedRange ? "#10203a" : "#667994")}" font-weight="${p.inSelectedRange || p.estimated ? "700" : "500"}" font-size="10.5" font-family="var(--font-mono)">${shortMonth}</text>` : ""}
        </g>
      `;
    });

    // Draw solid margin line across finalized months + dashed segment into estimated months
    const actualLine = lineCoords.filter((pt) => !pt.p.estimated);
    const estStartIdx = actualLine.length > 0 ? actualLine.length - 1 : 0;
    const estLine = lineCoords.slice(estStartIdx);

    const actualPathD = actualLine
      .map((pt, i) => `${i === 0 ? "M" : "L"}${pt.x.toFixed(1)},${pt.y.toFixed(1)}`)
      .join(" ");
    const estPathD = estLine.length > 1 && lineCoords.some((pt) => pt.p.estimated)
      ? estLine.map((pt, i) => `${i === 0 ? "M" : "L"}${pt.x.toFixed(1)},${pt.y.toFixed(1)}`).join(" ")
      : "";

    const dotsSvg = lineCoords
      .map((pt) => {
        const dimmed = state.chartMode === "all" && !pt.p.inSelectedRange;
        const stroke = pt.p.estimated ? "#1668d6" : "#a9710b";
        return `<circle cx="${pt.x.toFixed(1)}" cy="${pt.y.toFixed(1)}" r="${pt.p.inSelectedRange || pt.p.estimated ? 3.3 : 2.3}" fill="#ffffff" stroke="${stroke}" stroke-width="2" opacity="${dimmed ? 0.45 : 1}" pointer-events="none"/>`;
      })
      .join("");

    wrap.innerHTML = `
      <svg class="finance-chart-svg" viewBox="0 0 ${W} ${H}" preserveAspectRatio="none" role="group" aria-label="账号财务账期销售额与利润趋势，可使用左右方向键浏览月份">
        ${svgHatchDefs("finMain")}
        ${gridSvg}
        ${barsSvg}
        ${actualPathD ? `<path d="${actualPathD}" fill="none" stroke="#a9710b" stroke-width="2" stroke-linejoin="round" stroke-linecap="round" pointer-events="none"/>` : ""}
        ${estPathD ? `<path d="${estPathD}" fill="none" stroke="#1668d6" stroke-width="2" stroke-dasharray="4 3" stroke-linejoin="round" stroke-linecap="round" pointer-events="none"/>` : ""}
        ${dotsSvg}
      </svg>
      <div class="finance-chart-tooltip" id="financeTrendTooltip" hidden></div>
    `;

    const tooltip = el("financeTrendTooltip");
    const columns = Array.from(wrap.querySelectorAll(".finance-chart-col"));
    columns.forEach((col) => {
      const idx = Number(col.dataset.trendIdx);
      const p = points[idx];
      const showTooltip = (event = null) => {
        if (!tooltip) return;
        const profCls = num(p.grossProfitCny) >= 0 ? "finance-num-pos" : "finance-num-neg";
        const noteHtml = p.estimated
          ? '<div class="tt-note" style="color:#1655b8">销量和美元销售额按已同步订单统计</div>'
          : (!p.hasStyleDetail
              ? `<div class="tt-note">该月仅有店铺汇总，无单款明细</div>`
              : `<div class="tt-note" style="color:var(--steel-copy)">点击柱子可直接切换到该月</div>`);

        tooltip.innerHTML = `
          <div class="tt-head">
            <span>${escapeHtml(p.month)}${p.estimated ? ` <span class="finance-tag est">${pendingPeriodLabel(p.estimateStage)}</span>` : ""}</span>
            <span class="tt-period">${p.settlementPeriod ? escapeHtml(p.settlementPeriod) : `汇率 ${num(p.exchangeRate).toFixed(4)}`}</span>
          </div>
          <div class="tt-row"><span>${p.estimated ? "订单销售额" : "销售收入"}</span><strong>${usd(p.salesRevenueUsd)} (${cnyShort(p.salesRevenueCny)})</strong></div>
          <div class="tt-row"><span>${p.estimated ? "预估平台结算" : "平台结算"}</span><strong>${usd(p.netSettlementUsd)} (${cnyShort(p.netSettlementCny)})</strong></div>
          <div class="tt-row"><span>${p.estimated ? "预估毛利" : "最终毛利"}</span><strong class="${profCls}">${cny(p.grossProfitCny)}</strong></div>
          <div class="tt-row"><span>${p.estimated ? "预估利润率" : "利润率"}</span><strong class="${profCls}">${pct(p.profitMargin, 2)}</strong></div>
          <div class="tt-row"><span>${p.estimated ? "已同步订单销量" : "销量"}</span><strong>${intText(p.salesQty)} 件</strong></div>
          <div class="tt-row"><span>${p.estimated ? "预估退款率" : "退款率"}</span><strong>${pct(p.unitRefundRate, 1)}</strong></div>
          ${noteHtml}
        `;
        tooltip.hidden = false;
        if (event) {
          positionChartTooltipForEvent(wrap, tooltip, event);
        } else {
          positionChartTooltipForColumn(wrap, tooltip, col);
        }
      };
      const selectMonth = () => {
        state.activePreset = p.estimated ? `est:${p.month}` : (p.month === state.data?.meta?.latestFinalMonth ? "latest" : "custom");
        clearEstimateOverrides();
        loadRange(p.month, p.month);
      };
      col.addEventListener("mouseenter", (event) => showTooltip(event));
      col.addEventListener("focus", () => {
        wrap.querySelector('.finance-chart-col[tabindex="0"]')?.setAttribute("tabindex", "-1");
        col.setAttribute("tabindex", "0");
        showTooltip();
      });
      col.addEventListener("mousemove", (event) => {
        positionChartTooltipForEvent(wrap, tooltip, event);
      });
      col.addEventListener("mouseleave", () => {
        if (tooltip && document.activeElement !== col) tooltip.hidden = true;
      });
      col.addEventListener("blur", () => {
        if (tooltip) tooltip.hidden = true;
      });
      col.addEventListener("click", selectMonth);
      col.addEventListener("keydown", (event) => {
        switch (event.key) {
          case "Enter":
          case " ":
            event.preventDefault();
            if (!event.repeat) selectMonth();
            break;
          case "ArrowLeft":
          case "ArrowRight":
            event.preventDefault();
            columns[idx + (event.key === "ArrowLeft" ? -1 : 1)]?.focus();
            break;
        }
      });
    });
    if (focusedMonth) columns.find((column) => column.dataset.month === focusedMonth)?.focus({ preventScroll: true });
  }

  function formatAxisMoney(val) {
    const abs = Math.abs(val);
    const sign = val < 0 ? "-" : "";
    if (abs >= 10000) return `${sign}¥${(abs / 10000).toFixed(abs >= 100000 ? 0 : 1)}万`;
    if (abs >= 1000) return `${sign}¥${(abs / 1000).toFixed(0)}k`;
    return `${sign}¥${Math.round(abs)}`;
  }

  function renderBreakdown() {
    const body = el("financeBreakdownBody");
    const payload = activePayload();
    const isCustom = state.viewMode === "custom";
    const items = payload?.costBreakdown || [];
    const meta = payload?.meta;
    const showSource = isCustom || Boolean(meta?.selectedHasEstimate);
    if (!body) return;
    if (!items.length) {
      body.innerHTML = `<div class="finance-empty">暂无损益结构数据</div>`;
      return;
    }

    const rowsHtml = items.map((item) => {
      const share = num(item.shareOfRevenue);
      const barPct = Math.min(100, Math.abs(share) * 100);
      const isProfit = item.group === "PROFIT";
      const isRevenue = item.group === "REVENUE";
      const isSubtotal = item.group === "SUBTOTAL";
      const isCost = item.group === "CNY_COST";
      const sourceTag = isRevenue && showSource
        ? (isCustom || meta.selectedAllEstimate ? "已同步订单" : "正式账期 + 已同步订单")
        : item.sourceTag;
      const rowCls = isProfit
        ? `is-profit ${num(item.amountCny) >= 0 ? "pos" : "neg"}`
        : isRevenue ? "is-revenue"
        : isSubtotal ? "is-subtotal" : "";

      const barCls = isRevenue ? "rev"
        : isSubtotal ? "subtotal"
        : isProfit ? (num(item.amountCny) >= 0 ? "pos" : "neg")
        : isCost ? (num(item.amountCny) <= 0 ? "cost" : "pos")
        : (num(item.amountCny) <= 0 ? "deduct" : "pos");

      const cnyCls = isProfit
        ? (num(item.amountCny) >= 0 ? "pos" : "neg")
        : (num(item.amountCny) > 0 && !isRevenue && !isSubtotal ? "pos" : "");

      return `
        <div class="finance-bd-row ${rowCls}">
          <span class="finance-bd-label" title="${escapeHtml(item.label)}">${escapeHtml(item.label)}${sourcePillHtml(sourceTag, showSource)}</span>
          <div class="finance-bd-bar-track">
            <div class="finance-bd-bar ${barCls}" style="width:${barPct.toFixed(1)}%"></div>
          </div>
          <span class="finance-bd-num">${pct(share, 1)}</span>
          <span class="finance-bd-num ${item.amountUsd == null ? "muted" : ""}">${item.amountUsd == null ? "—" : usd(item.amountUsd)}</span>
          <span class="finance-bd-num ${cnyCls}">${cnyShort(item.amountCny)}</span>
        </div>
      `;
    }).join("");

    body.innerHTML = `
      <div class="finance-bd-head">
        <span>科目</span>
        <span>占收入比例</span>
        <span>占比</span>
        <span>美元</span>
        <span>人民币</span>
      </div>
      <div class="finance-breakdown-list">${rowsHtml}</div>
    `;
  }

  function renderFilterOptions() {
    const payload = activePayload();
    const opts = payload?.filterOptions || { categories: [], seasons: [], statuses: [] };
    const fill = (selectId, placeholder, list, currentVal) => {
      const sel = el(selectId);
      if (!sel) return;
      sel.innerHTML = `<option value="">${placeholder}</option>` + list
        .map((v) => `<option value="${escapeHtml(v)}" ${v === currentVal ? "selected" : ""}>${escapeHtml(v)}</option>`)
        .join("");
      if (currentVal && !list.includes(currentVal)) {
        sel.value = "";
        return "";
      }
      return currentVal;
    };
    state.categoryFilter = fill("financeCategoryFilter", "全部类目", opts.categories || [], state.categoryFilter);
    state.seasonFilter = fill("financeSeasonFilter", "全部季节", opts.seasons || [], state.seasonFilter);
    const statuses = [...(opts.statuses || [])];
    if (!statuses.includes("清算") && (payload?.styles || []).some(isClearanceStyle)) statuses.push("清算");
    state.statusFilter = fill("financeStatusFilter", "全部状态", statuses, state.statusFilter);
  }

  function isClearanceStatus(status) {
    return String(status || "").includes("清算");
  }

  function isClearanceStyle(s) {
    return Boolean(s?.clearance) || isClearanceStatus(s?.listingStatus);
  }

  function displayListingStatus(s) {
    return isClearanceStyle(s) ? "清算" : (s?.listingStatus || "");
  }

  function filteredStyles() {
    const all = activePayload()?.styles || [];
    const q = state.search.toLowerCase();
    const list = all.filter((s) => {
      if (state.hideClearance && isClearanceStyle(s)) return false;
      if (state.profitFilter === "profit" && !(num(s.profitCny) > 0)) return false;
      if (state.profitFilter === "loss" && !(num(s.profitCny) < 0)) return false;
      if (state.categoryFilter && s.category !== state.categoryFilter) return false;
      if (state.seasonFilter && s.season !== state.seasonFilter) return false;
      if (state.statusFilter && displayListingStatus(s) !== state.statusFilter) return false;
      if (q) {
        const hay = `${s.parentSku} ${s.productName || ""} ${s.category || ""} ${s.season || ""}`.toLowerCase();
        if (!hay.includes(q)) return false;
      }
      return true;
    });

    const dir = state.sortDir === "asc" ? 1 : -1;
    list.sort((a, b) => {
      if (state.sortKey === "parentSku") {
        return dir * String(a.parentSku).localeCompare(String(b.parentSku), "zh-CN", { numeric: true });
      }
      if (state.sortKey === "supplyCost") {
        const av = num(a.purchaseCostCny) + num(a.firstLegCostCny);
        const bv = num(b.purchaseCostCny) + num(b.firstLegCostCny);
        return dir * (av - bv);
      }
      return dir * (num(a[state.sortKey]) - num(b[state.sortKey]));
    });
    return list;
  }

  function renderStyleTable() {
    const isCustom = state.viewMode === "custom";
    const payload = activePayload();
    if (!payload?.meta) return;
    if (!isCustom && !payload.meta.availableMonths?.length) return;
    const { meta, styleSummary } = payload;
    const sourceNote = el("financeStyleSourceNote");
    if (sourceNote) {
      if (isCustom) {
        sourceNote.textContent = meta.effectiveStartDate
          ? `统计口径：${meta.effectiveStartDate} 至 ${meta.effectiveEndDate}（${meta.effectiveDays} 天）已同步订单与费用；点击「月度趋势」可查看该款历史账期。`
          : "选择款号的月度趋势可查看历史利润与费用。";
      } else {
        sourceNote.textContent = meta.selectedHasEstimate
          ? "未结账部分的销量和美元销售额按已同步订单统计，标记为预估的款号包含未结账损益。"
          : "选择款号的月度趋势可查看历史利润与费用。";
      }
    }
    const noticeEl = el("financeMissingNotice");
    const missing = isCustom ? [] : (meta.missingStyleMonthsInRange || []);
    if (noticeEl) {
      if (missing.length > 0) {
        noticeEl.hidden = false;
        const text = meta.selectedMonthCount === 1
          ? `${missing[0]} 仅有店铺月度汇总数据，暂无单款明细。`
          : `所选区间中 ${missing.join("、")} 仅有店铺汇总、无单款明细；上方账号 KPI 包含全部 ${meta.selectedMonthCount} 个月，下方款号汇总仅统计有单款明细的 ${styleSummary.coveredStyleMonths} 个月。`;
        noticeEl.innerHTML = `
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true"><circle cx="12" cy="12" r="9"/><path d="M12 8v5m0 3.5h.01"/></svg>
          <span>${escapeHtml(text)}</span>
        `;
      } else {
        noticeEl.hidden = true;
      }
    }

    el("financeProfitFilter")?.querySelectorAll("[data-profit-filter]").forEach((btn) => {
      const active = btn.dataset.profitFilter === state.profitFilter;
      btn.classList.toggle("active", active);
      btn.setAttribute("aria-pressed", String(active));
    });

    const allStyles = payload?.styles || [];
    const clearanceCount = allStyles.filter(isClearanceStyle).length;
    const toggleClearanceBtn = el("financeToggleClearance");
    if (toggleClearanceBtn) {
      const eyeIcon = `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M2 12s3.6-7 10-7 10 7 10 7-3.6 7-10 7S2 12 2 12z"/><circle cx="12" cy="12" r="3"/></svg>`;
      const eyeOffIcon = `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M9.9 4.2A10.7 10.7 0 0 1 12 4c6.4 0 10 8 10 8a18.5 18.5 0 0 1-3.2 4.4M6.6 6.6A18.2 18.2 0 0 0 2 12s3.6 8 10 8a10.4 10.4 0 0 0 5.4-1.5"/><path d="M14.1 14.1a3 3 0 0 1-4.2-4.2"/><path d="M2 2l20 20"/></svg>`;
      toggleClearanceBtn.classList.toggle("active", state.hideClearance);
      toggleClearanceBtn.setAttribute("aria-pressed", String(state.hideClearance));
      toggleClearanceBtn.disabled = !state.hideClearance && clearanceCount === 0;
      if (state.hideClearance) {
        toggleClearanceBtn.innerHTML = `${eyeIcon}<span>${clearanceCount > 0 ? `显示清算款 (已隐藏 ${clearanceCount})` : "显示清算款 (本期无)"}</span>`;
      } else {
        toggleClearanceBtn.innerHTML = `${eyeOffIcon}<span>${clearanceCount > 0 ? `隐藏清算款 (${clearanceCount})` : "无清算款"}</span>`;
      }
    }

    el("financeStyleHead")?.querySelectorAll("th[data-sort]").forEach((th) => {
      const isSorted = th.dataset.sort === state.sortKey;
      th.classList.toggle("sorted", isSorted);
      if (isSorted) th.setAttribute("aria-sort", state.sortDir === "desc" ? "descending" : "ascending");
      else th.removeAttribute("aria-sort");
      const arrow = th.querySelector(".finance-sort-arrow");
      if (arrow) arrow.textContent = isSorted ? (state.sortDir === "desc" ? "▼" : "▲") : "";
    });

    const rows = filteredStyles();
    const badgesEl = el("financeStyleBadges");
    if (badgesEl) {
      const profCount = rows.filter((r) => num(r.profitCny) > 0).length;
      const lossCount = rows.filter((r) => num(r.profitCny) < 0).length;
      badgesEl.innerHTML = `
        <span class="finance-stat-pill">款号 <strong>${rows.length}</strong></span>
        <span class="finance-stat-pill pos">盈利 <strong>${profCount}</strong></span>
        <span class="finance-stat-pill neg">亏损 <strong>${lossCount}</strong></span>
        ${state.hideClearance && clearanceCount > 0 ? `<span class="finance-stat-pill clearance">已隐藏清算款 <strong>${clearanceCount}</strong></span>` : ""}
        ${isCustom
          ? `<span class="finance-tag est">自定义 ${meta.effectiveDays} 天</span>`
          : (meta.selectedHasEstimate ? `<span class="finance-tag est">${financePeriodLabel(meta)}</span>` : "")}
      `;
    }

    const tbody = el("financeStyleBody");
    const tfoot = el("financeStyleFoot");
    if (!tbody || !tfoot) return;

    if (!rows.length) {
      const emptyMsg = !isCustom && meta.selectedMonthCount === 1 && missing.length === 1
        ? `${missing[0]} 仅有店铺汇总，暂无单款明细`
        : (state.hideClearance && clearanceCount > 0
            ? "当前结果已被清算款筛选隐藏，点击「显示清算款」可恢复查看"
            : "当前筛选条件下没有匹配的款号记录");
      tbody.innerHTML = `<tr><td colspan="13"><div class="finance-empty"><strong>${escapeHtml(emptyMsg)}</strong></div></td></tr>`;
      tfoot.innerHTML = "";
      return;
    }

    const multiMonth = !isCustom && meta.selectedMonthCount > 1;
    let sumQty = 0, sumRefundQty = 0, sumRevUsd = 0, sumRevCny = 0;
    let sumWfsUsd = 0, sumAdUsd = 0, sumNetCny = 0, sumPurCny = 0, sumFlCny = 0, sumOffCny = 0, sumProfCny = 0;

    tbody.innerHTML = rows.map((s) => {
      sumQty += num(s.salesQty);
      sumRefundQty += num(s.refundQty);
      sumRevUsd += num(s.salesRevenueUsd);
      sumRevCny += num(s.salesRevenueCny);
      sumWfsUsd += num(s.wfsFeeUsd);
      sumAdUsd += num(s.adSpendUsd);
      sumNetCny += num(s.netSettlementCny);
      sumPurCny += num(s.purchaseCostCny);
      sumFlCny += num(s.firstLegCostCny);
      sumOffCny += num(s.offsiteFeeCny);
      sumProfCny += num(s.profitCny);

      const img = safeImageUrl(s.thumbUrl);
      const thumbHtml = img
        ? `<img class="finance-thumb" src="${escapeHtml(img)}" alt="" loading="lazy" decoding="async" referrerpolicy="no-referrer">`
        : `<span class="finance-thumb">${escapeHtml(s.parentSku.slice(-4))}</span>`;

      const statusCls = isClearanceStyle(s) ? "clearance" : s.listingStatus === "现售" ? "active-sale" : "";
      const fallbackTag = s.costBasis === "PROFIT_ASSUMPTION" || s.costBasis === "SKU_ASSUMPTION"
        ? `<span class="finance-tag fallback" title="采购和头程采用工作台毛利估算设置">工作台成本</span>`
        : (s.costBasis === "STORE_FALLBACK"
            ? `<span class="finance-tag fallback" title="缺少该款历史与假设成本，按店铺均值推算">均值成本</span>`
            : "");
      const tags = [
        displayListingStatus(s) ? `<span class="finance-tag ${statusCls}">${escapeHtml(displayListingStatus(s))}</span>` : "",
        s.category ? `<span class="finance-tag">${escapeHtml(s.category)}</span>` : "",
        s.season ? `<span class="finance-tag">${escapeHtml(s.season)}</span>` : "",
        multiMonth ? `<span class="finance-tag">${s.monthsActive}月</span>` : "",
        !isCustom && s.hasEstimatedData ? `<span class="finance-tag est">${financePeriodLabel(meta)}</span>` : "",
        fallbackTag,
      ].filter(Boolean).join("");

      const profVal = num(s.profitCny);
      const profCls = profVal > 0 ? "finance-num-pos" : profVal < 0 ? "finance-num-neg" : "";
      const marginVal = num(s.profitMargin);
      const marginBarW = Math.min(100, Math.abs(marginVal) * 200);
      const supplyCost = num(s.purchaseCostCny) + num(s.firstLegCostCny);
      const supplyRate = num(s.salesRevenueCny) > 0 ? supplyCost / num(s.salesRevenueCny) : 0;
      const refundRateCls = num(s.unitRefundRate) >= 0.15 ? "finance-num-warn" : "";
      const adRateCls = num(s.adSpendRate) >= 0.15 ? "finance-num-warn" : "";
      const refundBasisTag = s.refundBasis === "ACTUAL_RETURN"
        ? `<span class="finance-refund-basis-tag" title="已导入该周期月度退货表，直接按卖家承担实退明细核算">实退</span>`
        : (s.refundBasis === "ACTUAL_PLUS_RATE"
            ? `<span class="finance-refund-basis-tag" title="部分日期按月度实退明细，未覆盖日期按款级退款率补齐">实退+估</span>`
            : (s.refundBasis === "MANUAL_LOW_SAMPLE"
                ? `<span class="finance-refund-basis-tag" title="系统累计退款样本销量低于阈值，已自动采用手工退款率">手工·低样本</span>`
                : (isCustom && s.refundBasis === "MANUAL"
                    ? `<span class="finance-refund-basis-tag" title="款号已设置为优先采用手工退款率">手工</span>`
                    : "")));

      return `
        <tr data-style-sku="${escapeHtml(s.parentSku)}">
          <td>
            <div class="finance-sku-cell">
              ${thumbHtml}
              <div class="finance-sku-info">
                <div class="finance-sku-code">${escapeHtml(s.parentSku)}</div>
                ${s.productName ? `<div class="finance-sku-title" title="${escapeHtml(s.productName)}">${escapeHtml(s.productName)}</div>` : ""}
                ${tags ? `<div class="finance-sku-tags">${tags}</div>` : ""}
              </div>
            </div>
          </td>
          <td class="num">${intText(s.salesQty)}</td>
          <td class="num">${s.salesQty > 0 ? usd(s.avgSellingPriceUsd) : "—"}</td>
          <td class="num">${usd(s.salesRevenueUsd)}<span class="finance-sub-num">${cnyShort(s.salesRevenueCny)}</span></td>
          <td class="num ${refundRateCls}">${pct(s.unitRefundRate, 1)}<span class="finance-sub-num">${intText(s.refundQty)}件</span>${refundBasisTag}</td>
          <td class="num">${pct(s.wfsFeeRate, 1)}<span class="finance-sub-num">${usd(Math.abs(num(s.wfsFeeUsd)))}</span></td>
          <td class="num ${adRateCls}">${pct(s.adSpendRate, 1)}<span class="finance-sub-num">${usd(Math.abs(num(s.adSpendUsd)))}</span></td>
          <td class="num">${cnyShort(s.netSettlementCny)}</td>
          <td class="num">${cnyShort(supplyCost)}<span class="finance-sub-num">${pct(supplyRate, 1)}</span></td>
          <td class="num">${Math.abs(num(s.offsiteFeeCny)) >= 0.01 ? cnyShort(s.offsiteFeeCny) : "—"}</td>
          <td class="num ${profCls}">${cny(s.profitCny)}</td>
          <td class="num">
            <div class="finance-margin-cell">
              <span class="${profCls}">${pct(s.profitMargin, 1)}</span>
              <div class="finance-margin-track"><div class="finance-margin-fill ${marginVal >= 0 ? "pos" : "neg"}" style="width:${marginBarW.toFixed(1)}%"></div></div>
            </div>
          </td>
          <td><button class="finance-detail-btn" type="button" data-style-sku="${escapeHtml(s.parentSku)}" aria-label="查看 ${escapeHtml(s.parentSku)} 月度趋势">月度趋势</button></td>
        </tr>
      `;
    }).join("");

    const totalAsp = sumQty > 0 ? sumRevUsd / sumQty : 0;
    const totalRefundRate = sumQty > 0 ? sumRefundQty / sumQty : 0;
    const totalWfsRate = sumRevUsd > 0 ? Math.abs(sumWfsUsd) / sumRevUsd : 0;
    const totalAdRate = sumRevUsd > 0 ? Math.abs(sumAdUsd) / sumRevUsd : 0;
    const totalSupply = sumPurCny + sumFlCny;
    const totalSupplyRate = sumRevCny > 0 ? totalSupply / sumRevCny : 0;
    const totalMargin = sumRevCny > 0 ? sumProfCny / sumRevCny : 0;
    const totalProfCls = sumProfCny >= 0 ? "finance-num-pos" : "finance-num-neg";

    tfoot.innerHTML = `
      <tr>
        <td>筛选合计（${rows.length} 款）</td>
        <td class="num">${intText(sumQty)}</td>
        <td class="num">${sumQty > 0 ? usd(totalAsp) : "—"}</td>
        <td class="num">${usd(sumRevUsd)}<span class="finance-sub-num">${cnyShort(sumRevCny)}</span></td>
        <td class="num">${pct(totalRefundRate, 1)}<span class="finance-sub-num">${intText(sumRefundQty)}件</span></td>
        <td class="num">${pct(totalWfsRate, 1)}</td>
        <td class="num">${pct(totalAdRate, 1)}</td>
        <td class="num">${cnyShort(sumNetCny)}</td>
        <td class="num">${cnyShort(totalSupply)}<span class="finance-sub-num">${pct(totalSupplyRate, 1)}</span></td>
        <td class="num">${Math.abs(sumOffCny) >= 0.01 ? cnyShort(sumOffCny) : "—"}</td>
        <td class="num ${totalProfCls}">${cny(sumProfCny)}</td>
        <td class="num ${totalProfCls}">${pct(totalMargin, 1)}</td>
        <td></td>
      </tr>
    `;
  }

  async function openStyleDrawer(parentSku) {
    const drawer = el("financeStyleDrawer");
    const titleEl = el("financeDrawerTitle");
    const metaEl = el("financeDrawerMeta");
    const bodyEl = el("financeDrawerBody");
    if (!drawer || !bodyEl) return;

    state.drawerRequest?.abort();
    const request = new AbortController();
    state.drawerRequest = request;
    const isCustom = state.viewMode === "custom";
    const overview = activePayload();
    const params = isCustom
      ? new URLSearchParams({ includeEstimate: "true" })
      : new URLSearchParams(state.appliedEstimateParams || estimateRequestParams());
    if (!isCustom && overview?.meta?.estimateContext?.customDatesEditable && params.has("customStartDate")) {
      params.set("targetEstimateMonth", overview.meta.estimateContext.month);
    }
    titleEl.textContent = `${parentSku} · 跨月利润详情`;
    metaEl.textContent = "正在加载款号账期明细…";
    bodyEl.innerHTML = `<div class="finance-empty">加载中…</div>`;
    state.drawerDetail = null;
    if (!drawer.open) drawer.showModal();

    try {
      const detail = await fetchJson(`/styles/${encodeURIComponent(parentSku)}?${params}`, { signal: request.signal });
      if (!request.signal.aborted) renderStyleDrawer(detail, overview, isCustom);
    } catch (error) {
      if (request.signal.aborted) return;
      metaEl.textContent = "加载失败";
      bodyEl.innerHTML = `<div class="finance-empty"><strong>无法加载款号明细</strong>${escapeHtml(error.message)}</div>`;
    }
  }

  async function toggleStyleClearance(parentSku, clearance) {
    if (state.clearanceSaving) return;
    const detail = state.drawerDetail;
    if (!detail || detail.parentSku !== parentSku) return;

    const isCustom = state.viewMode === "custom";
    state.clearanceSaving = true;
    renderStyleDrawer(detail, activePayload(), isCustom);
    try {
      const result = await fetchJson(`/styles/${encodeURIComponent(parentSku)}/clearance`, {
        method: "PATCH",
        body: { clearance },
      });
      const manual = Boolean(result?.manualClearance);
      detail.manualClearance = manual;
      detail.clearance = manual || isClearanceStatus(detail.listingStatus);
      for (const dataset of [state.data, state.customData]) {
        const row = dataset?.styles?.find((s) => s.parentSku === parentSku);
        if (row) {
          row.manualClearance = manual;
          row.clearance = manual || isClearanceStatus(row.listingStatus);
        }
      }
      state.clearanceSaving = false;
      renderFilterOptions();
      renderStyleTable();
      renderStyleDrawer(detail, activePayload(), isCustom);
      notify(clearance
        ? "已标记为清算款"
        : (detail.clearance ? "已取消手工标记；财务导入状态仍为清算" : "已取消清算款标记"));
    } catch (error) {
      state.clearanceSaving = false;
      renderStyleDrawer(detail, activePayload(), isCustom);
      notify(error.message || "更新清算标记失败");
    }
  }

  function renderStyleDrawer(detail, overview, isCustom = false) {
    const titleEl = el("financeDrawerTitle");
    const metaEl = el("financeDrawerMeta");
    const bodyEl = el("financeDrawerBody");
    const lt = detail.lifetime;
    state.drawerDetail = detail;

    titleEl.textContent = `${detail.parentSku} · 跨月利润轨迹`;
    const estNote = lt.estimatedMonthsCount > 0
      ? (lt.finalizedOnly
          ? `（累计为 ${lt.monthsActive} 期正式财务，月度明细另列 ${lt.estimatedMonthsCount} 期未结账预估）`
          : `（当前为 ${lt.estimatedMonthsCount} 期未结账数据）`)
      : `（共 ${lt.monthsActive} 个财务月）`;
    metaEl.textContent = `${lt.firstMonth} 至 ${lt.lastMonth} ${estNote}`;

    const img = safeImageUrl(detail.thumbUrl);
    const thumbHtml = img
      ? `<img class="finance-drawer-thumb" src="${escapeHtml(img)}" alt="" referrerpolicy="no-referrer">`
      : `<span class="finance-drawer-thumb">${escapeHtml(detail.parentSku.slice(-4))}</span>`;

    const detailStatus = detail.clearance ? "清算" : detail.listingStatus;
    const metaTags = [detailStatus, detail.category, detail.season, detail.ownerName]
      .filter(Boolean)
      .map((t) => `<span class="finance-tag ${String(t).includes("清算") ? "clearance" : ""}">${escapeHtml(t)}</span>`)
      .join("")
      + (detail.manualClearance ? '<span class="finance-tag clearance">手工标记</span>' : "");

    const clearanceButton = detail.clearance
      ? (detail.manualClearance
          ? `<button class="finance-detail-btn clearance-action" type="button" data-finance-clearance="false" title="取消手工清算标记"${state.clearanceSaving ? " disabled" : ""}>${state.clearanceSaving ? "保存中…" : "取消清算标记"}</button>`
          : '<span class="finance-clearance-hint">财务导入已标记清算</span>')
      : `<button class="finance-detail-btn clearance-action" type="button" data-finance-clearance="true" title="标记后同步到产品目录清货款状态，并停止该款补货/做货建议"${state.clearanceSaving ? " disabled" : ""}>${state.clearanceSaving ? "保存中…" : "标记清算款"}</button>`;

    const profCls = num(lt.profitCny) >= 0 ? "pos" : "neg";
    const selected = overview?.styles?.find((style) => style.parentSku === detail.parentSku);
    const selection = overview?.meta;
    const selectionLabel = isCustom
      ? `${selection?.effectiveStartDate || ""} 至 ${selection?.effectiveEndDate || ""}（${selection?.effectiveDays || 0} 天）`
      : (selection?.selectedSettlementPeriod
          ? `${selection.selectedStartMonth}（${selection.selectedSettlementPeriod}）`
          : `${selection?.selectedStartMonth || ""} 至 ${selection?.selectedEndMonth || ""}`);

    const monthsDesc = detail.months.slice().reverse();
    const tableRows = monthsDesc.map((m) => {
      const mProfCls = num(m.profitCny) > 0 ? "finance-num-pos" : num(m.profitCny) < 0 ? "finance-num-neg" : "";
      const estPill = m.estimated
        ? ` <span class="finance-tag est">${pendingPeriodLabel(m.estimateStage)}</span>`
        : "";
      const refundSource = m.estimated ? basisText(m.refundBasis) : "";
      const commissionSource = m.estimated ? basisText(m.commissionBasis) : "";
      const costSource = m.estimated ? basisText(m.costBasis) : "";
      return `
        <tr ${m.estimated ? 'style="background:rgba(22,104,214,0.035)"' : ""}>
          <td class="mono" style="white-space:nowrap"><strong>${escapeHtml(m.month)}</strong>${estPill}${m.settlementPeriod ? `<span class="finance-sub-num">${escapeHtml(m.settlementPeriod)}</span>` : ""}</td>
          <td class="num">${intText(m.salesQty)}${m.estimated ? '<span class="finance-sub-num">已同步订单</span>' : ""}</td>
          <td class="num">${m.salesQty > 0 ? usd(m.avgSellingPriceUsd) : "—"}</td>
          <td class="num">${usd(m.salesRevenueUsd)}</td>
          <td class="num">${pct(m.unitRefundRate, 1)}<span class="finance-sub-num">${m.estimated ? "预估 " : ""}${intText(m.refundQty)}件 · ${usd(Math.abs(num(m.refundUsd)))}</span>${refundSource ? `<span class="finance-sub-num">${refundSource}</span>` : ""}</td>
          <td class="num">${pct(m.wfsFeeRate, 1)}</td>
          <td class="num">${pct(m.commissionRate, 1)}${commissionSource ? `<span class="finance-sub-num">${commissionSource}</span>` : ""}</td>
          <td class="num">${pct(m.adSpendRate, 1)}</td>
          <td class="num">${usd(Math.abs(num(m.storageFeeUsd)))}</td>
          <td class="num">${cnyShort(m.netSettlementCny)}</td>
          <td class="num">${cnyShort(m.purchaseCostCny)}${costSource ? `<span class="finance-sub-num">${costSource}</span>` : ""}</td>
          <td class="num">${cnyShort(m.firstLegCostCny)}</td>
          <td class="num">${Math.abs(num(m.offsiteFeeCny)) >= 0.01 ? cnyShort(m.offsiteFeeCny) : "—"}</td>
          <td class="num ${mProfCls}">${cny(m.profitCny)}${m.operatingProfitCny != null
            ? `<span class="finance-sub-num" title="剔除一次性库存赔偿">经营参考 ${cny(m.operatingProfitCny)}</span>` : ""}</td>
          <td class="num ${mProfCls}">${pct(m.profitMargin, 1)}</td>
        </tr>
      `;
    }).join("");

    bodyEl.innerHTML = `
      <div class="finance-drawer-hero">
        ${thumbHtml}
        <div style="min-width:0">
          <div style="font:700 15px/1.3 var(--font-mono);color:var(--frost-ink)">${escapeHtml(detail.parentSku)}</div>
          ${detail.productName ? `<div style="margin:3px 0 6px;color:var(--steel-copy);font-size:12.5px">${escapeHtml(detail.productName)}</div>` : ""}
          <div class="finance-sku-tags">${metaTags}</div>
          <div class="finance-drawer-actions">
            ${openInventory && detail.parentSku !== "未归属" ? '<button class="finance-detail-btn" type="button" data-finance-inventory="' + escapeHtml(detail.parentSku) + '">查看 SKU 库存</button>' : ""}
            ${clearanceButton}
          </div>
        </div>
      </div>

      ${selected ? `
        <div class="finance-drawer-period">
          <strong>${isCustom ? "自定义区间毛利" : (selected.hasEstimatedData ? (selection.selectedAllEstimate ? "当前区间预估毛利" : "当前区间毛利（含预估）") : "当前区间财务毛利")} ${cny(selected.profitCny)}</strong>
          <span>${escapeHtml(selectionLabel)} · ${isCustom || (selected.hasEstimatedData && selection.selectedAllEstimate) ? "已同步订单 " : "销量 "}${intText(selected.salesQty)} 件 · ${usd(selected.salesRevenueUsd)}</span>
        </div>
      ` : ""}

      <div class="finance-drawer-kpis">
        <div class="finance-drawer-kpi"><span>${lt.finalizedOnly ? "正式累计销量" : "未结账订单销量"}</span><strong>${intText(lt.salesQty)} 件</strong></div>
        <div class="finance-drawer-kpi"><span>${lt.finalizedOnly ? "正式累计销售额" : "未结账订单销售额"}</span><strong>${usd(lt.salesRevenueUsd)}</strong></div>
        <div class="finance-drawer-kpi"><span>${lt.finalizedOnly ? "正式累计结算" : "预估结算"}</span><strong>${cnyShort(lt.netSettlementCny)}</strong></div>
        <div class="finance-drawer-kpi"><span>${lt.finalizedOnly ? "正式累计毛利" : "预估毛利"}</span><strong class="${profCls}">${cny(lt.profitCny)}</strong></div>
        <div class="finance-drawer-kpi"><span>${lt.finalizedOnly ? "正式综合利润率" : "预估利润率"}</span><strong class="${profCls}">${pct(lt.profitMargin, 2)}</strong></div>
      </div>

      <div class="finance-drawer-chart-panel">
        <div class="finance-panel-head" style="margin-bottom:8px">
          <div>
            <h3 class="finance-panel-title" style="font-size:13.5px">月度毛利（¥）与利润率（%）走势</h3>
            <p class="finance-panel-sub">${lt.estimatedMonthsCount > 0 ? "绿色为盈利、红色为亏损，斜纹柱为未结账预估毛利，折线为利润率" : "绿色为盈利、红色为亏损，折线为利润率（仅财务正式月份）"}</p>
          </div>
        </div>
        <div class="finance-chart-wrap" id="financeDrawerChart" style="min-height:220px"></div>
      </div>

      ${lt.estimatedMonthsCount > 0 ? '<p class="finance-panel-sub" id="financeDrawerSourceNote">未结账行按已同步订单统计销量与美元销售额，退款、净回款与毛利为预估。</p>' : ""}
      <div class="finance-table-scroll" role="region" aria-label="款号账期利润明细" tabindex="0"${lt.estimatedMonthsCount > 0 ? ' aria-describedby="financeDrawerSourceNote"' : ""}>
        <table class="finance-table">
          <thead>
            <tr>
              <th>财务账期</th>
              <th class="num">销量</th>
              <th class="num">件均售价</th>
              <th class="num">销售额($)</th>
              <th class="num">退款率</th>
              <th class="num">WFS%</th>
              <th class="num">佣金%</th>
              <th class="num">广告%</th>
              <th class="num">仓储($)</th>
              <th class="num">结算(¥)</th>
              <th class="num">采购(¥)</th>
              <th class="num">头程(¥)</th>
              <th class="num">站外(¥)</th>
              <th class="num">毛利 / 预估利润(¥)</th>
              <th class="num">利润率</th>
            </tr>
          </thead>
          <tbody>${tableRows}</tbody>
          <tfoot>
            <tr>
              <td>${lt.finalizedOnly ? `正式累计（${lt.monthsActive}月）` : `未结账合计（${lt.monthsActive}期）`}</td>
              <td class="num">${intText(lt.salesQty)}</td>
              <td class="num">${lt.salesQty > 0 ? usd(lt.avgSellingPriceUsd) : "—"}</td>
              <td class="num">${usd(lt.salesRevenueUsd)}</td>
              <td class="num">${pct(lt.unitRefundRate, 1)}</td>
              <td class="num">${pct(lt.wfsFeeRate, 1)}</td>
              <td class="num">${pct(lt.commissionRate, 1)}</td>
              <td class="num">${pct(lt.adSpendRate, 1)}</td>
              <td class="num">${usd(Math.abs(num(lt.storageFeeUsd)))}</td>
              <td class="num">${cnyShort(lt.netSettlementCny)}</td>
              <td class="num">${cnyShort(lt.purchaseCostCny)}</td>
              <td class="num">${cnyShort(lt.firstLegCostCny)}</td>
              <td class="num">${Math.abs(num(lt.offsiteFeeCny)) >= 0.01 ? cnyShort(lt.offsiteFeeCny) : "—"}</td>
              <td class="num ${num(lt.profitCny) >= 0 ? "finance-num-pos" : "finance-num-neg"}">${cny(lt.profitCny)}</td>
              <td class="num ${num(lt.profitCny) >= 0 ? "finance-num-pos" : "finance-num-neg"}">${pct(lt.profitMargin, 1)}</td>
            </tr>
          </tfoot>
        </table>
      </div>
    `;

    renderDrawerChart(detail.months);
  }

  function renderDrawerChart(months) {
    const wrap = el("financeDrawerChart");
    if (!wrap || !months?.length) return;

    const W = 860;
    const H = 215;
    const padL = 56;
    const padR = 46;
    const padT = 16;
    const padB = 34;
    const plotW = W - padL - padR;
    const plotH = H - padT - padB;

    const maxProf = Math.max(500, ...months.map((m) => Math.max(num(m.profitCny), 0)));
    const minProf = Math.min(0, ...months.map((m) => Math.min(num(m.profitCny), 0)));
    const topVal = maxProf * 1.15;
    const botVal = minProf < 0 ? minProf * 1.18 : 0;
    const span = Math.max(1, topVal - botVal);
    const yProf = (v) => padT + ((topVal - v) / span) * plotH;
    const zeroY = yProf(0);

    const maxM = Math.max(0.25, ...months.map((m) => num(m.profitMargin)));
    const minM = Math.min(-0.25, ...months.map((m) => num(m.profitMargin)));
    const mTop = Math.ceil(maxM * 10) / 10;
    const mBot = Math.floor(minM * 10) / 10;
    const mSpan = Math.max(0.1, mTop - mBot);
    const yMargin = (v) => padT + ((mTop - v) / mSpan) * plotH;

    const step = plotW / months.length;
    const barW = Math.max(8, Math.min(26, step * 0.48));
    const showEvery = months.length > 16 ? 2 : 1;

    let grid = "";
    for (let i = 0; i <= 3; i++) {
      const r = i / 3;
      const y = padT + r * plotH;
      grid += `
        <line x1="${padL}" y1="${y.toFixed(1)}" x2="${W - padR}" y2="${y.toFixed(1)}" stroke="rgba(16,32,58,0.08)" stroke-dasharray="3 3"/>
        <text x="${padL - 7}" y="${(y + 4).toFixed(1)}" text-anchor="end" fill="#667994" font-size="10" font-family="var(--font-mono)">${formatAxisMoney(topVal - r * span)}</text>
        <text x="${W - padR + 7}" y="${(y + 4).toFixed(1)}" text-anchor="start" fill="#a9710b" font-size="10" font-family="var(--font-mono)">${((mTop - r * mSpan) * 100).toFixed(0)}%</text>
      `;
    }
    grid += `<line x1="${padL}" y1="${zeroY.toFixed(1)}" x2="${W - padR}" y2="${zeroY.toFixed(1)}" stroke="rgba(16,32,58,0.28)"/>`;

    let bars = "";
    const pts = [];
    months.forEach((m, idx) => {
      const cx = padL + step * idx + step / 2;
      const pv = num(m.profitCny);
      const top = pv >= 0 ? yProf(pv) : zeroY;
      const bh = Math.max(2, Math.abs(yProf(pv) - zeroY));
      const my = yMargin(num(m.profitMargin));
      pts.push({ x: cx, y: my, est: m.estimated });
      const showLbl = idx % showEvery === 0 || idx === months.length - 1 || m.estimated;
      const fill = m.estimated
        ? (pv >= 0 ? "url(#finDrawHatchGreen)" : "url(#finDrawHatchRed)")
        : (pv >= 0 ? "#0b7d5f" : "#d0343a");
      const stroke = m.estimated
        ? `stroke="${pv >= 0 ? "#0b7d5f" : "#d0343a"}" stroke-width="1.1" stroke-dasharray="2.5 1.5"`
        : "";
      const chartLabel = `${m.month}${m.estimated ? `（${pendingPeriodLabel(m.estimateStage)}）` : ""}，${m.estimated ? "预估毛利" : "毛利"} ${cny(m.profitCny)}，利润率 ${pct(m.profitMargin, 2)}`;
      bars += `
        <g class="finance-chart-col" tabindex="${idx === 0 ? "0" : "-1"}" role="graphics-symbol" aria-label="${escapeHtml(chartLabel)}" data-d-idx="${idx}">
          <rect class="fin-hit" x="${(padL + step * idx).toFixed(1)}" y="${padT}" width="${step.toFixed(1)}" height="${plotH + 14}" rx="3"/>
          <rect x="${(cx - barW / 2).toFixed(1)}" y="${top.toFixed(1)}" width="${barW.toFixed(1)}" height="${bh.toFixed(1)}" rx="3" fill="${fill}" ${stroke}/>
          ${showLbl ? `<text x="${cx.toFixed(1)}" y="${H - 8}" text-anchor="middle" fill="${m.estimated ? "#1655b8" : "#4f6180"}" font-weight="${m.estimated ? "700" : "500"}" font-size="10" font-family="var(--font-mono)">${m.estimated ? `${m.month.slice(5)}估` : m.month.slice(2)}</text>` : ""}
        </g>
      `;
    });

    const d = pts.map((p, i) => `${i === 0 ? "M" : "L"}${p.x.toFixed(1)},${p.y.toFixed(1)}`).join(" ");
    const dots = pts.map((p) => `<circle cx="${p.x.toFixed(1)}" cy="${p.y.toFixed(1)}" r="2.8" fill="#fff" stroke="${p.est ? "#1668d6" : "#a9710b"}" stroke-width="1.8" pointer-events="none"/>`).join("");

    wrap.innerHTML = `
      <svg class="finance-drawer-chart-svg" viewBox="0 0 ${W} ${H}" preserveAspectRatio="none" role="group" aria-label="款号月度毛利与利润率走势，可使用左右方向键浏览月份">
        ${svgHatchDefs("finDraw")}
        ${grid}${bars}
        <path d="${d}" fill="none" stroke="#a9710b" stroke-width="2" stroke-linejoin="round" pointer-events="none"/>
        ${dots}
      </svg>
      <div class="finance-chart-tooltip" id="financeDrawerTooltip" hidden></div>
    `;

    const tip = el("financeDrawerTooltip");
    const columns = Array.from(wrap.querySelectorAll(".finance-chart-col"));
    columns.forEach((col) => {
      const idx = Number(col.dataset.dIdx);
      const m = months[idx];
      const showTooltip = (event = null) => {
        if (!tip) return;
        const cls = num(m.profitCny) >= 0 ? "finance-num-pos" : "finance-num-neg";
        tip.innerHTML = `
          <div class="tt-head"><span>${escapeHtml(m.month)}${m.estimated ? ` <span class="finance-tag est">${pendingPeriodLabel(m.estimateStage)}</span>` : ""}</span><span class="tt-period">${escapeHtml(m.settlementPeriod || "")}</span></div>
          <div class="tt-row"><span>${m.estimated ? "已同步订单" : "销售额 / 销量"}</span><strong>${usd(m.salesRevenueUsd)} · ${intText(m.salesQty)} 件</strong></div>
          <div class="tt-row"><span>${m.estimated ? "预估毛利" : "毛利"}</span><strong class="${cls}">${cny(m.profitCny)}</strong></div>
          <div class="tt-row"><span>${m.estimated ? "预估利润率" : "利润率"}</span><strong class="${cls}">${pct(m.profitMargin, 2)}</strong></div>
          <div class="tt-row"><span>${m.estimated ? "预估退款率 / 广告费率" : "退款率 / 广告费率"}</span><strong>${pct(m.unitRefundRate, 1)} / ${pct(m.adSpendRate, 1)}</strong></div>
        `;
        tip.hidden = false;
        if (event) {
          positionChartTooltipForEvent(wrap, tip, event);
        } else {
          positionChartTooltipForColumn(wrap, tip, col);
        }
      };
      col.addEventListener("mouseenter", (event) => showTooltip(event));
      col.addEventListener("focus", () => {
        wrap.querySelector('.finance-chart-col[tabindex="0"]')?.setAttribute("tabindex", "-1");
        col.setAttribute("tabindex", "0");
        showTooltip();
      });
      col.addEventListener("mousemove", (event) => {
        positionChartTooltipForEvent(wrap, tip, event);
      });
      col.addEventListener("mouseleave", () => {
        if (tip && document.activeElement !== col) tip.hidden = true;
      });
      col.addEventListener("blur", () => {
        if (tip) tip.hidden = true;
      });
      col.addEventListener("keydown", (event) => {
        if (event.key === "ArrowLeft" || event.key === "ArrowRight") {
          event.preventDefault();
          columns[idx + (event.key === "ArrowLeft" ? -1 : 1)]?.focus();
        }
      });
    });
  }

  return {
    load(force = false) {
      bindEventsOnce();
      if (state.viewMode === "custom") {
        if (!state.customData || force) {
          loadCustomRange();
        } else {
          updatePageMetaText();
        }
      } else if (!state.data || force) {
        loadRange(state.startMonth, state.endMonth);
      } else {
        updatePageMetaText();
      }
    },
  };
}
