export type DiagnosisBucket =
  | 'EXTREME_OVERMEASURE'
  | 'ZERO_WEIGHT'
  | 'DIM_WEIGHT_TRAP'
  | 'BORDERLINE_075'
  | 'UNDER_10_SURCHARGE'
  | 'LUCKY_LOW_TIER'
  | 'NORMAL'
  | 'MISSING_DATA';

export type ActionStatus =
  | 'PENDING'
  | 'WEIGHING'
  | 'CASE_OPENED'
  | 'REPACK'
  | 'RETIRE_RELIST'
  | 'PROTECTED'
  | 'PRICE_ADJUST'
  | 'RESOLVED'
  | 'IGNORED';

export interface DiagnosisMeta {
  windowDays: number;
  fxRate: number;
  hideClearance: boolean;
  orderDateStart: string | null;
  orderDateEnd: string | null;
  latestStoragePeriodStart: string | null;
  latestStoragePeriodEnd: string | null;
  storageSkuCount: number;
  latestSettlementPeriodStart: string | null;
  latestSettlementPeriodEnd: string | null;
  settlementSkuCount: number;
  totalCatalogSkus: number;
  hiddenClearanceSkus: number;
  activeSkus: number;
  activeStyles: number;
  dimCoveredSkus: number;
  dimCoveragePct: number;
  feeCoveredSkus: number;
  feeCoveragePct: number;
  modelMatchedSkus: number;
  modelEvaluatedSkus: number;
  modelAccuracyPct: number;
  dunnageLb: number;
  tier1CutoffLb: number;
  tier1CutoffG: number;
  dimDivisor: number;
  generatedAt: string;
}

export interface BucketSummary {
  key: DiagnosisBucket;
  label: string;
  shortLabel: string;
  priority: string;
  skuCount: number;
  styleCount: number;
  soldUnits: number;
  wfsAvail: number;
  windowUsd: number;
  invUsd: number;
  annualizedCny: number;
}

export interface TierStat {
  feeTier: number;
  skuCount: number;
  soldUnits: number;
  wfsAvail: number;
}

export interface DiagnosisSummary {
  p0ExtremeCount: number;
  p0ZeroWeightCount: number;
  p1DimTrapCount: number;
  p2BorderlineCount: number;
  under10Count: number;
  luckyLowCount: number;
  normalCount: number;
  missingCount: number;
  actionableCount: number;
  certainCount: number;
  certainOverpayWindowUsd: number;
  certainInvSavingsUsd: number;
  certainAnnualizedCny: number;
  p0OverpayWindowUsd: number;
  p0InvSavingsUsd: number;
  p1OverpayWindowUsd: number;
  p1InvSavingsUsd: number;
  p2OverpayWindowUsd: number;
  p2InvSavingsUsd: number;
  p2AnnualizedCny: number;
  luckyProtectedWindowUsd: number;
  luckyProtectedInvUsd: number;
  luckyAnnualizedCny: number;
  totalOverpayWindowUsd: number;
  totalInvSavingsUsd: number;
  totalAnnualizedCny: number;
  reimbursedTotalUsd: number;
  trackedSkuCount: number;
  caseOpenedCount: number;
  retireRelistCount: number;
  sameSizeSpreadGroupCount: number;
  sizeInversionSkuCount: number;
  bucketBreakdown: BucketSummary[];
  tierDistribution: TierStat[];
}

export interface StyleRollup {
  parentSku: string;
  imageUrl: string | null;
  replenishmentMode: string;
  skuCount: number;
  colorCount: number;
  sizeCount: number;
  minFee: number | null;
  medianFee: number | null;
  maxFee: number | null;
  feeSpread: number;
  minWtLb: number | null;
  maxWtLb: number | null;
  soldWindow: number;
  wfsAvail: number;
  avgFeeRatioPct: number | null;
  p0Count: number;
  p1Count: number;
  p2Count: number;
  under10Count: number;
  luckyCount: number;
  spreadGroupCount: number;
  inversionCount: number;
  certainWindowUsd: number;
  certainInvUsd: number;
  p2WindowUsd: number;
  luckyWindowUsd: number;
  sizes: string[];
  colors: string[];
}

export interface SkuDiagnosisRow {
  sku: string;
  parentSku: string;
  itemId: string | null;
  gtin: string | null;
  color: string;
  size: string;
  sizeRank: number;
  imageUrl: string | null;
  itemUrl: string | null;
  productName: string | null;
  listingStatus: string | null;
  replenishmentMode: string;
  price: number | null;
  buyBoxPrice: number | null;
  effectivePrice: number | null;
  purchaseCost: number | null;
  reviewCount: number;
  averageRating: number | null;
  wfsAvail: number;
  soldWindow: number;
  sold30d: number;
  revenueWindow: number;
  effectiveBaseFee: number | null;
  chargedFee: number | null;
  catalogFee: number | null;
  latestActualBaseFee: number | null;
  historicalActualBaseFee: number | null;
  feeSource: string;
  hasUnder10Surcharge: boolean;
  predictedFee: number | null;
  modelMatched: boolean | null;
  feeRatioPct: number | null;
  chargedFeeRatioPct: number | null;
  lengthIn: number | null;
  widthIn: number | null;
  heightIn: number | null;
  weightLb: number | null;
  weightG: number | null;
  volumeCuIn: number | null;
  dimWt139: number | null;
  billableWtWithDunnage: number | null;
  dimDominates: boolean;
  dimPeriodEnd: string | null;
  dimSourceFile: string | null;
  stdDailyStorageFee: number | null;
  storageVolumeMultiplier: number | null;
  peerSizeMedianFee: number | null;
  peerSizeMedianWtLb: number | null;
  peerSizeMedianDimWt: number | null;
  peerSizeMinNonLuckyFee: number | null;
  peerSizeCount: number;
  peerSizeColorSpread: number;
  parentMedianWtLb: number | null;
  parentMedianFee: number | null;
  bucket: DiagnosisBucket;
  bucketLabel: string;
  priority: string;
  targetFee: number | null;
  savingPerUnitUsd: number;
  overpayWindowUsd: number;
  invSavingsUsd: number;
  protectedPerUnitUsd: number;
  protectedWindowUsd: number;
  protectedInvUsd: number;
  overCutoffGrams: number | null;
  diagnosticReason: string;
  recommendedAction: string;
  recommendedActionLabel: string;
  retireRelistCandidate: boolean;
  sameSizeSpreadFlag: boolean;
  sizeInversionFlag: boolean;
  sizeInversionDetail: string | null;
  actionStatus: ActionStatus;
  caseId: string | null;
  actualWeightG: number | null;
  actualWeightFitsTier1: boolean | null;
  reimbursedUsd: number | null;
  note: string | null;
  updatedBy: string | null;
  actionUpdatedAt: string | null;
  hasSavedAction: boolean;
}

export interface OverviewResponse {
  meta: DiagnosisMeta;
  summary: DiagnosisSummary;
  styles: StyleRollup[];
  skus: SkuDiagnosisRow[];
}

export interface StorageHistoryRow {
  periodStart: string | null;
  periodEnd: string | null;
  lengthIn: number | null;
  widthIn: number | null;
  heightIn: number | null;
  weightLb: number | null;
  volumeCuIn: number | null;
  dimWt139: number | null;
  stdDailyFee: number | null;
  finalStorageFee: number | null;
  stdAvgUnits: number | null;
  sourceFile: string | null;
}

export interface SettlementHistoryRow {
  periodStart: string | null;
  periodEnd: string | null;
  hasUnder10: boolean;
  txnCount: number;
  totalQty: number;
  avgUnitFee: number | null;
  minUnitFee: number | null;
  maxUnitFee: number | null;
}

export interface SkuHistoryResponse {
  sku: string;
  storageHistory: StorageHistoryRow[];
  settlementHistory: SettlementHistoryRow[];
  caseTemplateEn: string;
}

export interface ActionRecord {
  sku: string;
  parentSku: string | null;
  actionStatus: ActionStatus;
  caseId: string | null;
  actualWeightG: number | null;
  reimbursedUsd: number | null;
  note: string | null;
  updatedBy: string | null;
  updatedAt: string | null;
}

export interface BucketVisual {
  key: DiagnosisBucket;
  label: string;
  short: string;
  dot: string;
  text: string;
  bg: string;
  border: string;
  bar: string;
  hint: string;
}

export const BUCKET_VISUALS: Record<DiagnosisBucket, BucketVisual> = {
  EXTREME_OVERMEASURE: {
    key: 'EXTREME_OVERMEASURE',
    label: 'P0 极端误测',
    short: '极端误测',
    dot: '#ff3b30',
    text: '#c81e1e',
    bg: 'rgba(255, 59, 48, 0.09)',
    border: 'rgba(255, 59, 48, 0.24)',
    bar: '#ff3b30',
    hint: '疑似整箱/叠件或高度误扫，优先开 Case 申诉重测并追回历史差额',
  },
  ZERO_WEIGHT: {
    key: 'ZERO_WEIGHT',
    label: 'P0 零重异常',
    short: '零重异常',
    dot: '#e11d48',
    text: '#be123c',
    bg: 'rgba(225, 29, 72, 0.09)',
    border: 'rgba(225, 29, 72, 0.24)',
    bar: '#fb7185',
    hint: 'Storage 实测重量为 0 lb 但按高档扣费，需核查属性并申请复测',
  },
  DIM_WEIGHT_TRAP: {
    key: 'DIM_WEIGHT_TRAP',
    label: 'P1 体积重跨档',
    short: '体积重跨档',
    dot: '#ff9500',
    text: '#b45309',
    bg: 'rgba(255, 149, 0, 0.11)',
    border: 'rgba(255, 149, 0, 0.28)',
    bar: '#ff9500',
    hint: '实重本属更低档位，因包装鼓包触发体积重跨档，可改紧压/抽气袋或复测',
  },
  BORDERLINE_075: {
    key: 'BORDERLINE_075',
    label: 'P2 卡线 0.75 lb',
    short: '卡线压重',
    dot: '#eab308',
    text: '#92600a',
    bg: 'rgba(234, 179, 8, 0.12)',
    border: 'rgba(202, 138, 4, 0.28)',
    bar: '#f5b700',
    hint: '实测 0.76–0.85 lb，仅超 340g 门槛 5–45g，压进后单件直降 $1.50',
  },
  UNDER_10_SURCHARGE: {
    key: 'UNDER_10_SURCHARGE',
    label: '低价附加费',
    short: 'Under$10',
    dot: '#5856d6',
    text: '#4338ca',
    bg: 'rgba(88, 86, 214, 0.09)',
    border: 'rgba(88, 86, 214, 0.24)',
    bar: '#5856d6',
    hint: '售价 < $10 触发 +$1.00 附加费，非仓库误测，提价至 ≥ $10.00 即可消除',
  },
  LUCKY_LOW_TIER: {
    key: 'LUCKY_LOW_TIER',
    label: '幸运低档 · 保护',
    short: '幸运保护',
    dot: '#248a3d',
    text: '#1c7c34',
    bg: 'rgba(52, 199, 89, 0.12)',
    border: 'rgba(36, 138, 61, 0.28)',
    bar: '#34c759',
    hint: '反向低测享 $3.95 低档，严禁发起重测或重上，避免运费反涨',
  },
  NORMAL: {
    key: 'NORMAL',
    label: '正常计费',
    short: '正常',
    dot: '#86868b',
    text: '#515154',
    bg: 'rgba(142, 142, 147, 0.10)',
    border: 'rgba(0, 0, 0, 0.08)',
    bar: '#d1d1d6',
    hint: '实测重量与 WFS 服饰阶梯一致',
  },
  MISSING_DATA: {
    key: 'MISSING_DATA',
    label: '缺数据待同步',
    short: '缺数据',
    dot: '#aeaeb2',
    text: '#6e6e73',
    bg: 'rgba(174, 174, 178, 0.12)',
    border: 'rgba(0, 0, 0, 0.07)',
    bar: '#e5e5ea',
    hint: '缺少 Storage 实测尺寸或配送费账单（多为新上/未入库 SKU）',
  },
};

export interface ActionStatusOption {
  value: ActionStatus;
  label: string;
  short: string;
  color: string;
  bg: string;
}

export const ACTION_STATUS_OPTIONS: ActionStatusOption[] = [
  { value: 'PENDING', label: '待处理', short: '待处理', color: '#6e6e73', bg: '#f2f2f7' },
  { value: 'WEIGHING', label: '待实称复核', short: '待实称', color: '#92600a', bg: 'rgba(234,179,8,0.14)' },
  { value: 'CASE_OPENED', label: '已开 Case 重测', short: '已开 Case', color: '#0066cc', bg: 'rgba(0,113,227,0.11)' },
  { value: 'REPACK', label: '改包装 / 换薄袋翻单', short: '改包装', color: '#b45309', bg: 'rgba(255,149,0,0.13)' },
  { value: 'RETIRE_RELIST', label: '淘汰 / 换标重上', short: '淘汰重上', color: '#c81e1e', bg: 'rgba(255,59,48,0.11)' },
  { value: 'PROTECTED', label: '🛡️ 保护勿动（锁定）', short: '保护勿动', color: '#1c7c34', bg: 'rgba(52,199,89,0.14)' },
  { value: 'PRICE_ADJUST', label: '调价避附加费', short: '待调价', color: '#4338ca', bg: 'rgba(88,86,214,0.11)' },
  { value: 'RESOLVED', label: '已解决 / 已降档', short: '已解决', color: '#0f766e', bg: 'rgba(20,184,166,0.13)' },
  { value: 'IGNORED', label: '暂不处理', short: '已忽略', color: '#86868b', bg: '#ececf0' },
];

export const ACTION_STATUS_MAP: Record<ActionStatus, ActionStatusOption> =
  ACTION_STATUS_OPTIONS.reduce(
    (acc, item) => {
      acc[item.value] = item;
      return acc;
    },
    {} as Record<ActionStatus, ActionStatusOption>,
  );

export const GRAMS_PER_LB = 453.59237;
export const TIER1_CUTOFF_G = 0.75 * GRAMS_PER_LB; // 340.19g

export function fmtUsd(v: number | null | undefined, digits = 2): string {
  if (v === null || v === undefined || !Number.isFinite(v)) return '—';
  const sign = v < 0 ? '-' : '';
  return `${sign}$${Math.abs(v).toLocaleString('en-US', {
    minimumFractionDigits: digits,
    maximumFractionDigits: digits,
  })}`;
}

export function fmtCny(v: number | null | undefined): string {
  if (v === null || v === undefined || !Number.isFinite(v)) return '—';
  const abs = Math.abs(v);
  if (abs >= 10000) {
    return `${v < 0 ? '-' : ''}¥${(abs / 10000).toFixed(2)}万`;
  }
  return `${v < 0 ? '-' : ''}¥${Math.round(abs).toLocaleString('zh-CN')}`;
}

export function fmtInt(v: number | null | undefined): string {
  if (v === null || v === undefined || !Number.isFinite(v)) return '0';
  return Math.round(v).toLocaleString('zh-CN');
}

export function fmtDec(v: number | null | undefined, digits = 2): string {
  if (v === null || v === undefined || !Number.isFinite(v)) return '—';
  return v.toFixed(digits);
}

export function predictApparelFeeByGrams(grams: number): {
  wtLb: number;
  billLb: number;
  fee: number;
  fitsTier1: boolean;
  deltaToTier1G: number;
} {
  const wtLb = grams / GRAMS_PER_LB;
  const billLb = wtLb + 0.25;
  let fee: number;
  if (billLb <= 1.0 + 1e-6) fee = 3.95;
  else if (billLb <= 2.0 + 1e-6) fee = 5.45;
  else if (billLb <= 3.0 + 1e-6) fee = 5.95;
  else if (billLb <= 4.0 + 1e-6) fee = 6.25;
  else fee = Math.round((6.25 + (Math.ceil(billLb - 1e-6) - 4) * 0.4) * 100) / 100;
  const deltaToTier1G = Math.round((grams - TIER1_CUTOFF_G) * 10) / 10;
  return { wtLb, billLb, fee, fitsTier1: wtLb <= 0.75 + 1e-5, deltaToTier1G };
}

export function daysBetweenIso(from: string | null | undefined, to: string | null | undefined): number | null {
  if (!from || !to) return null;
  const a = Date.parse(from);
  const b = Date.parse(to);
  if (!Number.isFinite(a) || !Number.isFinite(b)) return null;
  return Math.round((b - a) / 86400000);
}

export function feeSourceLabel(source: string): string {
  switch (source) {
    case 'SETTLEMENT_LATEST':
      return '最新账单';
    case 'CATALOG':
      return '产品库同步';
    case 'SETTLEMENT_HISTORY':
      return '历史账单';
    default:
      return '缺失';
  }
}

export const naturalCollator = new Intl.Collator('zh-CN', {
  numeric: true,
  sensitivity: 'base',
});
