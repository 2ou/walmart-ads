import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  Alert,
  ConfigProvider,
  Empty,
  Table,
} from 'antd';
import type { TableProps } from 'antd';
import { ReloadOutlined } from '@ant-design/icons';
import zhCN from 'antd/locale/zh_CN';
import {
  HeroButton,
  HeroSpinner,
  SkuLinkTag,
} from '../../components';
import { workbenchBridge } from '../../bridge/workbenchBridge';
import { WORKBENCH_COLORS, getWorkbenchTheme } from '../../theme/workbenchTheme';

const ACCENT = WORKBENCH_COLORS.walmartBlue;

interface DailyRow {
  date: string;
  orders: number;
  revenue: number;
  avgOrderValue: number;
  impressions: number;
  clicks: number;
  spend: number;
  adOrders: number;
  ctr: number;
  cpc: number;
  conversionRate: number;
}

interface RecentDailyResponse {
  days: number;
  start: string;
  end: string;
  summary: {
    totalOrders: number;
    totalRevenue: number;
    avgOrderValue: number;
    totalImpressions: number;
    totalClicks: number;
    totalSpend: number;
    totalAdOrders: number;
    ctr: number;
    cpc: number;
    conversionRate: number;
  };
  daily: DailyRow[];
}

interface StyleSalesResponse {
  days: number;
  grandTotal: number;
  catalogStyleCount?: number;
  dates: string[];
  series: Record<string, number[]>;
  ranking: Array<{
    style: string;
    totalQty: number;
    share: number;
    imageUrl?: string | null;
  }>;
}

interface AdProductRow {
  style: string;
  imageUrl?: string | null;
  spend: number;
  sales: number;
  roas: number;
  acos: number;
  orders: number;
  clicks: number;
  impressions: number;
  ctr: number;
  cpc: number;
  conversionRate: number;
}

interface AdProductsResponse {
  latest?: boolean;
  end?: string;
  summary: {
    totalSpend: number;
    totalSales: number;
    roas: number;
    acos: number;
    totalOrders: number;
    totalImpressions: number;
  };
  products: AdProductRow[];
}

interface PivotTableRow {
  key: string;
  date: string;
  total: number;
  [styleKey: string]: string | number;
}

interface KpiItem {
  key: string;
  label: string;
  value: string;
  note: string;
  tone?: 'default' | 'accent' | 'green' | 'amber';
}

function numVal(v: unknown): number {
  const n = Number(v);
  return Number.isFinite(n) ? n : 0;
}

function intText(v: unknown): string {
  return Math.round(numVal(v)).toLocaleString('zh-CN');
}

function moneyText(v: unknown, digits = 2): string {
  const n = Number(v);
  if (!Number.isFinite(n)) return '—';
  return `$${n.toLocaleString('en-US', {
    minimumFractionDigits: digits,
    maximumFractionDigits: digits,
  })}`;
}

function pctText(v: unknown, digits = 1): string {
  const n = Number(v);
  if (!Number.isFinite(n)) return '—';
  return `${(n * 100).toFixed(digits)}%`;
}

function ratioText(v: unknown): string {
  const n = Number(v);
  if (!Number.isFinite(n)) return '—';
  return `${n.toFixed(2)}x`;
}

function shortDate(iso: string): string {
  const parts = String(iso || '').split('-');
  return parts.length === 3 ? `${parts[1]}-${parts[2]}` : iso;
}

function weekdayCN(dateStr: string): string {
  const parts = String(dateStr || '').split('-').map(Number);
  if (parts.length !== 3 || parts.some(Number.isNaN)) return '';
  const d = new Date(parts[0], parts[1] - 1, parts[2]);
  return `周${'日一二三四五六'.charAt(d.getDay())}`;
}

function shortStyleBadge(code: string): string {
  const digits = code.match(/\d+$/)?.[0];
  if (digits) return digits.slice(-3);
  return code.slice(0, 3).toUpperCase();
}

const StyleThumb: React.FC<{ url?: string | null; code: string; size?: number }> = ({
  url,
  code,
  size = 32,
}) => {
  const trimmed = (url || '').trim();
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    setFailed(false);
  }, [trimmed, code]);

  if (!trimmed || failed) {
    return (
      <span
        className="rs-thumb-fallback"
        style={{ width: size, height: size }}
        aria-hidden="true"
      >
        {shortStyleBadge(code)}
      </span>
    );
  }

  return (
    <img
      src={trimmed}
      alt={code}
      width={size}
      height={size}
      loading="lazy"
      onError={() => setFailed(true)}
      className="rs-thumb-img"
      style={{ width: size, height: size }}
    />
  );
};

const AppleKpiRow: React.FC<{ items: KpiItem[]; columns: 4 | 5 | 6; loading?: boolean }> = ({
  items,
  columns,
  loading = false,
}) => (
  <div className={`rs-kpi-grid rs-kpi-cols-${columns}`}>
    {items.map((item) => (
      <div
        key={item.key}
        className={`rs-kpi-card${item.tone && item.tone !== 'default' ? ` is-${item.tone}` : ''}`}
      >
        <div className="rs-kpi-label">
          <span>{item.label}</span>
          {item.tone === 'accent' ? <i className="rs-kpi-dot is-blue" aria-hidden="true" /> : null}
          {item.tone === 'green' ? <i className="rs-kpi-dot is-green" aria-hidden="true" /> : null}
          {item.tone === 'amber' ? <i className="rs-kpi-dot is-amber" aria-hidden="true" /> : null}
        </div>
        <div className={`rs-kpi-value${loading ? ' is-loading' : ''}`}>
          {loading ? '—' : item.value}
        </div>
        <div className="rs-kpi-note">{item.note}</div>
      </div>
    ))}
  </div>
);

let recentLoadHandler: (() => void) | null = null;
let pendingRecentLoad = false;

export function triggerRecentLoad(): void {
  if (recentLoadHandler) {
    pendingRecentLoad = false;
    recentLoadHandler();
  } else {
    pendingRecentLoad = true;
  }
}

export const RecentSalesView: React.FC = () => {
  const [dailyData, setDailyData] = useState<RecentDailyResponse | null>(null);
  const [styleSales, setStyleSales] = useState<StyleSalesResponse | null>(null);
  const [adProducts, setAdProducts] = useState<AdProductsResponse | null>(null);
  const [adProductsLatest, setAdProductsLatest] = useState<AdProductsResponse | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [hoverTrendIdx, setHoverTrendIdx] = useState<number | null>(null);
  const [hoverPos, setHoverPos] = useState<{ x: number; y: number; stageW: number; stageH: number } | null>(null);
  const [visibleSeries, setVisibleSeries] = useState({
    revenue: true,
    spend: true,
    units: true,
  });
  const [adTableFilter, setAdTableFilter] = useState<'active' | 'all'>('active');

  const requestIdRef = useRef(0);
  const chartStageRef = useRef<HTMLDivElement | null>(null);

  const loadData = useCallback(async () => {
    const reqId = ++requestIdRef.current;
    setLoading(true);
    setError(null);
    setHoverTrendIdx(null);
    setHoverPos(null);
    try {
      const query = workbenchBridge.getAnalysisQuery();
      const [dData, sData, aData, aLatest] = await Promise.all([
        workbenchBridge.apiFetch<RecentDailyResponse>(`/api/recent/daily?${query}`),
        workbenchBridge.apiFetch<StyleSalesResponse>(`/api/recent/styles?${query}`),
        workbenchBridge.apiFetch<AdProductsResponse>(`/api/recent/ad-products?${query}`),
        workbenchBridge
          .apiFetch<AdProductsResponse>('/api/recent/ad-products?days=1&latest=true')
          .catch(() => null),
      ]);
      if (reqId !== requestIdRef.current) return;
      setDailyData(dData);
      setStyleSales(sData);
      setAdProducts(aData);
      setAdProductsLatest(aLatest);
    } catch (err) {
      if (reqId !== requestIdRef.current) return;
      setError(err instanceof Error ? err.message : '每日销售数量统计读取失败');
    } finally {
      if (reqId === requestIdRef.current) setLoading(false);
    }
  }, []);

  useEffect(() => {
    recentLoadHandler = () => {
      void loadData();
    };
    if (pendingRecentLoad) {
      pendingRecentLoad = false;
      void loadData();
    }
    return () => {
      recentLoadHandler = null;
    };
  }, [loadData]);

  const overviewMetrics: KpiItem[] = useMemo(() => {
    const s = dailyData?.summary;
    const spendRatio = s && s.totalRevenue > 0 ? s.totalSpend / s.totalRevenue : 0;
    const adOrderShare = s && s.totalOrders > 0 ? s.totalAdOrders / s.totalOrders : 0;
    return [
      { key: 'units', label: '总销量', value: s ? `${intText(s.totalOrders)} 件` : '—', note: '窗口累计销量', tone: 'green' },
      { key: 'revenue', label: '总销售额', value: s ? moneyText(s.totalRevenue) : '—', note: '窗口累计 GMV', tone: 'accent' },
      { key: 'revenuePerUnit', label: '件均销售额', value: s ? moneyText(s.avgOrderValue) : '—', note: '销售额 / 销量' },
      { key: 'imp', label: '曝光量', value: s ? intText(s.totalImpressions) : '—', note: '广告总曝光' },
      { key: 'clicks', label: '点击量', value: s ? intText(s.totalClicks) : '—', note: '广告总点击' },
      {
        key: 'spend',
        label: '广告费',
        value: s ? moneyText(s.totalSpend) : '—',
        note: s ? `费销比 ${pctText(spendRatio, 1)} · CPC ${moneyText(s.cpc)}` : '窗口累计',
        tone: 'amber',
      },
      {
        key: 'adOrders',
        label: '广告归因订单',
        value: s ? `${intText(s.totalAdOrders)} 单` : '—',
        note: s ? `占总销量 ${pctText(adOrderShare, 1)}` : '窗口累计',
      },
      { key: 'ctr', label: 'CTR', value: s ? pctText(s.ctr, 2) : '—', note: '点击 / 曝光' },
      { key: 'cpc', label: 'CPC', value: s ? moneyText(s.cpc) : '—', note: '广告费 / 点击' },
      { key: 'cvr', label: '广告转化率', value: s ? pctText(s.conversionRate, 2) : '—', note: '归因订单 / 点击' },
    ];
  }, [dailyData]);

  const dailyColumns: TableProps<DailyRow>['columns'] = useMemo(
    () => [
      {
        title: '日期',
        key: 'date',
        width: 112,
        fixed: 'left',
        render: (_, r) => (
          <span className="rs-date-cell">
            <strong className="wb-mono">{shortDate(r.date)}</strong>
            <span className="rs-weekday-tag">{weekdayCN(r.date)}</span>
          </span>
        ),
      },
      {
        title: '销量(件)',
        dataIndex: 'orders',
        align: 'right',
        width: 78,
        render: (v) => <strong className="wb-num">{intText(v)}</strong>,
      },
      {
        title: '销售额',
        dataIndex: 'revenue',
        align: 'right',
        width: 96,
        render: (v) => <span className="wb-num">{moneyText(v)}</span>,
      },
      {
        title: '件均价',
        dataIndex: 'avgOrderValue',
        align: 'right',
        width: 78,
        render: (v) => <span className="wb-num">{moneyText(v)}</span>,
      },
      {
        title: '曝光量',
        dataIndex: 'impressions',
        align: 'right',
        width: 88,
        render: (v) => <span className="wb-num">{intText(v)}</span>,
      },
      {
        title: '点击量',
        dataIndex: 'clicks',
        align: 'right',
        width: 68,
        render: (v) => <span className="wb-num">{intText(v)}</span>,
      },
      {
        title: '广告费',
        dataIndex: 'spend',
        align: 'right',
        width: 84,
        render: (v) => <span className="wb-num">{moneyText(v)}</span>,
      },
      {
        title: '归因订单',
        dataIndex: 'adOrders',
        align: 'right',
        width: 78,
        render: (v) => <span className="wb-num">{intText(v)}</span>,
      },
      {
        title: 'CTR',
        dataIndex: 'ctr',
        align: 'right',
        width: 68,
        render: (v) => <span className="wb-num">{pctText(v, 2)}</span>,
      },
      {
        title: 'CPC',
        dataIndex: 'cpc',
        align: 'right',
        width: 68,
        render: (v) => <span className="wb-num">{moneyText(v)}</span>,
      },
      {
        title: '转化率',
        dataIndex: 'conversionRate',
        align: 'right',
        width: 74,
        render: (v) => <span className="wb-num">{pctText(v, 2)}</span>,
      },
      {
        title: '件均广费',
        key: 'spendPerUnit',
        align: 'right',
        width: 78,
        render: (_, r) => (
          <span className="wb-num">{numVal(r.orders) > 0 ? moneyText(numVal(r.spend) / numVal(r.orders)) : '—'}</span>
        ),
      },
      {
        title: '广费/归因单',
        key: 'spendPerAdOrder',
        align: 'right',
        width: 92,
        render: (_, r) => (
          <span className="wb-num">
            {numVal(r.adOrders) > 0 ? moneyText(numVal(r.spend) / numVal(r.adOrders)) : '—'}
          </span>
        ),
      },
    ],
    [],
  );

  const pivotModel = useMemo(() => {
    if (!styleSales?.dates?.length || !styleSales.series) {
      return {
        orderedStyles: [] as string[],
        rows: [] as PivotTableRow[],
        colTotals: {} as Record<string, number>,
        grandTotal: 0,
        maxCell: 1,
      };
    }
    const series = styleSales.series;
    const orderedStyles = styleSales.ranking.map(({ style }) => style).filter((style) => style in series);
    const colTotals: Record<string, number> = Object.fromEntries(orderedStyles.map((st) => [st, 0]));
    let grandTotal = 0;
    let maxCell = 1;

    const rows: PivotTableRow[] = styleSales.dates.map((dateStr, i) => {
      let rowTotal = 0;
      const item: PivotTableRow = { key: dateStr, date: dateStr, total: 0 };
      orderedStyles.forEach((st) => {
        const val = (series[st] || [])[i] || 0;
        item[st] = val;
        rowTotal += val;
        colTotals[st] += val;
        if (val > maxCell) maxCell = val;
      });
      item.total = rowTotal;
      grandTotal += rowTotal;
      return item;
    });

    return { orderedStyles, rows, colTotals, grandTotal, maxCell };
  }, [styleSales]);

  const pivotColumns: TableProps<PivotTableRow>['columns'] = useMemo(() => {
    const imageMap = new Map((styleSales?.ranking || []).map((r) => [r.style, r.imageUrl || '']));
    return [
      {
        title: '日期',
        dataIndex: 'date',
        key: 'date',
        fixed: 'left',
        align: 'center',
        width: 96,
        render: (d: string) => (
          <span className="rs-pivot-date">
            <strong className="wb-mono">{shortDate(d)}</strong>
          </span>
        ),
      },
      ...pivotModel.orderedStyles.map((st) => ({
        title: (
          <div className="rs-pivot-col-head">
            <StyleThumb url={imageMap.get(st)} code={st} size={28} />
            <SkuLinkTag sku={st} parentSku={st} />
          </div>
        ),
        dataIndex: st,
        key: st,
        align: 'center' as const,
        width: 118,
        render: (val: number) => {
          const v = numVal(val);
          if (v <= 0) {
            return <span className="rs-pivot-zero">—</span>;
          }
          const intensity = Math.min(1, v / Math.max(1, pivotModel.maxCell));
          const bgAlpha = (0.04 + intensity * 0.14).toFixed(3);
          return (
            <span
              className="rs-pivot-heat wb-num"
              style={{ backgroundColor: `rgba(0, 113, 227, ${bgAlpha})` }}
            >
              {intText(v)}
            </span>
          );
        },
      })),
      {
        title: '合计',
        dataIndex: 'total',
        key: 'total',
        fixed: 'right',
        align: 'center',
        width: 88,
        render: (val: number) => (
          <strong className="wb-num" style={{ color: ACCENT }}>
            {intText(val)}
          </strong>
        ),
      },
    ];
  }, [pivotModel.orderedStyles, pivotModel.maxCell, styleSales?.ranking]);

  const styleMetrics: KpiItem[] = useMemo(() => {
    const days = Math.max(1, styleSales?.days || 1);
    const grand = styleSales?.grandTotal || 0;
    const head = styleSales?.ranking?.[0];
    const activeCatalogStyles =
      styleSales && typeof styleSales.catalogStyleCount === 'number' && styleSales.catalogStyleCount > 0
        ? styleSales.catalogStyleCount
        : styleSales?.ranking?.length || 0;
    const soldStyles = styleSales?.ranking?.length || 0;

    return [
      {
        key: 'activeStyles',
        label: '在售款数',
        value: styleSales ? `${intText(activeCatalogStyles)} 款` : '—',
        note: styleSales ? `产品库全部在售 · 窗口动销 ${intText(soldStyles)} 款` : '产品库在售款数',
        tone: 'accent',
      },
      {
        key: 'totalUnits',
        label: '窗口总销量',
        value: styleSales ? `${intText(grand)} 件` : '—',
        note: '累计销量件数',
        tone: 'green',
      },
      {
        key: 'avgDaily',
        label: '日均销量',
        value: styleSales ? `${intText(grand / days)} 件` : '—',
        note: '总量 / 窗口天数',
      },
      {
        key: 'topShare',
        label: '头部款占比',
        value: head ? pctText(head.share, 0) : '—',
        note: head ? `Top 1 · ${head.style}` : '—',
      },
    ];
  }, [styleSales]);

  const adMetrics: KpiItem[] = useMemo(() => {
    const s = adProducts?.summary;
    return [
      { key: 'spend', label: '广告费', value: s ? moneyText(s.totalSpend) : '—', note: '窗口累计', tone: 'amber' },
      { key: 'sales', label: '归因销售', value: s ? moneyText(s.totalSales) : '—', note: '广告带来 GMV', tone: 'accent' },
      { key: 'roas', label: 'RoAS', value: s ? ratioText(s.roas) : '—', note: '归因销售 / 广告费', tone: 'green' },
      { key: 'acos', label: 'ACOS', value: s ? pctText(s.acos, 1) : '—', note: '广告费 / 归因销售' },
      { key: 'orders', label: '广告归因订单', value: s ? `${intText(s.totalOrders)} 单` : '—', note: '窗口累计' },
      { key: 'impressions', label: '曝光量', value: s ? intText(s.totalImpressions) : '—', note: '窗口累计' },
    ];
  }, [adProducts]);

  const adDetailSource = adProductsLatest?.products ? adProductsLatest : adProducts;
  const adDetailDay = adProductsLatest?.latest ? adProductsLatest.end : null;

  const filteredAdDetailRows = useMemo(() => {
    const list = adDetailSource?.products || [];
    if (adTableFilter === 'all') return list;
    return list.filter((p) => p.spend > 0 || p.sales > 0 || p.impressions > 0 || p.clicks > 0);
  }, [adDetailSource?.products, adTableFilter]);

  const adDetailActiveCount = useMemo(
    () =>
      (adDetailSource?.products || []).filter(
        (p) => p.spend > 0 || p.sales > 0 || p.impressions > 0 || p.clicks > 0,
      ).length,
    [adDetailSource?.products],
  );

  const adColumns: TableProps<AdProductRow>['columns'] = useMemo(
    () => [
      {
        title: '产品',
        key: 'style',
        width: 178,
        fixed: 'left',
        render: (_, row) => (
          <div className="rs-product-cell">
            <StyleThumb url={row.imageUrl} code={row.style} size={32} />
            <SkuLinkTag sku={row.style} parentSku={row.style} />
          </div>
        ),
      },
      {
        title: '广告支出',
        dataIndex: 'spend',
        align: 'right',
        width: 96,
        sorter: (a, b) => a.spend - b.spend,
        render: (v) => <span className="wb-num">{moneyText(v)}</span>,
      },
      {
        title: '归因销售总额',
        dataIndex: 'sales',
        align: 'right',
        width: 108,
        sorter: (a, b) => a.sales - b.sales,
        render: (v) => <strong className="wb-num">{moneyText(v)}</strong>,
      },
      {
        title: 'RoAS',
        dataIndex: 'roas',
        align: 'right',
        width: 82,
        sorter: (a, b) => a.roas - b.roas,
        render: (v) => {
          const n = numVal(v);
          const tone = n >= 4 ? 'is-good' : n >= 2 ? 'is-mid' : n > 0 ? 'is-low' : 'is-flat';
          return <span className={`rs-roas-pill wb-num ${tone}`}>{ratioText(v)}</span>;
        },
      },
      {
        title: 'ACOS',
        dataIndex: 'acos',
        align: 'right',
        width: 76,
        sorter: (a, b) => a.acos - b.acos,
        render: (v) => <span className="wb-num">{pctText(v, 1)}</span>,
      },
      {
        title: '归因订单',
        dataIndex: 'orders',
        align: 'right',
        width: 80,
        sorter: (a, b) => a.orders - b.orders,
        render: (v) => <span className="wb-num">{intText(v)}</span>,
      },
      {
        title: '点击次数',
        dataIndex: 'clicks',
        align: 'right',
        width: 78,
        render: (v) => <span className="wb-num">{intText(v)}</span>,
      },
      {
        title: '展示次数',
        dataIndex: 'impressions',
        align: 'right',
        width: 88,
        render: (v) => <span className="wb-num">{intText(v)}</span>,
      },
      {
        title: '点击率',
        dataIndex: 'ctr',
        align: 'right',
        width: 76,
        render: (v) => <span className="wb-num">{pctText(v, 2)}</span>,
      },
      {
        title: '平均 CPC',
        dataIndex: 'cpc',
        align: 'right',
        width: 82,
        render: (v) => <span className="wb-num">{moneyText(v)}</span>,
      },
      {
        title: '转化率(订单)',
        dataIndex: 'conversionRate',
        align: 'right',
        width: 96,
        render: (v) => <span className="wb-num">{pctText(v, 2)}</span>,
      },
    ],
    [],
  );

  const toggleSeries = (key: keyof typeof visibleSeries) => {
    setVisibleSeries((prev) => {
      const next = { ...prev, [key]: !prev[key] };
      if (!next.revenue && !next.spend && !next.units) return prev;
      return next;
    });
  };

  const trendSvg = useMemo(() => {
    const rows = dailyData?.daily || [];
    if (!rows.length) return null;

    const width = 1120;
    const height = 276;
    const left = 64;
    const right = 116;
    const top = 22;
    const bottom = 34;
    const plotW = width - left - right;
    const plotH = height - top - bottom;

    const maxSales = Math.max(...rows.map((r) => numVal(r.revenue)), 1) * 1.12;
    const maxSpend = Math.max(...rows.map((r) => numVal(r.spend)), 1) * 1.12;
    const maxUnits = Math.max(...rows.map((r) => numVal(r.orders)), 1) * 1.12;

    const xFor = (i: number) =>
      left + (rows.length === 1 ? plotW / 2 : (i * plotW) / (rows.length - 1));
    const ySales = (v: number) => top + plotH - (v / maxSales) * plotH;
    const ySpend = (v: number) => top + plotH - (v / maxSpend) * plotH;
    const yUnits = (v: number) => top + plotH - (v / maxUnits) * plotH;

    const linePath = (pts: Array<{ x: number; y: number }>) =>
      pts.map((pt, i) => `${i ? 'L' : 'M'}${pt.x.toFixed(1)},${pt.y.toFixed(1)}`).join(' ');

    const salesPts = rows.map((r, i) => ({ x: xFor(i), y: ySales(numVal(r.revenue)) }));
    const spendPts = rows.map((r, i) => ({ x: xFor(i), y: ySpend(numVal(r.spend)) }));
    const unitPts = rows.map((r, i) => ({ x: xFor(i), y: yUnits(numVal(r.orders)) }));

    const areaPath = `${linePath(salesPts)} L${salesPts[salesPts.length - 1].x.toFixed(1)},${
      top + plotH
    } L${salesPts[0].x.toFixed(1)},${top + plotH} Z`;
    const labelEvery = Math.max(1, Math.ceil(rows.length / 10));
    const activeIdx = hoverTrendIdx;
    const activeRow = activeIdx !== null ? rows[activeIdx] : null;

    const handleStageMouseMove = (e: React.MouseEvent<HTMLDivElement>) => {
      const stage = chartStageRef.current;
      if (!stage) return;
      const rect = stage.getBoundingClientRect();
      const relX = e.clientX - rect.left;
      const relY = e.clientY - rect.top;
      const svgEl = stage.querySelector('svg');
      const svgRect = svgEl ? svgEl.getBoundingClientRect() : rect;
      const svgRelX = ((e.clientX - svgRect.left) / Math.max(1, svgRect.width)) * width;

      let nearest = 0;
      let minDist = Infinity;
      for (let i = 0; i < salesPts.length; i++) {
        const d = Math.abs(salesPts[i].x - svgRelX);
        if (d < minDist) {
          minDist = d;
          nearest = i;
        }
      }
      setHoverTrendIdx(nearest);
      setHoverPos({ x: relX, y: relY, stageW: rect.width, stageH: rect.height });
    };

    const handleStageMouseLeave = () => {
      setHoverTrendIdx(null);
      setHoverPos(null);
    };

    const tooltipStyle: React.CSSProperties | undefined = hoverPos
      ? (() => {
          const tipW = 204;
          const tipH = 136;
          const preferLeft = hoverPos.x + 18 + tipW > hoverPos.stageW - 8;
          const leftPx = preferLeft
            ? Math.max(8, hoverPos.x - tipW - 16)
            : Math.min(hoverPos.stageW - tipW - 8, hoverPos.x + 16);
          const topPx = Math.min(Math.max(8, hoverPos.y - tipH / 2), Math.max(8, hoverPos.stageH - tipH - 8));
          return { left: leftPx, top: topPx, right: 'auto' };
        })()
      : undefined;

    return (
      <div
        ref={chartStageRef}
        className="rs-chart-stage"
        onMouseMove={handleStageMouseMove}
        onMouseLeave={handleStageMouseLeave}
      >
        <svg viewBox={`0 0 ${width} ${height}`} className="rs-trend-svg" preserveAspectRatio="xMidYMid meet">
          <defs>
            <linearGradient id="rsSalesGrad" x1="0" y1="0" x2="0" y2="1">
              <stop offset="0%" stopColor="#0071e3" stopOpacity="0.18" />
              <stop offset="100%" stopColor="#0071e3" stopOpacity="0.01" />
            </linearGradient>
          </defs>

          {[0, 0.25, 0.5, 0.75, 1].map((t) => {
            const y = top + plotH * t;
            return (
              <g key={t}>
                <line
                  x1={left}
                  x2={left + plotW}
                  y1={y}
                  y2={y}
                  stroke={t === 1 ? 'rgba(0, 0, 0, 0.10)' : 'rgba(0, 0, 0, 0.055)'}
                  strokeDasharray={t === 1 ? undefined : '3 4'}
                />
                {visibleSeries.revenue ? (
                  <text x={left - 10} y={y + 4} textAnchor="end" fontSize="11" fill="#6e6e73">
                    ${Math.round(maxSales * (1 - t)).toLocaleString('en-US')}
                  </text>
                ) : null}
                {visibleSeries.spend ? (
                  <text x={left + plotW + 12} y={y + 4} textAnchor="start" fontSize="11" fill="#c27803">
                    ${Math.round(maxSpend * (1 - t)).toLocaleString('en-US')}
                  </text>
                ) : null}
                {visibleSeries.units ? (
                  <text x={left + plotW + 66} y={y + 4} textAnchor="start" fontSize="11" fill="#248a3d">
                    {Math.round(maxUnits * (1 - t))}件
                  </text>
                ) : null}
              </g>
            );
          })}

          {activeIdx !== null ? (
            <line
              x1={salesPts[activeIdx].x}
              x2={salesPts[activeIdx].x}
              y1={top}
              y2={top + plotH}
              stroke="rgba(0, 113, 227, 0.28)"
              strokeWidth="1.2"
              strokeDasharray="3 3"
            />
          ) : null}

          {visibleSeries.revenue ? (
            <>
              <path d={areaPath} fill="url(#rsSalesGrad)" />
              <path d={linePath(salesPts)} fill="none" stroke="#0071e3" strokeWidth="2.6" strokeLinecap="round" strokeLinejoin="round" />
            </>
          ) : null}
          {visibleSeries.spend ? (
            <path d={linePath(spendPts)} fill="none" stroke="#ff9500" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round" />
          ) : null}
          {visibleSeries.units ? (
            <path d={linePath(unitPts)} fill="none" stroke="#248a3d" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round" />
          ) : null}

          {rows.map((r, i) => {
            const isHover = activeIdx === i;
            return (
              <g key={r.date}>
                {(i % labelEvery === 0 || i === rows.length - 1) && (
                  <text
                    x={salesPts[i].x}
                    y={height - 10}
                    textAnchor="middle"
                    fontSize="11"
                    fontWeight={isHover ? 600 : 400}
                    fill={isHover ? '#1d1d1f' : '#6e6e73'}
                  >
                    {shortDate(r.date)}
                  </text>
                )}
                {visibleSeries.revenue ? (
                  <circle
                    cx={salesPts[i].x}
                    cy={salesPts[i].y}
                    r={isHover ? 5.5 : 3.4}
                    fill="#0071e3"
                    stroke="#ffffff"
                    strokeWidth={isHover ? 2 : 1.4}
                  />
                ) : null}
                {visibleSeries.spend ? (
                  <circle
                    cx={spendPts[i].x}
                    cy={spendPts[i].y}
                    r={isHover ? 5.2 : 3.2}
                    fill="#ff9500"
                    stroke="#ffffff"
                    strokeWidth={isHover ? 2 : 1.4}
                  />
                ) : null}
                {visibleSeries.units ? (
                  <circle
                    cx={unitPts[i].x}
                    cy={unitPts[i].y}
                    r={isHover ? 5.2 : 3.2}
                    fill="#248a3d"
                    stroke="#ffffff"
                    strokeWidth={isHover ? 2 : 1.4}
                  />
                ) : null}
                <rect
                  x={salesPts[i].x - plotW / Math.max(1, rows.length) / 2}
                  y={top}
                  width={Math.max(18, plotW / Math.max(1, rows.length))}
                  height={plotH}
                  fill="transparent"
                  style={{ cursor: 'crosshair' }}
                  onMouseEnter={() => setHoverTrendIdx(i)}
                  onMouseLeave={() => setHoverTrendIdx(null)}
                />
              </g>
            );
          })}
        </svg>

        {activeRow && tooltipStyle ? (
          <div className="rs-chart-tooltip" style={tooltipStyle}>
            <div className="rs-chart-tooltip-head">
              <strong className="wb-mono">{activeRow.date}</strong>
              <span>{weekdayCN(activeRow.date)}</span>
            </div>
            <div className="rs-chart-tooltip-row">
              <span className="rs-dot-label"><i style={{ background: '#0071e3' }} />销售额</span>
              <strong className="wb-num">{moneyText(activeRow.revenue)}</strong>
            </div>
            <div className="rs-chart-tooltip-row">
              <span className="rs-dot-label"><i style={{ background: '#ff9500' }} />广告费</span>
              <strong className="wb-num">{moneyText(activeRow.spend)}</strong>
            </div>
            <div className="rs-chart-tooltip-row">
              <span className="rs-dot-label"><i style={{ background: '#248a3d' }} />销量</span>
              <strong className="wb-num">{intText(activeRow.orders)} 件</strong>
            </div>
            <div className="rs-chart-tooltip-foot">
              件均 {moneyText(activeRow.avgOrderValue)} · 归因 {intText(activeRow.adOrders)} 单
            </div>
          </div>
        ) : null}
      </div>
    );
  }, [dailyData?.daily, hoverTrendIdx, hoverPos, visibleSeries]);

  const reversedDaily = useMemo(() => [...(dailyData?.daily || [])].reverse(), [dailyData?.daily]);

  const topAdBars = useMemo(
    () =>
      [...(adProducts?.products || [])]
        .filter((p) => numVal(p.sales) > 0)
        .sort((a, b) => numVal(b.sales) - numVal(a.sales))
        .slice(0, 15),
    [adProducts?.products],
  );
  const maxAdSales = Math.max(...topAdBars.map((p) => numVal(p.sales)), 1);

  return (
    <ConfigProvider locale={zhCN} theme={getWorkbenchTheme(ACCENT)}>
      <div className="rs-page">
        <header className="rs-hero">
          <div className="rs-hero-main">
            <div className="rs-hero-eyebrow">DAILY SALES &amp; AD ANALYTICS</div>
            <h1 className="rs-hero-title">每日销售数量与各款广告表现</h1>
            <div className="rs-hero-status">
              <span className={`rs-status-dot${error ? ' is-error' : loading && !dailyData ? ' is-loading' : ''}`} />
              <span>
                {error
                  ? `读取失败：${error}`
                  : dailyData
                    ? `近 ${dailyData.days} 天（${dailyData.start} ~ ${dailyData.end}）· 共 ${dailyData.daily.length} 个业务日 · 北京时间 16:00 前显示至昨日`
                    : '正在读取每日销售数量统计…'}
              </span>
            </div>
          </div>

          <div className="rs-hero-actions">
            <div className="rs-hero-date-pill">
              <span className="rs-hero-date-label">最新业务日</span>
              <strong className="wb-mono">{dailyData?.end || '—'}</strong>
            </div>
            <HeroButton
              color="primary"
              variant="flat"
              radius="full"
              size="sm"
              startContent={!loading ? <ReloadOutlined /> : undefined}
              isLoading={loading}
              onPress={() => void loadData()}
              className="rs-refresh-btn"
            >
              刷新数据
            </HeroButton>
          </div>
        </header>

        {error ? (
          <Alert type="error" showIcon message="数据加载失败" description={error} />
        ) : null}

        <section className="rs-section" aria-label="经营概览">
          <div className="rs-section-head">
            <h2 className="rs-section-title">经营概览</h2>
            <span className="rs-section-hint">全店销量、GMV 与广告漏斗核心指标</span>
          </div>
          <AppleKpiRow items={overviewMetrics} columns={5} loading={loading && !dailyData} />
        </section>

        <section className="rs-card" aria-label="近期趋势">
          <div className="rs-card-header">
            <div>
              <h3 className="rs-card-title">近期趋势</h3>
              <p className="rs-card-subtitle">点击右侧图例可单独开关指标曲线，悬停查看当日完整指标</p>
            </div>
            <div className="rs-legend-group" role="group" aria-label="曲线开关">
              <button
                type="button"
                className={`rs-legend-pill${visibleSeries.revenue ? ' is-active' : ''}`}
                onClick={() => toggleSeries('revenue')}
              >
                <i style={{ background: '#0071e3' }} />
                销售额
              </button>
              <button
                type="button"
                className={`rs-legend-pill${visibleSeries.spend ? ' is-active' : ''}`}
                onClick={() => toggleSeries('spend')}
              >
                <i style={{ background: '#ff9500' }} />
                广告投入
              </button>
              <button
                type="button"
                className={`rs-legend-pill${visibleSeries.units ? ' is-active' : ''}`}
                onClick={() => toggleSeries('units')}
              >
                <i style={{ background: '#248a3d' }} />
                销量（件）
              </button>
            </div>
          </div>
          <div className="rs-card-body">
            {loading && !dailyData ? (
              <div className="rs-empty-box">
                <HeroSpinner color="primary" size="md" />
              </div>
            ) : trendSvg ? (
              trendSvg
            ) : (
              <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="没有趋势数据" />
            )}
          </div>
        </section>

        <section className="rs-card" aria-label="每日明细">
          <div className="rs-card-header">
            <div>
              <h3 className="rs-card-title">每日明细</h3>
              <p className="rs-card-subtitle">全店销量按件计，广告归因订单按单计，按日期倒序展示</p>
            </div>
          </div>
          <div className="rs-table-body">
            <Table<DailyRow>
              className="rs-apple-table"
              size="small"
              rowKey="date"
              columns={dailyColumns}
              dataSource={reversedDaily}
              loading={loading && !dailyData}
              pagination={{ pageSize: 20, showSizeChanger: false, size: 'small', hideOnSinglePage: true }}
              scroll={{ x: 1080 }}
              locale={{ emptyText: '没有每日明细' }}
            />
          </div>
        </section>

        <section className="rs-section" aria-label="各款销量">
          <div className="rs-section-head">
            <h2 className="rs-section-title">各款销量</h2>
            <span className="rs-section-hint">在售款数以产品库全部在售款为准</span>
          </div>
          <AppleKpiRow items={styleMetrics} columns={4} loading={loading && !styleSales} />
        </section>

        <section className="rs-card" aria-label="各款每日销量明细">
          <div className="rs-card-header">
            <div>
              <h3 className="rs-card-title">各款每日销量明细</h3>
              <p className="rs-card-subtitle">行 = 日期，列 = 款号（按销量降序），蓝色深浅直观反映单日销量热度</p>
            </div>
          </div>
          <div className="rs-table-body">
            <Table<PivotTableRow>
              className="rs-apple-table rs-pivot-table"
              size="small"
              rowKey="key"
              columns={pivotColumns}
              dataSource={pivotModel.rows}
              loading={loading && !styleSales}
              pagination={false}
              scroll={{ x: 'max-content' }}
              locale={{ emptyText: '没有各款销量数据' }}
              summary={() =>
                pivotModel.rows.length > 0 ? (
                  <Table.Summary fixed>
                    <Table.Summary.Row>
                      <Table.Summary.Cell index={0} align="center">
                        <strong>合计</strong>
                      </Table.Summary.Cell>
                      {pivotModel.orderedStyles.map((st, idx) => (
                        <Table.Summary.Cell key={st} index={idx + 1} align="center">
                          <strong className="wb-num">{intText(pivotModel.colTotals[st])}</strong>
                        </Table.Summary.Cell>
                      ))}
                      <Table.Summary.Cell index={pivotModel.orderedStyles.length + 1} align="center">
                        <strong className="wb-num" style={{ color: ACCENT }}>
                          {intText(pivotModel.grandTotal)}
                        </strong>
                      </Table.Summary.Cell>
                    </Table.Summary.Row>
                  </Table.Summary>
                ) : null
              }
            />
          </div>
        </section>

        <section className="rs-section" aria-label="广告表现">
          <div className="rs-section-head">
            <h2 className="rs-section-title">广告表现</h2>
            <span className="rs-section-hint">窗口累计广告投入与父 SKU 归因产出</span>
          </div>
          <AppleKpiRow items={adMetrics} columns={6} loading={loading && !adProducts} />
        </section>

        <section className="rs-card" aria-label="产品归因销售排行">
          <div className="rs-card-header">
            <div>
              <h3 className="rs-card-title">产品归因销售排行（Top {topAdBars.length || 15}）</h3>
              <p className="rs-card-subtitle">按窗口归因销售额降序排列，已自动隐藏 0 归因款号；点击款号可直达产品详情</p>
            </div>
          </div>
          <div className="rs-card-body">
            {topAdBars.length > 0 ? (
              <div className="rs-rank-grid">
                {topAdBars.map((p, idx) => {
                  const pct = Math.max(4, Number(((numVal(p.sales) / maxAdSales) * 100).toFixed(1)));
                  const roasTone =
                    p.roas >= 4 ? 'is-good' : p.roas >= 2 ? 'is-mid' : p.roas > 0 ? 'is-low' : 'is-flat';
                  return (
                    <div key={p.style} className="rs-rank-item">
                      <div className="rs-rank-top">
                        <div className="rs-rank-left">
                          <span className={`rs-rank-index${idx < 3 ? ' is-top' : ''}`}>{idx + 1}</span>
                          <StyleThumb url={p.imageUrl} code={p.style} size={30} />
                          <div className="rs-rank-ident">
                            <SkuLinkTag sku={p.style} parentSku={p.style} />
                            <span className="rs-rank-sub">
                              广告费 {moneyText(p.spend, 0)} · {intText(p.orders)} 单
                            </span>
                          </div>
                        </div>
                        <div className="rs-rank-right">
                          <strong className="rs-rank-sales wb-num">{moneyText(p.sales, 0)}</strong>
                          <span className={`rs-roas-pill wb-num ${roasTone}`}>RoAS {ratioText(p.roas)}</span>
                        </div>
                      </div>
                      <div className="rs-rank-track">
                        <div className="rs-rank-fill" style={{ width: `${pct}%` }} />
                      </div>
                    </div>
                  );
                })}
              </div>
            ) : (
              <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="窗口内暂无产生归因销售的广告款号" />
            )}
          </div>
        </section>

        <section className="rs-card" aria-label="广告产品明细">
          <div className="rs-card-header">
            <div>
              <h3 className="rs-card-title">广告产品明细</h3>
              <p className="rs-card-subtitle">
                {adDetailDay ? `最新一天（${adDetailDay}）· 按广告费降序` : '按广告费降序，父 SKU 级聚合'}
              </p>
            </div>
            <div className="rs-segmented" role="tablist" aria-label="广告明细筛选">
              <button
                type="button"
                role="tab"
                aria-selected={adTableFilter === 'active'}
                className={`rs-segmented-btn${adTableFilter === 'active' ? ' is-active' : ''}`}
                onClick={() => setAdTableFilter('active')}
              >
                有投放数据 ({adDetailActiveCount})
              </button>
              <button
                type="button"
                role="tab"
                aria-selected={adTableFilter === 'all'}
                className={`rs-segmented-btn${adTableFilter === 'all' ? ' is-active' : ''}`}
                onClick={() => setAdTableFilter('all')}
              >
                全部款号 ({(adDetailSource?.products || []).length})
              </button>
            </div>
          </div>
          <div className="rs-table-body">
            <Table<AdProductRow>
              className="rs-apple-table"
              size="small"
              rowKey="style"
              columns={adColumns}
              dataSource={filteredAdDetailRows}
              loading={loading && !adProducts}
              pagination={{ pageSize: 20, showSizeChanger: false, size: 'small', hideOnSinglePage: true }}
              scroll={{ x: 1080 }}
              locale={{ emptyText: '没有广告产品明细' }}
            />
          </div>
        </section>
      </div>
    </ConfigProvider>
  );
};
