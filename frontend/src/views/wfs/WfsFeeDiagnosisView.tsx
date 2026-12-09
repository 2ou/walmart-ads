import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  Alert,
  ConfigProvider,
  Drawer,
  Empty,
  Input,
  Popconfirm,
  Select,
  Skeleton,
  Table,
} from 'antd';
import type { TableProps } from 'antd';
import {
  CloudUploadOutlined,
  DownloadOutlined,
  EyeInvisibleOutlined,
  EyeOutlined,
  InfoCircleOutlined,
  LockOutlined,
  ReloadOutlined,
  SafetyCertificateOutlined,
  SearchOutlined,
  SwapOutlined,
} from '@ant-design/icons';
import zhCN from 'antd/locale/zh_CN';
import {
  AppleSegmentedTabs,
  FileUploadDropzone,
  HeroButton,
  HeroTooltip,
  ImportFeedbackAlert,
  SkuLinkTag,
} from '../../components';
import type { ImportFeedbackState } from '../../components';
import { workbenchBridge } from '../../bridge/workbenchBridge';
import { WORKBENCH_COLORS, getWorkbenchTheme } from '../../theme/workbenchTheme';
import { registerWfsLoader, uploadWfsReport } from './wfsTypes';
import { WfsFeeSkuDrawer } from './WfsFeeSkuDrawer';
import {
  ACTION_STATUS_MAP,
  ACTION_STATUS_OPTIONS,
  BUCKET_VISUALS,
  daysBetweenIso,
  fmtCny,
  fmtDec,
  fmtInt,
  fmtUsd,
  naturalCollator,
} from './wfsFeeDiagnosisTypes';
import type {
  ActionRecord,
  ActionStatus,
  DiagnosisBucket,
  OverviewResponse,
  SkuDiagnosisRow,
  StyleRollup,
} from './wfsFeeDiagnosisTypes';

type WorkspaceMode = 'table' | 'matrix' | 'tracker';
type BucketFilter = 'ALL' | 'ACTIONABLE' | 'P0_ALL' | DiagnosisBucket;
type MatrixMetric = 'fee' | 'ratio' | 'dim' | 'saving';

const WINDOW_OPTIONS = [
  { label: '30天', value: '30' },
  { label: '60天', value: '60' },
  { label: '90天', value: '90' },
  { label: '180天', value: '180' },
];

const WORKSPACE_OPTIONS: Array<{ label: React.ReactNode; value: WorkspaceMode }> = [
  { label: 'SKU 诊断明细', value: 'table' },
  { label: '款号热力矩阵', value: 'matrix' },
  { label: '处置与追赔看板', value: 'tracker' },
];

const MATRIX_METRIC_OPTIONS: Array<{ label: string; value: MatrixMetric }> = [
  { label: '配送费 · 实重', value: 'fee' },
  { label: '费用占比 %', value: 'ratio' },
  { label: '实重 vs 体积重', value: 'dim' },
  { label: '可省 · 在库', value: 'saving' },
];

const BUCKET_ORDER: DiagnosisBucket[] = [
  'EXTREME_OVERMEASURE',
  'ZERO_WEIGHT',
  'DIM_WEIGHT_TRAP',
  'BORDERLINE_075',
  'UNDER_10_SURCHARGE',
  'LUCKY_LOW_TIER',
  'NORMAL',
  'MISSING_DATA',
];

const ACTIONABLE_SET = new Set<DiagnosisBucket>([
  'EXTREME_OVERMEASURE',
  'ZERO_WEIGHT',
  'DIM_WEIGHT_TRAP',
  'BORDERLINE_075',
]);

function bucketRank(bucket: DiagnosisBucket): number {
  const idx = BUCKET_ORDER.indexOf(bucket);
  return idx < 0 ? 99 : idx;
}

export const WfsFeeDiagnosisView: React.FC = () => {
  const [windowDays, setWindowDays] = useState<number>(90);
  const [fxRate] = useState<number>(7.0);
  const [hideClearance, setHideClearance] = useState<boolean>(false);

  const [data, setData] = useState<OverviewResponse | null>(null);
  const [loading, setLoading] = useState<boolean>(false);
  const [error, setError] = useState<string | null>(null);

  const [mode, setMode] = useState<WorkspaceMode>('table');
  const [bucketFilter, setBucketFilter] = useState<BucketFilter>('ACTIONABLE');
  const [parentFilter, setParentFilter] = useState<string>('');
  const [statusFilter, setStatusFilter] = useState<string>('');
  const [search, setSearch] = useState<string>('');
  const [onlyRetireCandidate, setOnlyRetireCandidate] = useState<boolean>(false);
  const [onlyInversion, setOnlyInversion] = useState<boolean>(false);
  const [onlySpread, setOnlySpread] = useState<boolean>(false);

  const [selectedRowKeys, setSelectedRowKeys] = useState<React.Key[]>([]);
  const [batchStatus, setBatchStatus] = useState<ActionStatus>('CASE_OPENED');
  const [batchBusy, setBatchBusy] = useState<boolean>(false);
  const [sortStatusText, setSortStatusText] = useState<string>('');

  // Matrix view state
  const [matrixStyle, setMatrixStyle] = useState<string>('');
  const [matrixStyleSearch, setMatrixStyleSearch] = useState<string>('');
  const [matrixMetric, setMatrixMetric] = useState<MatrixMetric>('fee');

  // Active drawer SKU
  const [activeSkuKey, setActiveSkuKey] = useState<string | null>(null);

  // Import drawer state
  const [importOpen, setImportOpen] = useState<boolean>(false);
  const [storageUploading, setStorageUploading] = useState<boolean>(false);
  const [settleUploading, setSettleUploading] = useState<boolean>(false);
  const [storageFeedback, setStorageFeedback] = useState<ImportFeedbackState | null>(null);
  const [settleFeedback, setSettleFeedback] = useState<ImportFeedbackState | null>(null);

  // Formula reference drawer state
  const [ruleOpen, setRuleOpen] = useState<boolean>(false);

  // Export busy
  const [exporting, setExporting] = useState<boolean>(false);

  // Track horizontal fade hints when scroll-driven animations aren't supported
  const bucketTabScrollerRef = useRef<HTMLDivElement | null>(null);

  const loadData = useCallback(
    async (opts?: { days?: number; hide?: boolean }) => {
      const targetDays = opts?.days ?? windowDays;
      const targetHide = opts?.hide ?? hideClearance;
      setLoading(true);
      setError(null);
      try {
        const params = new URLSearchParams({
          windowDays: String(targetDays),
          fxRate: String(fxRate),
          hideClearance: String(targetHide),
        });
        const res = await workbenchBridge.apiFetch<OverviewResponse>(
          `/api/wfs/fee-diagnosis/overview?${params.toString()}`,
        );
        setData(res);
        setMatrixStyle((prev) => {
          if (prev && res.styles.some((s) => s.parentSku === prev)) return prev;
          return res.styles[0]?.parentSku || '';
        });
      } catch (err) {
        setError(err instanceof Error ? err.message : '加载 WFS 配送费诊断失败');
      } finally {
        setLoading(false);
      }
    },
    [windowDays, fxRate, hideClearance],
  );

  useEffect(
    () =>
      registerWfsLoader('fee-diagnosis', () => {
        void loadData();
      }),
    [loadData],
  );

  // IntersectionObserver fallback for horizontal tab fade hints (per tabs guide)
  useEffect(() => {
    const scroller = bucketTabScrollerRef.current;
    if (!scroller || typeof CSS === 'undefined' || CSS.supports('animation-timeline', 'scroll()')) {
      return;
    }
    const first = scroller.firstElementChild;
    const last = scroller.lastElementChild;
    if (!first || !last) return;
    const observer = new IntersectionObserver(
      (entries) => {
        for (const entry of entries) {
          scroller.classList.toggle(
            entry.target === first ? 'is-more-start' : 'is-more-end',
            entry.intersectionRatio < 1,
          );
        }
      },
      { root: scroller, threshold: 1, rootMargin: '1px' },
    );
    observer.observe(first);
    observer.observe(last);
    return () => observer.disconnect();
  }, [data]);

  const handleWindowChange = (val: string) => {
    const next = Number(val);
    setWindowDays(next);
    void loadData({ days: next });
  };

  const handleToggleClearance = () => {
    const next = !hideClearance;
    setHideClearance(next);
    void loadData({ hide: next });
  };

  const jumpToBucket = (target: BucketFilter) => {
    setBucketFilter(target);
    setOnlyRetireCandidate(false);
    setOnlyInversion(false);
    setOnlySpread(false);
    setMode('table');
    setSelectedRowKeys([]);
  };

  const activeRow = useMemo(() => {
    if (!activeSkuKey || !data) return null;
    return data.skus.find((r) => r.sku === activeSkuKey) || null;
  }, [activeSkuKey, data]);

  const handleActionSaved = (record: ActionRecord) => {
    setData((prev) => {
      if (!prev) return prev;
      const nextSkus = prev.skus.map((r) =>
        r.sku === record.sku
          ? {
              ...r,
              actionStatus: record.actionStatus,
              caseId: record.caseId,
              actualWeightG: record.actualWeightG,
              actualWeightFitsTier1:
                record.actualWeightG != null ? record.actualWeightG <= 340.25 : null,
              reimbursedUsd: record.reimbursedUsd,
              note: record.note,
              updatedBy: record.updatedBy,
              actionUpdatedAt: record.updatedAt,
              hasSavedAction: true,
            }
          : r,
      );
      const reimbursedTotalUsd =
        Math.round(
          nextSkus.reduce((acc, r) => acc + (r.reimbursedUsd || 0), 0) * 100,
        ) / 100;
      const trackedSkuCount = nextSkus.filter((r) => r.hasSavedAction).length;
      const caseOpenedCount = nextSkus.filter((r) => r.actionStatus === 'CASE_OPENED').length;
      const retireRelistCount = nextSkus.filter(
        (r) => r.retireRelistCandidate || r.actionStatus === 'RETIRE_RELIST',
      ).length;
      return {
        ...prev,
        skus: nextSkus,
        summary: {
          ...prev.summary,
          reimbursedTotalUsd,
          trackedSkuCount,
          caseOpenedCount,
          retireRelistCount,
        },
      };
    });
  };

  const handleBatchUpdate = async (skus: string[], targetStatus: ActionStatus, customNote?: string) => {
    if (!skus.length) return;
    setBatchBusy(true);
    try {
      await workbenchBridge.apiFetch('/api/wfs/fee-diagnosis/actions/batch', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ skus, actionStatus: targetStatus, note: customNote || null }),
      });
      workbenchBridge.showToast(`已批量更新 ${skus.length} 个 SKU 状态`);
      setSelectedRowKeys([]);
      await loadData();
    } catch (err) {
      workbenchBridge.showToast(err instanceof Error ? err.message : '批量更新失败');
    } finally {
      setBatchBusy(false);
    }
  };

  const handleUpload = async (kind: 'storage' | 'settlements', file: File) => {
    const setBusy = kind === 'storage' ? setStorageUploading : setSettleUploading;
    const setFb = kind === 'storage' ? setStorageFeedback : setSettleFeedback;
    setBusy(true);
    setFb(null);
    try {
      const { ok, feedback } = await uploadWfsReport(kind, file);
      setFb(feedback);
      if (ok) {
        workbenchBridge.showToast(`${kind === 'storage' ? 'Storage' : 'Settlement'} 报表已同步，正在重算诊断`);
        await loadData();
      }
    } catch (err) {
      setFb({
        isError: true,
        message: err instanceof Error ? err.message : '上传失败',
        errors: [],
      });
    } finally {
      setBusy(false);
    }
  };

  const handleExport = async () => {
    setExporting(true);
    try {
      const params = new URLSearchParams({
        windowDays: String(windowDays),
        fxRate: String(fxRate),
        hideClearance: String(hideClearance),
      });
      if (bucketFilter !== 'ALL' && bucketFilter !== 'P0_ALL') {
        params.set('bucket', bucketFilter);
      }
      if (parentFilter) params.set('parentSku', parentFilter);
      const res = await fetch(`/api/wfs/fee-diagnosis/export?${params.toString()}`, {
        cache: 'no-store',
      });
      if (!res.ok) throw new Error(`导出失败：HTTP ${res.status}`);
      const blob = await res.blob();
      const url = URL.createObjectURL(blob);
      const link = document.createElement('a');
      link.href = url;
      const iso = new Date().toISOString().slice(0, 10).replace(/-/g, '');
      link.download = `WFS配送费诊断与申诉清单-${iso}.xlsx`;
      document.body.appendChild(link);
      link.click();
      link.remove();
      URL.revokeObjectURL(url);
      workbenchBridge.showToast('已导出 6-Sheet 诊断与申诉 Excel');
    } catch (err) {
      workbenchBridge.showToast(err instanceof Error ? err.message : '导出失败');
    } finally {
      setExporting(false);
    }
  };

  const storageLagDays = useMemo(
    () => daysBetweenIso(data?.meta.latestStoragePeriodEnd, data?.meta.orderDateEnd),
    [data],
  );

  const filteredSkus = useMemo(() => {
    if (!data) return [];
    const q = search.trim().toLowerCase();
    return data.skus.filter((r) => {
      if (bucketFilter === 'ACTIONABLE' && !ACTIONABLE_SET.has(r.bucket)) return false;
      if (
        bucketFilter === 'P0_ALL' &&
        r.bucket !== 'EXTREME_OVERMEASURE' &&
        r.bucket !== 'ZERO_WEIGHT'
      ) {
        return false;
      }
      if (
        bucketFilter !== 'ALL' &&
        bucketFilter !== 'ACTIONABLE' &&
        bucketFilter !== 'P0_ALL' &&
        r.bucket !== bucketFilter
      ) {
        return false;
      }
      if (parentFilter && r.parentSku !== parentFilter) return false;
      if (statusFilter && r.actionStatus !== statusFilter) return false;
      if (onlyRetireCandidate && !r.retireRelistCandidate && r.actionStatus !== 'RETIRE_RELIST') {
        return false;
      }
      if (onlyInversion && !r.sizeInversionFlag) return false;
      if (onlySpread && !r.sameSizeSpreadFlag) return false;
      if (q) {
        const hay = `${r.sku} ${r.parentSku} ${r.color} ${r.size} ${r.itemId || ''} ${r.gtin || ''} ${r.caseId || ''} ${r.note || ''}`.toLowerCase();
        if (!hay.includes(q)) return false;
      }
      return true;
    });
  }, [
    data,
    bucketFilter,
    parentFilter,
    statusFilter,
    search,
    onlyRetireCandidate,
    onlyInversion,
    onlySpread,
  ]);

  const luckySkus = useMemo(
    () => (data ? data.skus.filter((r) => r.bucket === 'LUCKY_LOW_TIER') : []),
    [data],
  );

  const filteredSummaryTotals = useMemo(() => {
    let winUsd = 0;
    let invUsd = 0;
    let sold = 0;
    let wfs = 0;
    for (const r of filteredSkus) {
      const isLucky = r.bucket === 'LUCKY_LOW_TIER';
      winUsd += isLucky ? r.protectedWindowUsd : r.overpayWindowUsd;
      invUsd += isLucky ? r.protectedInvUsd : r.invSavingsUsd;
      sold += r.soldWindow;
      wfs += r.wfsAvail;
    }
    return { winUsd, invUsd, sold, wfs };
  }, [filteredSkus]);

  // Bucket tabs for scrollable horizontal strip
  const bucketTabs = useMemo(() => {
    const s = data?.summary;
    const p0Total = (s?.p0ExtremeCount || 0) + (s?.p0ZeroWeightCount || 0);
    return [
      { key: 'ACTIONABLE' as BucketFilter, label: '待优化合计', count: s?.actionableCount ?? 0, dot: '#0071e3' },
      { key: 'P0_ALL' as BucketFilter, label: 'P0 极端误测', count: p0Total, dot: '#ff3b30' },
      { key: 'DIM_WEIGHT_TRAP' as BucketFilter, label: 'P1 体积重跨档', count: s?.p1DimTrapCount ?? 0, dot: '#ff9500' },
      { key: 'BORDERLINE_075' as BucketFilter, label: 'P2 卡线压重', count: s?.p2BorderlineCount ?? 0, dot: '#eab308' },
      { key: 'UNDER_10_SURCHARGE' as BucketFilter, label: 'Under$10', count: s?.under10Count ?? 0, dot: '#5856d6' },
      { key: 'LUCKY_LOW_TIER' as BucketFilter, label: '🛡️ 幸运保护', count: s?.luckyLowCount ?? 0, dot: '#248a3d' },
      { key: 'NORMAL' as BucketFilter, label: '正常', count: s?.normalCount ?? 0, dot: '#86868b' },
      { key: 'MISSING_DATA' as BucketFilter, label: '缺数据', count: s?.missingCount ?? 0, dot: '#aeaeb2' },
      { key: 'ALL' as BucketFilter, label: '全部 SKU', count: data?.meta.activeSkus ?? 0, dot: '#1d1d1f' },
    ];
  }, [data]);

  const handleSelectBucketTab = (key: BucketFilter, event?: React.MouseEvent<HTMLButtonElement>) => {
    setBucketFilter(key);
    setSelectedRowKeys([]);
    if (event?.currentTarget) {
      event.currentTarget.scrollIntoView({ block: 'nearest', inline: 'nearest' });
    }
  };

  // Filtered matrix styles list
  const filteredMatrixStyles = useMemo(() => {
    if (!data) return [];
    const q = matrixStyleSearch.trim().toLowerCase();
    if (!q) return data.styles;
    return data.styles.filter((s) => s.parentSku.toLowerCase().includes(q));
  }, [data, matrixStyleSearch]);

  const currentMatrixStyle: StyleRollup | null = useMemo(() => {
    if (!data) return null;
    return data.styles.find((s) => s.parentSku === matrixStyle) || data.styles[0] || null;
  }, [data, matrixStyle]);

  const matrixLookup = useMemo(() => {
    const map = new Map<string, SkuDiagnosisRow>();
    if (!data || !currentMatrixStyle) return map;
    for (const r of data.skus) {
      if (r.parentSku === currentMatrixStyle.parentSku) {
        map.set(`${r.color}||${r.size}`, r);
      }
    }
    return map;
  }, [data, currentMatrixStyle]);

  // Tracker board counts
  const trackerGroups = useMemo(() => {
    if (!data) return [];
    const byStatus = new Map<ActionStatus, SkuDiagnosisRow[]>();
    for (const opt of ACTION_STATUS_OPTIONS) byStatus.set(opt.value, []);
    for (const r of data.skus) {
      if (ACTIONABLE_SET.has(r.bucket) || r.hasSavedAction || r.bucket === 'LUCKY_LOW_TIER' || r.bucket === 'UNDER_10_SURCHARGE') {
        const list = byStatus.get(r.actionStatus);
        if (list) list.push(r);
      }
    }
    return ACTION_STATUS_OPTIONS.map((opt) => {
      const list = byStatus.get(opt.value) || [];
      const winUsd = list.reduce(
        (acc, r) => acc + (r.bucket === 'LUCKY_LOW_TIER' ? r.protectedWindowUsd : r.overpayWindowUsd),
        0,
      );
      const invUsd = list.reduce(
        (acc, r) => acc + (r.bucket === 'LUCKY_LOW_TIER' ? r.protectedInvUsd : r.invSavingsUsd),
        0,
      );
      const reimbursed = list.reduce((acc, r) => acc + (r.reimbursedUsd || 0), 0);
      return { ...opt, count: list.length, rows: list.slice(0, 6), winUsd, invUsd, reimbursed };
    });
  }, [data]);

  const maxTierCount = useMemo(() => {
    if (!data || !data.summary.tierDistribution.length) return 1;
    return Math.max(...data.summary.tierDistribution.map((t) => t.skuCount), 1);
  }, [data]);

  const columns: TableProps<SkuDiagnosisRow>['columns'] = useMemo(
    () => [
      {
        title: 'SKU / 款式',
        dataIndex: 'sku',
        key: 'sku',
        width: 280,
        fixed: 'left',
        sorter: (a, b) => naturalCollator.compare(a.sku, b.sku),
        render: (_, r) => (
          <div className="wfd-sku-cell">
            {r.imageUrl ? (
              <img src={r.imageUrl} alt={r.sku} className="wfd-row-thumb" width={38} height={38} loading="lazy" />
            ) : (
              <div className="wfd-row-thumb is-fallback">{r.parentSku.slice(-4)}</div>
            )}
            <div className="wfd-sku-meta">
              <button
                type="button"
                className="wfd-sku-link wfd-mono"
                onClick={() => setActiveSkuKey(r.sku)}
                title={r.sku}
              >
                {r.sku}
              </button>
              <div className="wfd-sku-sub">
                <span>{r.color}</span>
                <span className="wfd-sep">·</span>
                <b>{r.size}</b>
                {r.replenishmentMode === 'CLEARANCE' ? (
                  <span className="wfd-micro-tag is-gray">清算</span>
                ) : null}
                {r.retireRelistCandidate ? (
                  <HeroTooltip content="低库存 (≤5) 且低评论 (≤5)，申诉受阻时适合直接淘汰或换标重上">
                    <span className="wfd-micro-tag is-red">可重上</span>
                  </HeroTooltip>
                ) : null}
                {r.sizeInversionFlag ? (
                  <HeroTooltip content={r.sizeInversionDetail || '尺码倒挂'}>
                    <span className="wfd-micro-tag is-amber">倒挂</span>
                  </HeroTooltip>
                ) : null}
              </div>
            </div>
          </div>
        ),
      },
      {
        title: '诊断分类',
        dataIndex: 'bucket',
        key: 'bucket',
        width: 138,
        sorter: (a, b) => bucketRank(a.bucket) - bucketRank(b.bucket),
        render: (_, r) => {
          const v = BUCKET_VISUALS[r.bucket];
          return (
            <HeroTooltip content={r.diagnosticReason}>
              <span
                className="wfd-bucket-pill is-compact"
                style={{ color: v.text, background: v.bg, borderColor: v.border }}
              >
                <i className="wfd-dot" style={{ background: v.dot }} />
                {v.short}
              </span>
            </HeroTooltip>
          );
        },
      },
      {
        title: '配送费 → 目标',
        dataIndex: 'effectiveBaseFee',
        key: 'fee',
        width: 158,
        align: 'right',
        sorter: (a, b) => (a.chargedFee ?? a.effectiveBaseFee ?? -1) - (b.chargedFee ?? b.effectiveBaseFee ?? -1),
        render: (_, r) => {
          const isLucky = r.bucket === 'LUCKY_LOW_TIER';
          const curr = r.chargedFee ?? r.effectiveBaseFee;
          return (
            <div className="wfd-fee-cell wfd-mono">
              <div className="wfd-fee-main">
                <strong className={curr && curr >= 6.25 ? 'wfd-c-red' : isLucky ? 'wfd-c-green' : ''}>
                  {fmtUsd(curr)}
                </strong>
                {r.savingPerUnitUsd > 0 && r.targetFee != null ? (
                  <>
                    <span className="wfd-muted">→</span>
                    <span className="wfd-c-blue">{fmtUsd(r.targetFee)}</span>
                  </>
                ) : null}
              </div>
              <div className="wfd-fee-delta">
                {isLucky ? (
                  <span className="wfd-c-green">反省 {fmtUsd(r.protectedPerUnitUsd)}/件</span>
                ) : r.savingPerUnitUsd > 0 ? (
                  <span className="wfd-c-red">可省 {fmtUsd(r.savingPerUnitUsd)}/件</span>
                ) : r.hasUnder10Surcharge ? (
                  <span className="wfd-c-indigo">含 $1 低价费</span>
                ) : (
                  <span className="wfd-muted">
                    {r.peerSizeMedianFee != null ? `同码中位 ${fmtUsd(r.peerSizeMedianFee)}` : '—'}
                  </span>
                )}
              </div>
            </div>
          );
        },
      },
      {
        title: '费率占比',
        dataIndex: 'chargedFeeRatioPct',
        key: 'ratio',
        width: 96,
        align: 'right',
        sorter: (a, b) => (a.chargedFeeRatioPct ?? -1) - (b.chargedFeeRatioPct ?? -1),
        render: (v: number | null, r) => (
          <div className="wfd-mono wfd-right-stack">
            <span className={v != null && v >= 40 ? 'wfd-c-red wfd-fw-600' : v != null && v >= 32 ? 'wfd-c-orange' : ''}>
              {v != null ? `${v.toFixed(1)}%` : '—'}
            </span>
            <small className="wfd-muted">{fmtUsd(r.effectivePrice)}</small>
          </div>
        ),
      },
      {
        title: '实测重 / 体积重',
        dataIndex: 'weightLb',
        key: 'weight',
        width: 162,
        align: 'right',
        sorter: (a, b) => (a.weightLb ?? -1) - (b.weightLb ?? -1),
        render: (_, r) => (
          <div className="wfd-mono wfd-right-stack">
            <span>
              <b>{r.weightLb != null ? `${r.weightLb.toFixed(2)} lb` : '—'}</b>
              {r.dimWt139 != null ? (
                <small className={r.dimDominates && r.dimWt139 > 1.75 ? 'wfd-c-orange' : 'wfd-muted'}>
                  {' / '}{r.dimWt139.toFixed(2)} dim
                </small>
              ) : null}
            </span>
            <small className="wfd-muted">
              {r.overCutoffGrams != null ? (
                <span className="wfd-c-amber">超 340g +{r.overCutoffGrams.toFixed(1)}g</span>
              ) : r.storageVolumeMultiplier != null && r.storageVolumeMultiplier >= 1.8 ? (
                <span className="wfd-c-orange">体积 {r.storageVolumeMultiplier.toFixed(1)}x</span>
              ) : r.lengthIn != null ? (
                `${r.lengthIn.toFixed(1)}×${r.widthIn?.toFixed(1)}×${r.heightIn?.toFixed(1)} in`
              ) : (
                '无尺寸'
              )}
            </small>
          </div>
        ),
      },
      {
        title: `${windowDays}d 销量`,
        dataIndex: 'soldWindow',
        key: 'sold',
        width: 86,
        align: 'right',
        sorter: (a, b) => a.soldWindow - b.soldWindow,
        render: (v: number, r) => (
          <div className="wfd-mono wfd-right-stack">
            <span>{fmtInt(v)}</span>
            <small className="wfd-muted">30d {fmtInt(r.sold30d)}</small>
          </div>
        ),
      },
      {
        title: 'WFS 在库',
        dataIndex: 'wfsAvail',
        key: 'wfs',
        width: 84,
        align: 'right',
        sorter: (a, b) => a.wfsAvail - b.wfsAvail,
        render: (v: number) => (
          <span className={`wfd-mono ${v >= 30 ? 'wfd-fw-600' : v === 0 ? 'wfd-muted' : ''}`}>
            {fmtInt(v)}
          </span>
        ),
      },
      {
        title: `${windowDays}d 金额`,
        dataIndex: 'overpayWindowUsd',
        key: 'winUsd',
        width: 108,
        align: 'right',
        sorter: (a, b) =>
          (a.bucket === 'LUCKY_LOW_TIER' ? a.protectedWindowUsd : a.overpayWindowUsd) -
          (b.bucket === 'LUCKY_LOW_TIER' ? b.protectedWindowUsd : b.overpayWindowUsd),
        render: (_, r) => {
          const isLucky = r.bucket === 'LUCKY_LOW_TIER';
          const val = isLucky ? r.protectedWindowUsd : r.overpayWindowUsd;
          if (val <= 0) return <span className="wfd-muted wfd-mono">—</span>;
          return (
            <div className="wfd-mono wfd-right-stack">
              <strong className={isLucky ? 'wfd-c-green' : 'wfd-c-red'}>
                {isLucky ? '+' : ''}{fmtUsd(val)}
              </strong>
              <small className="wfd-muted">{isLucky ? '反省' : '多扣'}</small>
            </div>
          );
        },
      },
      {
        title: '在库可省',
        dataIndex: 'invSavingsUsd',
        key: 'invUsd',
        width: 102,
        align: 'right',
        sorter: (a, b) =>
          (a.bucket === 'LUCKY_LOW_TIER' ? a.protectedInvUsd : a.invSavingsUsd) -
          (b.bucket === 'LUCKY_LOW_TIER' ? b.protectedInvUsd : b.invSavingsUsd),
        render: (_, r) => {
          const isLucky = r.bucket === 'LUCKY_LOW_TIER';
          const val = isLucky ? r.protectedInvUsd : r.invSavingsUsd;
          if (val <= 0) return <span className="wfd-muted wfd-mono">—</span>;
          return (
            <strong className={`wfd-mono ${isLucky ? 'wfd-c-green' : 'wfd-c-blue'}`}>
              {fmtUsd(val)}
            </strong>
          );
        },
      },
      {
        title: '建议动作',
        dataIndex: 'recommendedActionLabel',
        key: 'rec',
        width: 148,
        render: (text: string, r) => (
          <span className={`wfd-rec-text ${r.bucket === 'LUCKY_LOW_TIER' ? 'wfd-c-green wfd-fw-600' : ''}`}>
            {text}
          </span>
        ),
      },
      {
        title: '处置状态',
        dataIndex: 'actionStatus',
        key: 'status',
        width: 112,
        sorter: (a, b) => naturalCollator.compare(a.actionStatus, b.actionStatus),
        render: (st: ActionStatus, r) => {
          const opt = ACTION_STATUS_MAP[st] || ACTION_STATUS_MAP.PENDING;
          return (
            <button
              type="button"
              className="wfd-status-pill"
              style={{ color: opt.color, background: opt.bg }}
              onClick={() => setActiveSkuKey(r.sku)}
              title="点击编辑处置状态 / 实称克重 / Case 号"
            >
              {opt.short}
              {r.actualWeightG != null ? ` · ${r.actualWeightG.toFixed(0)}g` : ''}
            </button>
          );
        },
      },
      {
        title: '操作',
        key: 'op',
        width: 90,
        fixed: 'right',
        align: 'center',
        render: (_, r) => (
          <HeroButton
            size="sm"
            radius="full"
            variant="flat"
            className="wfd-row-btn"
            onPress={() => setActiveSkuKey(r.sku)}
          >
            {r.bucket === 'EXTREME_OVERMEASURE' || r.bucket === 'ZERO_WEIGHT' ? '申诉' : '详情'}
          </HeroButton>
        ),
      },
    ],
    [windowDays],
  );

  const handleTableChange: TableProps<SkuDiagnosisRow>['onChange'] = (_pagination, _filters, sorter) => {
    const single = Array.isArray(sorter) ? sorter[0] : sorter;
    if (single && single.order && single.column?.title) {
      const dir = single.order === 'ascend' ? '升序' : '降序';
      setSortStatusText(`已按 ${String(single.column.title)} ${dir}排列，共 ${filteredSkus.length} 个 SKU`);
    }
  };

  const resetFilters = () => {
    setBucketFilter('ACTIONABLE');
    setParentFilter('');
    setStatusFilter('');
    setSearch('');
    setOnlyRetireCandidate(false);
    setOnlyInversion(false);
    setOnlySpread(false);
    setSelectedRowKeys([]);
  };

  const s = data?.summary;
  const m = data?.meta;
  const p0Total = (s?.p0ExtremeCount || 0) + (s?.p0ZeroWeightCount || 0);

  return (
    <ConfigProvider locale={zhCN} theme={getWorkbenchTheme(WORKBENCH_COLORS.walmartBlue)}>
      <div className="wfd-page">
        {/* Visually hidden live region for accessible sort announcements (sortable-table guide) */}
        <span className="wfd-sr-only" role="status" aria-live="polite">
          {sortStatusText}
        </span>

        {/* 1. Apple Editorial Hero Header */}
        <header className="wfd-hero">
          <div className="wfd-hero-copy">
            <div className="wfd-hero-eyebrow-row">
              <span className="wfd-eyebrow">WFS FULFILLMENT INTELLIGENCE</span>
              {m ? (
                <button
                  type="button"
                  className="wfd-precision-pill"
                  onClick={() => setRuleOpen(true)}
                  title="查看实测反推计费规则"
                >
                  <i className="wfd-dot is-blue" />
                  公式命中 {m.modelAccuracyPct.toFixed(1)}% ({m.modelMatchedSkus}/{m.modelEvaluatedSkus})
                  <InfoCircleOutlined />
                </button>
              ) : null}
            </div>
            <h2 className="wfd-hero-title">WFS 配送费诊断</h2>
            <p className="wfd-hero-subtitle">
              {m ? (
                <>
                  覆盖 <b>{fmtInt(m.activeSkus)}</b> 个在售 SKU（{m.activeStyles} 款）· 尺寸覆盖{' '}
                  <b className="wfd-mono">{m.dimCoveragePct.toFixed(1)}%</b> · 计费口径：实重 +{' '}
                  <span className="wfd-mono">0.25 lb</span> 耗材重（≤ <span className="wfd-mono">0.75 lb / 340g</span> 享{' '}
                  <span className="wfd-mono">$3.95</span> 且免体积重）
                  {m.hiddenClearanceSkus > 0 ? ` · 已隐藏 ${m.hiddenClearanceSkus} 个清算 SKU` : ''}
                </>
              ) : (
                '正在加载 WFS 实测尺寸、账单与动销数据…'
              )}
            </p>
          </div>

          <div className="wfd-hero-controls">
            <AppleSegmentedTabs
              ariaLabel="销量统计窗口"
              value={String(windowDays)}
              options={WINDOW_OPTIONS}
              onChange={handleWindowChange}
            />
            <div className="wfd-hero-btn-group">
              <HeroTooltip content={hideClearance ? '当前已隐藏清算款，点击显示' : '点击隐藏清算款'}>
                <HeroButton
                  size="sm"
                  radius="full"
                  variant={hideClearance ? 'solid' : 'flat'}
                  color={hideClearance ? 'primary' : 'default'}
                  className={hideClearance ? 'wfd-toggle-pill is-active' : 'wfd-toggle-pill'}
                  startContent={hideClearance ? <EyeOutlined /> : <EyeInvisibleOutlined />}
                  onPress={handleToggleClearance}
                >
                  {hideClearance ? '显示清算款' : '隐藏清算款'}
                </HeroButton>
              </HeroTooltip>
              <HeroButton
                size="sm"
                radius="full"
                variant="flat"
                className="wfd-glass-btn"
                startContent={<CloudUploadOutlined />}
                onPress={() => setImportOpen(true)}
              >
                同步报表
              </HeroButton>
              <HeroButton
                size="sm"
                radius="full"
                color="primary"
                className="wfd-primary-pill"
                isLoading={exporting}
                startContent={!exporting ? <DownloadOutlined /> : undefined}
                onPress={() => void handleExport()}
              >
                导出申诉表
              </HeroButton>
              <HeroTooltip content="刷新诊断数据">
                <HeroButton
                  isIconOnly
                  size="sm"
                  radius="full"
                  variant="flat"
                  className="wfd-glass-btn"
                  isLoading={loading}
                  onPress={() => void loadData()}
                  aria-label="刷新诊断数据"
                >
                  {!loading ? <ReloadOutlined /> : null}
                </HeroButton>
              </HeroTooltip>
            </div>
          </div>
        </header>

        {/* Data freshness bar */}
        {m ? (
          <div className={`wfd-freshness ${storageLagDays != null && storageLagDays > 14 ? 'is-stale' : 'is-fresh'}`}>
            <div className="wfd-freshness-left">
              <i className="wfd-dot" />
              <span>
                Storage 实测截至 <b className="wfd-mono">{m.latestStoragePeriodEnd || '未导入'}</b>
                {m.storageSkuCount > 0 ? `（${m.storageSkuCount} SKU）` : ''}
                {' · '}
                Settlement 账单截至 <b className="wfd-mono">{m.latestSettlementPeriodEnd || '未导入'}</b>
                {' · '}
                订单销量窗口 <b className="wfd-mono">{m.orderDateStart || '—'} ~ {m.orderDateEnd || '—'}</b>
              </span>
            </div>
            {storageLagDays != null && storageLagDays > 14 ? (
              <button
                type="button"
                className="wfd-freshness-action"
                onClick={() => setImportOpen(true)}
              >
                Storage 滞后 {storageLagDays} 天 · 立即上传最新报表 →
              </button>
            ) : (
              <button
                type="button"
                className="wfd-freshness-action is-subtle"
                onClick={() => setRuleOpen(true)}
              >
                查看计费阶梯与动作优先级
              </button>
            )}
          </div>
        ) : null}

        {error ? (
          <Alert
            type="error"
            showIcon
            message="WFS 配送费诊断加载失败"
            description={error}
            action={
              <HeroButton size="sm" radius="full" variant="flat" onPress={() => void loadData()}>
                重试
              </HeroButton>
            }
          />
        ) : null}

        {/* 2. 5-Card Apple Bento KPI Row */}
        <section className="wfd-kpi-grid" aria-label="核心诊断指标">
          {loading && !data ? (
            Array.from({ length: 5 }).map((_, i) => (
              <div key={i} className="wfd-kpi-card">
                <Skeleton active paragraph={{ rows: 2 }} title={{ width: '50%' }} />
              </div>
            ))
          ) : s ? (
            <>
              <button
                type="button"
                className={`wfd-kpi-card is-danger ${bucketFilter === 'P0_ALL' && mode === 'table' ? 'is-selected' : ''}`}
                onClick={() => jumpToBucket('P0_ALL')}
              >
                <div className="wfd-kpi-top">
                  <span className="wfd-kpi-label"><i className="wfd-dot" style={{ background: '#ff3b30' }} />P0 极端误测 &amp; 零重</span>
                  <span className="wfd-kpi-tag">立即申诉</span>
                </div>
                <strong className="wfd-kpi-val wfd-mono">{fmtInt(p0Total)} <small>SKU</small></strong>
                <span className="wfd-kpi-note">
                  {windowDays}d 多扣 <b className="wfd-mono">{fmtUsd(s.p0OverpayWindowUsd)}</b> · 在库可省{' '}
                  <b className="wfd-mono">{fmtUsd(s.p0InvSavingsUsd)}</b>
                </span>
              </button>

              <button
                type="button"
                className={`wfd-kpi-card is-accent ${bucketFilter === 'ACTIONABLE' && mode === 'table' ? 'is-selected' : ''}`}
                onClick={() => jumpToBucket('ACTIONABLE')}
              >
                <div className="wfd-kpi-top">
                  <span className="wfd-kpi-label"><i className="wfd-dot" style={{ background: '#0071e3' }} />确定可省 · {windowDays}天</span>
                  <span className="wfd-kpi-tag">P0 + P1</span>
                </div>
                <strong className="wfd-kpi-val wfd-mono wfd-c-blue">{fmtUsd(s.certainOverpayWindowUsd)}</strong>
                <span className="wfd-kpi-note">
                  共 <b>{fmtInt(s.certainCount)}</b> SKU · 年化约 <b className="wfd-mono">{fmtCny(s.certainAnnualizedCny)}</b> 纯利
                </span>
              </button>

              <button
                type="button"
                className={`wfd-kpi-card is-orange ${bucketFilter === 'DIM_WEIGHT_TRAP' && mode === 'table' ? 'is-selected' : ''}`}
                onClick={() => jumpToBucket('DIM_WEIGHT_TRAP')}
              >
                <div className="wfd-kpi-top">
                  <span className="wfd-kpi-label"><i className="wfd-dot" style={{ background: '#ff9500' }} />当前在库可省</span>
                  <span className="wfd-kpi-tag">立即止损</span>
                </div>
                <strong className="wfd-kpi-val wfd-mono">{fmtUsd(s.certainInvSavingsUsd)}</strong>
                <span className="wfd-kpi-note">
                  约 <b className="wfd-mono">{fmtCny(s.certainInvSavingsUsd * fxRate)}</b> · 含 P2 上限{' '}
                  <span className="wfd-mono">{fmtUsd(s.totalInvSavingsUsd)}</span>
                </span>
              </button>

              <button
                type="button"
                className={`wfd-kpi-card is-amber ${bucketFilter === 'BORDERLINE_075' && mode === 'table' ? 'is-selected' : ''}`}
                onClick={() => jumpToBucket('BORDERLINE_075')}
              >
                <div className="wfd-kpi-top">
                  <span className="wfd-kpi-label"><i className="wfd-dot" style={{ background: '#eab308' }} />P2 卡线 0.75 lb</span>
                  <span className="wfd-kpi-tag">差 $1.50/件</span>
                </div>
                <strong className="wfd-kpi-val wfd-mono">{fmtInt(s.p2BorderlineCount)} <small>SKU</small></strong>
                <span className="wfd-kpi-note">
                  仅超 5–45g · {windowDays}d 上限 <b className="wfd-mono">{fmtUsd(s.p2OverpayWindowUsd)}</b>（{fmtCny(s.p2AnnualizedCny)}/年）
                </span>
              </button>

              <button
                type="button"
                className={`wfd-kpi-card is-green ${bucketFilter === 'LUCKY_LOW_TIER' && mode === 'table' ? 'is-selected' : ''}`}
                onClick={() => jumpToBucket('LUCKY_LOW_TIER')}
              >
                <div className="wfd-kpi-top">
                  <span className="wfd-kpi-label"><SafetyCertificateOutlined style={{ color: '#248a3d' }} /> 幸运低档保护</span>
                  <span className="wfd-kpi-tag is-green">严禁重测</span>
                </div>
                <strong className="wfd-kpi-val wfd-mono wfd-c-green">{fmtInt(s.luckyLowCount)} <small>SKU</small></strong>
                <span className="wfd-kpi-note">
                  {windowDays}d 反省 <b className="wfd-mono">{fmtUsd(s.luckyProtectedWindowUsd)}</b> · 年化{' '}
                  <b className="wfd-mono">{fmtCny(s.luckyAnnualizedCny)}</b>
                </span>
              </button>
            </>
          ) : null}
        </section>

        {/* 3. Proportion & Tier Distribution Bento Row */}
        {s && m ? (
          <section className="wfd-bento-row">
            <div className="wfd-card">
              <div className="wfd-card-head">
                <div>
                  <h3 className="wfd-card-title">全店诊断分桶占比</h3>
                  <p className="wfd-card-sub">
                    检出 <b>{s.sameSizeSpreadGroupCount}</b> 组同码异色差价 · <b>{s.sizeInversionSkuCount}</b> 个尺码倒挂 SKU ·{' '}
                    已追赔 <b className="wfd-mono wfd-c-green">{fmtUsd(s.reimbursedTotalUsd)}</b>
                  </p>
                </div>
                {luckySkus.length > 0 ? (
                  <Popconfirm
                    title={`一键锁定全部 ${luckySkus.length} 个幸运低档 SKU？`}
                    description="状态将统一保存为「保护勿动」，防止误发重测或重上导致运费涨回 $5.45。"
                    okText="确认锁定"
                    cancelText="取消"
                    onConfirm={() =>
                      void handleBatchUpdate(
                        luckySkus.map((r) => r.sku),
                        'PROTECTED',
                        '反向低测幸运低档，系统一键锁定严禁重测',
                      )
                    }
                  >
                    <HeroButton
                      size="sm"
                      radius="full"
                      variant="flat"
                      className="wfd-protect-btn"
                      startContent={<LockOutlined />}
                      isLoading={batchBusy}
                    >
                      锁定 {luckySkus.length} 个幸运低档
                    </HeroButton>
                  </Popconfirm>
                ) : null}
              </div>

              {/* Apple-style Segmented Proportion Bar */}
              <div className="wfd-prop-bar" role="img" aria-label="全店 SKU 诊断分桶比例条">
                {s.bucketBreakdown
                  .filter((b) => b.skuCount > 0)
                  .map((b) => {
                    const v = BUCKET_VISUALS[b.key];
                    const widthPct = (b.skuCount / Math.max(1, m.activeSkus)) * 100;
                    return (
                      <HeroTooltip
                        key={b.key}
                        content={`${v.label}：${b.skuCount} SKU (${widthPct.toFixed(1)}%) · ${b.key === 'LUCKY_LOW_TIER' ? '反省' : '金额'} ${fmtUsd(b.windowUsd)}`}
                      >
                        <button
                          type="button"
                          className="wfd-prop-seg"
                          style={{ width: `${Math.max(widthPct, 1.2)}%`, background: v.bar }}
                          onClick={() => jumpToBucket(b.key)}
                          aria-label={`筛选 ${v.label}（${b.skuCount} 个 SKU）`}
                        />
                      </HeroTooltip>
                    );
                  })}
              </div>

              <div className="wfd-legend-grid">
                {s.bucketBreakdown.map((b) => {
                  const v = BUCKET_VISUALS[b.key];
                  const active = bucketFilter === b.key && mode === 'table';
                  const isLucky = b.key === 'LUCKY_LOW_TIER';
                  return (
                    <button
                      key={b.key}
                      type="button"
                      className={`wfd-legend-item ${active ? 'is-active' : ''}`}
                      onClick={() => jumpToBucket(b.key)}
                    >
                      <span className="wfd-legend-top">
                        <i className="wfd-dot" style={{ background: v.dot }} />
                        <span>{v.short}</span>
                        <b className="wfd-mono">{b.skuCount}</b>
                      </span>
                      <span className="wfd-legend-sub wfd-mono">
                        {b.windowUsd > 0
                          ? `${isLucky ? '省 ' : ''}${fmtUsd(b.windowUsd, 0)}`
                          : `${b.styleCount} 款`}
                      </span>
                    </button>
                  );
                })}
              </div>
            </div>

            <div className="wfd-card">
              <div className="wfd-card-head">
                <div>
                  <h3 className="wfd-card-title">基础配送费阶梯分布</h3>
                  <p className="wfd-card-sub">已剥离 Under$10 附加费，直观定位 ≥ $5.95 高费档位</p>
                </div>
                <span className="wfd-muted wfd-text-xs wfd-mono">
                  {m.feeCoveredSkus}/{m.activeSkus} SKU
                </span>
              </div>
              <div className="wfd-tier-bars">
                {s.tierDistribution.map((t) => {
                  const pct = (t.skuCount / maxTierCount) * 100;
                  const tone =
                    t.feeTier <= 3.96
                      ? '#34c759'
                      : t.feeTier <= 5.46
                        ? '#0071e3'
                        : t.feeTier <= 5.96
                          ? '#ff9500'
                          : '#ff3b30';
                  return (
                    <div key={t.feeTier} className="wfd-tier-row">
                      <span className="wfd-tier-price wfd-mono">${t.feeTier.toFixed(2)}</span>
                      <div className="wfd-tier-track">
                        <div
                          className="wfd-tier-fill"
                          style={{ width: `${Math.max(pct, 2)}%`, background: tone }}
                        />
                      </div>
                      <span className="wfd-tier-cnt wfd-mono">
                        <b>{t.skuCount}</b>
                        <small> · 库{fmtInt(t.wfsAvail)}</small>
                      </span>
                    </div>
                  );
                })}
              </div>
            </div>
          </section>
        ) : null}

        {/* 4. Main Workspace Panel */}
        <section className="wfd-workspace-card">
          <div className="wfd-workspace-head">
            <AppleSegmentedTabs
              ariaLabel="诊断工作区视图"
              value={mode}
              options={WORKSPACE_OPTIONS}
              onChange={(next) => setMode(next)}
            />
            {mode === 'table' ? (
              <div className="wfd-workspace-meta wfd-mono">
                当前 <b>{fmtInt(filteredSkus.length)}</b> SKU · 销量 {fmtInt(filteredSummaryTotals.sold)} · 在库{' '}
                {fmtInt(filteredSummaryTotals.wfs)} · 窗口金额 <b>{fmtUsd(filteredSummaryTotals.winUsd)}</b> · 在库{' '}
                <b>{fmtUsd(filteredSummaryTotals.invUsd)}</b>
              </div>
            ) : mode === 'matrix' && currentMatrixStyle ? (
              <div className="wfd-workspace-meta wfd-mono">
                <b>{currentMatrixStyle.parentSku}</b> · {currentMatrixStyle.colorCount} 色 ×{' '}
                {currentMatrixStyle.sizeCount} 码 · 档位 {fmtUsd(currentMatrixStyle.minFee)}–
                {fmtUsd(currentMatrixStyle.maxFee)}
                {currentMatrixStyle.feeSpread > 0 ? `（价差 $${currentMatrixStyle.feeSpread.toFixed(2)}）` : ''}
              </div>
            ) : s ? (
              <div className="wfd-workspace-meta wfd-mono">
                已跟踪 <b>{s.trackedSkuCount}</b> SKU · 进行中 Case <b>{s.caseOpenedCount}</b> · 淘汰/重上候选{' '}
                <b>{s.retireRelistCount}</b> · 累计追赔 <b className="wfd-c-green">{fmtUsd(s.reimbursedTotalUsd)}</b>
              </div>
            ) : null}
          </div>

          {/* VIEW A: SKU Diagnosis Table */}
          {mode === 'table' ? (
            <div className="wfd-table-stage">
              {/* Single-row scrollable bucket tabs with scroll-driven edge fade (tabs guide) */}
              <div
                ref={bucketTabScrollerRef}
                className="wfd-bucket-tabs"
                role="tablist"
                aria-label="按诊断分类筛选"
              >
                {bucketTabs.map((t) => {
                  const selected = bucketFilter === t.key;
                  return (
                    <button
                      key={t.key}
                      type="button"
                      role="tab"
                      aria-selected={selected}
                      className="wfd-bucket-tab"
                      onClick={(e) => handleSelectBucketTab(t.key, e)}
                    >
                      <i className="wfd-dot" style={{ background: t.dot }} />
                      <span>{t.label}</span>
                      <em className="wfd-mono">{t.count}</em>
                    </button>
                  );
                })}
              </div>

              {/* Filter toolbar */}
              <div className="wfd-filter-bar">
                <Input
                  value={search}
                  onChange={(e) => setSearch(e.target.value)}
                  prefix={<SearchOutlined style={{ color: '#86868b' }} />}
                  placeholder="搜索 SKU / 款号 / 颜色 / Item ID / GTIN / Case 号…"
                  allowClear
                  style={{ width: 300 }}
                />
                <Select
                  value={parentFilter || undefined}
                  onChange={(v) => setParentFilter(v || '')}
                  allowClear
                  showSearch
                  placeholder="全部款号"
                  style={{ width: 170 }}
                  options={(data?.styles || []).map((st) => ({
                    value: st.parentSku,
                    label: `${st.parentSku}${st.p0Count > 0 ? ` · P0(${st.p0Count})` : st.p1Count > 0 ? ` · P1(${st.p1Count})` : ''}`,
                  }))}
                />
                <Select
                  value={statusFilter || undefined}
                  onChange={(v) => setStatusFilter(v || '')}
                  allowClear
                  placeholder="全部处置状态"
                  style={{ width: 156 }}
                  options={ACTION_STATUS_OPTIONS.map((o) => ({ value: o.value, label: o.short }))}
                />
                <HeroButton
                  size="sm"
                  radius="full"
                  variant={onlyRetireCandidate ? 'solid' : 'flat'}
                  color={onlyRetireCandidate ? 'danger' : 'default'}
                  className="wfd-chip-toggle"
                  onPress={() => setOnlyRetireCandidate((v) => !v)}
                >
                  淘汰/重上候选
                </HeroButton>
                <HeroButton
                  size="sm"
                  radius="full"
                  variant={onlyInversion ? 'solid' : 'flat'}
                  color={onlyInversion ? 'warning' : 'default'}
                  className="wfd-chip-toggle"
                  startContent={<SwapOutlined />}
                  onPress={() => setOnlyInversion((v) => !v)}
                >
                  尺码倒挂
                </HeroButton>
                <HeroButton
                  size="sm"
                  radius="full"
                  variant={onlySpread ? 'solid' : 'flat'}
                  color={onlySpread ? 'primary' : 'default'}
                  className="wfd-chip-toggle"
                  onPress={() => setOnlySpread((v) => !v)}
                >
                  同码异色差价
                </HeroButton>
                {(parentFilter || statusFilter || search || onlyRetireCandidate || onlyInversion || onlySpread || bucketFilter !== 'ACTIONABLE') ? (
                  <HeroButton size="sm" radius="full" variant="light" onPress={resetFilters}>
                    重置
                  </HeroButton>
                ) : null}
              </div>

              {/* Floating macOS Batch Action Bar when rows selected */}
              {selectedRowKeys.length > 0 ? (
                <div className="wfd-batch-bar" role="region" aria-label="批量处置栏">
                  <span>
                    已勾选 <b className="wfd-mono">{selectedRowKeys.length}</b> 个 SKU
                  </span>
                  <div className="wfd-batch-controls">
                    <Select
                      size="small"
                      value={batchStatus}
                      onChange={(v) => setBatchStatus(v as ActionStatus)}
                      style={{ width: 175 }}
                      options={ACTION_STATUS_OPTIONS.map((o) => ({ value: o.value, label: o.label }))}
                    />
                    <HeroButton
                      size="sm"
                      radius="full"
                      color="primary"
                      isLoading={batchBusy}
                      className="wfd-primary-pill"
                      onPress={() =>
                        void handleBatchUpdate(selectedRowKeys.map(String), batchStatus)
                      }
                    >
                      批量应用状态
                    </HeroButton>
                    <HeroButton
                      size="sm"
                      radius="full"
                      variant="light"
                      onPress={() => setSelectedRowKeys([])}
                    >
                      取消选择
                    </HeroButton>
                  </div>
                </div>
              ) : null}

              <Table<SkuDiagnosisRow>
                size="small"
                rowKey="sku"
                loading={loading && Boolean(data)}
                columns={columns}
                dataSource={filteredSkus}
                onChange={handleTableChange}
                rowSelection={{
                  selectedRowKeys,
                  onChange: (keys) => setSelectedRowKeys(keys),
                  preserveSelectedRowKeys: false,
                }}
                rowClassName={(r) =>
                  r.bucket === 'LUCKY_LOW_TIER'
                    ? 'wfd-row-lucky'
                    : r.bucket === 'EXTREME_OVERMEASURE' || r.bucket === 'ZERO_WEIGHT'
                      ? 'wfd-row-p0'
                      : ''
                }
                pagination={{
                  defaultPageSize: 30,
                  pageSizeOptions: ['20', '30', '50', '100'],
                  showSizeChanger: true,
                  showTotal: (total) => `共 ${total} 个 SKU`,
                }}
                scroll={{ x: 1480 }}
                locale={{
                  emptyText: (
                    <Empty
                      image={Empty.PRESENTED_IMAGE_SIMPLE}
                      description="当前筛选条件下没有匹配的 SKU"
                    />
                  ),
                }}
              />
            </div>
          ) : null}

          {/* VIEW B: Style Color × Size Heat-Map Matrix */}
          {mode === 'matrix' ? (
            <div className="wfd-matrix-layout">
              {/* Left Apple Sidebar Style List */}
              <aside className="wfd-style-rail" aria-label="款号列表">
                <div className="wfd-style-rail-search">
                  <Input
                    size="small"
                    value={matrixStyleSearch}
                    onChange={(e) => setMatrixStyleSearch(e.target.value)}
                    prefix={<SearchOutlined style={{ color: '#86868b' }} />}
                    placeholder="筛选款号…"
                    allowClear
                  />
                </div>
                <div className="wfd-style-rail-list">
                  {filteredMatrixStyles.map((st) => {
                    const active = currentMatrixStyle?.parentSku === st.parentSku;
                    return (
                      <button
                        key={st.parentSku}
                        type="button"
                        className={`wfd-style-item ${active ? 'is-active' : ''}`}
                        onClick={() => setMatrixStyle(st.parentSku)}
                      >
                        {st.imageUrl ? (
                          <img src={st.imageUrl} alt={st.parentSku} className="wfd-style-thumb" width={40} height={40} loading="lazy" />
                        ) : (
                          <div className="wfd-style-thumb is-fallback">{st.parentSku.slice(-4)}</div>
                        )}
                        <div className="wfd-style-info">
                          <div className="wfd-style-top">
                            <strong className="wfd-mono">{st.parentSku}</strong>
                            <span className="wfd-mono wfd-style-range">
                              {st.minFee != null ? `$${st.minFee.toFixed(2)}` : '—'}
                              {st.maxFee != null && st.maxFee !== st.minFee ? `–$${st.maxFee.toFixed(2)}` : ''}
                            </span>
                          </div>
                          <div className="wfd-style-badges">
                            {st.p0Count > 0 ? <span className="wfd-dot-badge is-red">P0·{st.p0Count}</span> : null}
                            {st.p1Count > 0 ? <span className="wfd-dot-badge is-orange">P1·{st.p1Count}</span> : null}
                            {st.p2Count > 0 ? <span className="wfd-dot-badge is-amber">P2·{st.p2Count}</span> : null}
                            {st.luckyCount > 0 ? <span className="wfd-dot-badge is-green">🛡️{st.luckyCount}</span> : null}
                            {st.under10Count > 0 ? <span className="wfd-dot-badge is-indigo">U10·{st.under10Count}</span> : null}
                            {st.p0Count === 0 && st.p1Count === 0 && st.p2Count === 0 && st.luckyCount === 0 && st.under10Count === 0 ? (
                              <span className="wfd-muted wfd-text-xs">全部正常 · {st.skuCount} SKU</span>
                            ) : null}
                          </div>
                        </div>
                      </button>
                    );
                  })}
                </div>
              </aside>

              {/* Right Matrix Canvas */}
              <div className="wfd-matrix-stage">
                {currentMatrixStyle ? (
                  <>
                    <div className="wfd-matrix-header">
                      <div className="wfd-matrix-title-group">
                        {currentMatrixStyle.imageUrl ? (
                          <img
                            src={currentMatrixStyle.imageUrl}
                            alt={currentMatrixStyle.parentSku}
                            className="wfd-matrix-thumb"
                            width={48}
                            height={48}
                          />
                        ) : null}
                        <div>
                          <div className="wfd-matrix-title-line">
                            <h3 className="wfd-mono" id="wfdMatrixCaption">{currentMatrixStyle.parentSku} 颜色 × 尺码配送费矩阵</h3>
                            <SkuLinkTag sku={currentMatrixStyle.parentSku} parentSku={currentMatrixStyle.parentSku} matched />
                            {currentMatrixStyle.replenishmentMode === 'CLEARANCE' ? (
                              <span className="wfd-mini-flag is-neutral">清算款</span>
                            ) : null}
                          </div>
                          <p className="wfd-card-sub">
                            点击任意色码格即可打开实测轨迹、实称模拟与英文申诉模板 · 确定可省{' '}
                            <b className="wfd-mono wfd-c-red">{fmtUsd(currentMatrixStyle.certainWindowUsd)}</b>（{windowDays}d） /{' '}
                            <b className="wfd-mono wfd-c-blue">{fmtUsd(currentMatrixStyle.certainInvUsd)}</b>（在库）
                            {currentMatrixStyle.luckyWindowUsd > 0 ? (
                              <>
                                {' · '}幸运保护反省 <b className="wfd-mono wfd-c-green">{fmtUsd(currentMatrixStyle.luckyWindowUsd)}</b>
                              </>
                            ) : null}
                          </p>
                        </div>
                      </div>
                      <AppleSegmentedTabs
                        ariaLabel="矩阵单元格显示指标"
                        value={matrixMetric}
                        options={MATRIX_METRIC_OPTIONS}
                        onChange={setMatrixMetric}
                      />
                    </div>

                    {/* Matrix Legend */}
                    <div className="wfd-matrix-legend">
                      {(['EXTREME_OVERMEASURE', 'DIM_WEIGHT_TRAP', 'BORDERLINE_075', 'UNDER_10_SURCHARGE', 'LUCKY_LOW_TIER', 'NORMAL'] as DiagnosisBucket[]).map((k) => {
                        const v = BUCKET_VISUALS[k];
                        return (
                          <span key={k} className="wfd-ml-item">
                            <i style={{ background: v.bg, borderColor: v.border }} />
                            {v.short}
                          </span>
                        );
                      })}
                      <span className="wfd-ml-item"><b className="wfd-inv-glyph">↓</b> 尺码倒挂</span>
                      <span className="wfd-ml-item"><b className="wfd-tracked-dot" /> 已登记处置</span>
                    </div>

                    {/* Accessible sticky responsive table wrapper (responsive-table guide) */}
                    <div
                      className="wfd-matrix-scroll"
                      tabIndex={0}
                      role="region"
                      aria-labelledby="wfdMatrixCaption"
                    >
                      <table className="wfd-matrix-table">
                        <caption className="wfd-sr-only">
                          {currentMatrixStyle.parentSku} 颜色与尺码 WFS 配送费热力矩阵
                        </caption>
                        <thead>
                          <tr>
                            <th scope="col" className="wfd-matrix-corner">颜色 \ 尺码</th>
                            {currentMatrixStyle.sizes.map((sz) => (
                              <th scope="col" key={sz}>{sz}</th>
                            ))}
                          </tr>
                        </thead>
                        <tbody>
                          {currentMatrixStyle.colors.map((color) => (
                            <tr key={color}>
                              <th scope="row" title={color}>{color}</th>
                              {currentMatrixStyle.sizes.map((sz) => {
                                const cell = matrixLookup.get(`${color}||${sz}`);
                                if (!cell) {
                                  return (
                                    <td key={sz} className="wfd-matrix-empty">
                                      <span>—</span>
                                    </td>
                                  );
                                }
                                const v = BUCKET_VISUALS[cell.bucket];
                                const isLucky = cell.bucket === 'LUCKY_LOW_TIER';
                                const displayFee = cell.chargedFee ?? cell.effectiveBaseFee;
                                return (
                                  <td key={sz}>
                                    <HeroTooltip
                                      content={
                                        <div className="wfd-cell-tip">
                                          <div className="wfd-mono"><b>{cell.sku}</b></div>
                                          <div>{v.label} · {cell.recommendedActionLabel}</div>
                                          <div className="wfd-mono">
                                            实扣 {fmtUsd(displayFee)} (目标 {fmtUsd(cell.targetFee)}) · 占比{' '}
                                            {cell.chargedFeeRatioPct != null ? `${cell.chargedFeeRatioPct.toFixed(1)}%` : '—'}
                                          </div>
                                          <div className="wfd-mono">
                                            重 {fmtDec(cell.weightLb, 2)} lb / 体积重 {fmtDec(cell.dimWt139, 2)} lb
                                            {cell.lengthIn != null
                                              ? ` (${cell.lengthIn.toFixed(1)}×${cell.widthIn?.toFixed(1)}×${cell.heightIn?.toFixed(1)} in)`
                                              : ''}
                                          </div>
                                          <div className="wfd-mono">
                                            {windowDays}d 售 {cell.soldWindow} · 在库 {cell.wfsAvail}
                                            {isLucky
                                              ? ` · 反省 ${fmtUsd(cell.protectedWindowUsd)}`
                                              : cell.overpayWindowUsd > 0
                                                ? ` · 多扣 ${fmtUsd(cell.overpayWindowUsd)}`
                                                : ''}
                                          </div>
                                          {cell.sizeInversionDetail ? <div>⚠️ {cell.sizeInversionDetail}</div> : null}
                                        </div>
                                      }
                                    >
                                      <button
                                        type="button"
                                        className={`wfd-heat-cell is-${cell.bucket.toLowerCase()} ${cell.sizeInversionFlag ? 'has-inversion' : ''}`}
                                        style={{
                                          background: cell.bucket === 'NORMAL' ? '#fafafa' : v.bg,
                                          borderColor: cell.bucket === 'NORMAL' ? 'rgba(0,0,0,0.06)' : v.border,
                                        }}
                                        onClick={() => setActiveSkuKey(cell.sku)}
                                      >
                                        {cell.sizeInversionFlag ? (
                                          <span className="wfd-cell-flag-inv" aria-hidden="true">↓</span>
                                        ) : null}
                                        {isLucky ? (
                                          <span className="wfd-cell-flag-shield" aria-hidden="true">
                                            <LockOutlined />
                                          </span>
                                        ) : null}
                                        {cell.hasSavedAction ? (
                                          <span className="wfd-cell-flag-dot" aria-hidden="true" />
                                        ) : null}

                                        {matrixMetric === 'fee' ? (
                                          <>
                                            <strong className="wfd-mono" style={{ color: cell.bucket === 'NORMAL' ? '#1d1d1f' : v.text }}>
                                              {fmtUsd(displayFee)}
                                            </strong>
                                            <small className="wfd-mono">
                                              {cell.weightLb != null ? `${cell.weightLb.toFixed(2)} lb` : '无重'}
                                            </small>
                                          </>
                                        ) : matrixMetric === 'ratio' ? (
                                          <>
                                            <strong className="wfd-mono" style={{ color: cell.bucket === 'NORMAL' ? '#1d1d1f' : v.text }}>
                                              {cell.chargedFeeRatioPct != null ? `${cell.chargedFeeRatioPct.toFixed(1)}%` : '—'}
                                            </strong>
                                            <small className="wfd-mono">{fmtUsd(cell.effectivePrice)}</small>
                                          </>
                                        ) : matrixMetric === 'dim' ? (
                                          <>
                                            <strong className="wfd-mono" style={{ color: cell.bucket === 'NORMAL' ? '#1d1d1f' : v.text }}>
                                              {fmtDec(cell.weightLb, 2)} lb
                                            </strong>
                                            <small className="wfd-mono">
                                              dim {fmtDec(cell.dimWt139, 2)}
                                            </small>
                                          </>
                                        ) : (
                                          <>
                                            <strong className="wfd-mono" style={{ color: isLucky ? '#1c7c34' : cell.savingPerUnitUsd > 0 ? v.text : '#86868b' }}>
                                              {isLucky
                                                ? `+${fmtUsd(cell.protectedWindowUsd, 0)}`
                                                : cell.overpayWindowUsd > 0 || cell.invSavingsUsd > 0
                                                  ? fmtUsd(cell.invSavingsUsd, 0)
                                                  : '—'}
                                            </strong>
                                            <small className="wfd-mono">库 {cell.wfsAvail} · 售 {cell.soldWindow}</small>
                                          </>
                                        )}
                                      </button>
                                    </HeroTooltip>
                                  </td>
                                );
                              })}
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>
                  </>
                ) : (
                  <Empty description="暂无款号数据" />
                )}
              </div>
            </div>
          ) : null}

          {/* VIEW C: Operational Action & Reimbursement Tracker */}
          {mode === 'tracker' ? (
            <div className="wfd-tracker-grid">
              {trackerGroups.map((g) => (
                <div key={g.value} className="wfd-tracker-col">
                  <div className="wfd-tracker-col-head">
                    <span className="wfd-status-pill is-static" style={{ color: g.color, background: g.bg }}>
                      {g.short}
                    </span>
                    <strong className="wfd-mono">{g.count}</strong>
                  </div>
                  <div className="wfd-tracker-col-sum wfd-mono">
                    {g.value === 'RESOLVED' || g.reimbursed > 0
                      ? `已追赔 ${fmtUsd(g.reimbursed)}`
                      : `${windowDays}d ${fmtUsd(g.winUsd, 0)} · 库 ${fmtUsd(g.invUsd, 0)}`}
                  </div>
                  <div className="wfd-tracker-list">
                    {g.rows.length > 0 ? (
                      g.rows.map((r) => {
                        const v = BUCKET_VISUALS[r.bucket];
                        return (
                          <button
                            key={r.sku}
                            type="button"
                            className="wfd-tracker-card"
                            onClick={() => setActiveSkuKey(r.sku)}
                          >
                            <div className="wfd-tracker-card-top">
                              <i className="wfd-dot" style={{ background: v.dot }} />
                              <span className="wfd-mono">{r.sku}</span>
                            </div>
                            <div className="wfd-tracker-card-sub wfd-mono">
                              <span>{fmtUsd(r.chargedFee ?? r.effectiveBaseFee)} → {fmtUsd(r.targetFee)}</span>
                              <span>库 {r.wfsAvail}</span>
                            </div>
                            {r.caseId || r.actualWeightG != null ? (
                              <div className="wfd-tracker-card-extra wfd-mono">
                                {r.caseId ? `Case ${r.caseId}` : ''}
                                {r.caseId && r.actualWeightG != null ? ' · ' : ''}
                                {r.actualWeightG != null ? `实称 ${r.actualWeightG.toFixed(0)}g` : ''}
                              </div>
                            ) : null}
                          </button>
                        );
                      })
                    ) : (
                      <div className="wfd-tracker-empty">暂无记录</div>
                    )}
                  </div>
                  {g.count > 0 ? (
                    <button
                      type="button"
                      className="wfd-tracker-more"
                      onClick={() => {
                        setBucketFilter('ALL');
                        setStatusFilter(g.value);
                        setMode('table');
                      }}
                    >
                      在明细表中查看全部 {g.count} 个 →
                    </button>
                  ) : null}
                </div>
              ))}
            </div>
          ) : null}
        </section>

        {/* SKU Slide-Over Inspector Drawer */}
        <WfsFeeSkuDrawer
          row={activeRow}
          windowDays={windowDays}
          fxRate={fxRate}
          onClose={() => setActiveSkuKey(null)}
          onSaved={handleActionSaved}
        />

        {/* Quick Report Sync Drawer */}
        <Drawer
          open={importOpen}
          onClose={() => setImportOpen(false)}
          width={520}
          rootClassName="wb-detail-drawer"
          title="同步最新 WFS 报表"
          styles={{
            mask: { backdropFilter: 'blur(6px)', backgroundColor: 'rgba(15, 23, 42, 0.22)' },
          }}
        >
          <div className="wfd-import-stack">
            <p className="wfd-card-sub">
              直接复用 WFS 官方导入通道（自动 SHA-256 去重与批次审计）。导入成功后，本页长宽高重、基础配送费与所有诊断分桶会自动重算。
            </p>
            <div className="wfd-import-block">
              <h4>1. Storage 仓储报表（更新实测长 / 宽 / 高 / 重）</h4>
              <FileUploadDropzone
                title="拖拽或点击上传 Storage_Report.xlsx / .csv"
                hint={`当前最新周期：${m?.latestStoragePeriodStart || '—'} ~ ${m?.latestStoragePeriodEnd || '未导入'}`}
                accentColor={WORKBENCH_COLORS.productionGreen}
                uploading={storageUploading}
                onUploadFile={(file) => void handleUpload('storage', file)}
                onValidationError={(msg) => setStorageFeedback({ isError: true, message: msg, errors: [] })}
              />
              <ImportFeedbackAlert feedback={storageFeedback} onClose={() => setStorageFeedback(null)} />
            </div>
            <div className="wfd-import-block">
              <h4>2. Settlement 结算报表（更新实扣配送费 &amp; Under$10 标记）</h4>
              <FileUploadDropzone
                title="拖拽或点击上传 Settlement_Report.xlsx / .csv"
                hint={`当前最新周期：${m?.latestSettlementPeriodStart || '—'} ~ ${m?.latestSettlementPeriodEnd || '未导入'}`}
                accentColor={WORKBENCH_COLORS.walmartBlue}
                uploading={settleUploading}
                onUploadFile={(file) => void handleUpload('settlements', file)}
                onValidationError={(msg) => setSettleFeedback({ isError: true, message: msg, errors: [] })}
              />
              <ImportFeedbackAlert feedback={settleFeedback} onClose={() => setSettleFeedback(null)} />
            </div>
          </div>
        </Drawer>

        {/* WFS Billing Formula & Action Priority Drawer */}
        <Drawer
          open={ruleOpen}
          onClose={() => setRuleOpen(false)}
          width={500}
          rootClassName="wb-detail-drawer"
          title="WFS 服饰计费口径与处置优先级"
          styles={{
            mask: { backdropFilter: 'blur(6px)', backgroundColor: 'rgba(15, 23, 42, 0.22)' },
          }}
        >
          <div className="wfd-rule-stack">
            <section className="wfd-rule-box">
              <h4>实测反推的 3 条关键计费规则</h4>
              <ul>
                <li>
                  <b>+0.25 lb（4 oz / 113.4g）包装耗材重：</b>Walmart WFS 计算 shipping weight 时自动加 0.25 lb，所以{' '}
                  <span className="wfd-mono">$3.95</span> 档的真实商品门槛是{' '}
                  <b className="wfd-mono">≤ 0.75 lb（340.2g）</b>，而非 1.00 lb。
                </li>
                <li>
                  <b>轻小件免体积重：</b>实测 <span className="wfd-mono">≤ 0.75 lb</span> 全部按{' '}
                  <span className="wfd-mono">$3.95</span> 结算，不计体积重；
                  <span className="wfd-mono">0.76–1.00 lb</span> 大多按 <span className="wfd-mono">$5.45</span> 结算；
                  <span className="wfd-mono">&gt; 1.00 lb</span> 按 <span className="wfd-mono">MAX(实重, L×W×H/139) + 0.25 lb</span> 进档。
                </li>
                <li>
                  <b>Under$10 低价附加费隔离：</b>售价 <span className="wfd-mono">&lt; $10.00</span> 会额外叠加{' '}
                  <span className="wfd-mono">+$1.00</span>，系统已自动剥离并单独归类，避免误报为仓库误测。
                </li>
              </ul>
            </section>

            <section className="wfd-rule-box">
              <h4>WFS 服饰阶梯费率（含 +$0.50 服饰费）</h4>
              <div className="wfd-ladder-grid wfd-mono">
                <span>Shipping ≤ 1 lb（实重 ≤ 0.75 lb / 340g）</span><b>$3.95</b>
                <span>Shipping 1–2 lb（实重 0.76–1.75 lb）</span><b>$5.45 <small>+$1.50</small></b>
                <span>Shipping 2–3 lb（实重 1.76–2.75 lb）</span><b>$5.95 <small>+$0.50</small></b>
                <span>Shipping 3–4 lb（实重 2.76–3.75 lb）</span><b>$6.25 <small>+$0.30</small></b>
                <span>Shipping &gt; 4 lb（每增加 1 lb）</span><b>+$0.40/lb</b>
              </div>
            </section>

            <section className="wfd-rule-box">
              <h4>推荐处置 4 级顺序（把淘汰/重上放最后）</h4>
              <ol>
                <li><b>P0 极端误测：</b>优先开 Seller Center Case 申请 Cubiscan 重测 + 历史差额赔付，保留全部评价与权重。</li>
                <li><b>P1 体积重跨档 / P2 卡线：</b>本地电子秤复称，下批翻单改紧压/抽气袋或薄袋去吊牌后再复测。</li>
                <li><b>淘汰 / 换标重上（兜底）：</b>仅当申诉受阻，且 SKU 处于<b>低库存（≤5）+ 低评论（≤5）</b>时再淘汰或重建 SKU/GTIN。</li>
                <li><b>🛡️ 幸运低档保护：</b>反向低测享 $3.95 的 SKU 默认锁死，严禁发起整款重测！</li>
              </ol>
            </section>
          </div>
        </Drawer>
      </div>
    </ConfigProvider>
  );
};
