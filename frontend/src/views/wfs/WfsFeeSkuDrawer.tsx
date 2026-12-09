import React, { useEffect, useMemo, useState } from 'react';
import {
  Drawer,
  Empty,
  Input,
  InputNumber,
  Select,
  Spin,
  Table,
  Tag,
} from 'antd';
import type { TableProps } from 'antd';
import {
  CheckCircleOutlined,
  CopyOutlined,
  ExportOutlined,
  FileTextOutlined,
  SafetyCertificateOutlined,
  SaveOutlined,
  WarningOutlined,
} from '@ant-design/icons';
import { HeroButton, HeroTooltip, SkuLinkTag } from '../../components';
import { workbenchBridge } from '../../bridge/workbenchBridge';
import {
  ACTION_STATUS_OPTIONS,
  BUCKET_VISUALS,
  TIER1_CUTOFF_G,
  feeSourceLabel,
  fmtDec,
  fmtInt,
  fmtUsd,
  predictApparelFeeByGrams,
} from './wfsFeeDiagnosisTypes';
import type {
  ActionRecord,
  ActionStatus,
  SettlementHistoryRow,
  SkuDiagnosisRow,
  SkuHistoryResponse,
  StorageHistoryRow,
} from './wfsFeeDiagnosisTypes';

interface WfsFeeSkuDrawerProps {
  row: SkuDiagnosisRow | null;
  windowDays: number;
  fxRate: number;
  onClose: () => void;
  onSaved: (record: ActionRecord) => void;
}

const STORAGE_COLS: TableProps<StorageHistoryRow>['columns'] = [
  {
    title: '报表周期',
    key: 'period',
    width: 175,
    render: (_, r) => (
      <span className="wfd-mono wfd-text-xs">
        {r.periodStart || '—'} ~ {r.periodEnd || '—'}
      </span>
    ),
  },
  {
    title: '实测重 (lb)',
    dataIndex: 'weightLb',
    width: 96,
    align: 'right',
    render: (v: number | null) => (
      <span className="wfd-mono wfd-fw-600">{fmtDec(v, 2)}</span>
    ),
  },
  {
    title: '尺寸 L×W×H (in)',
    key: 'dim',
    width: 145,
    render: (_, r) => (
      <span className="wfd-mono wfd-text-xs wfd-muted">
        {r.lengthIn != null && r.widthIn != null && r.heightIn != null
          ? `${r.lengthIn.toFixed(1)}×${r.widthIn.toFixed(1)}×${r.heightIn.toFixed(1)}`
          : '—'}
      </span>
    ),
  },
  {
    title: '体积重',
    dataIndex: 'dimWt139',
    width: 78,
    align: 'right',
    render: (v: number | null) => <span className="wfd-mono">{fmtDec(v, 2)}</span>,
  },
  {
    title: '日仓储/件',
    dataIndex: 'stdDailyFee',
    width: 88,
    align: 'right',
    render: (v: number | null) =>
      v != null ? <span className="wfd-mono wfd-text-xs">${v.toFixed(4)}</span> : '—',
  },
];

const SETTLE_COLS: TableProps<SettlementHistoryRow>['columns'] = [
  {
    title: '结算周期',
    key: 'period',
    width: 175,
    render: (_, r) => (
      <span className="wfd-mono wfd-text-xs">
        {r.periodStart || '—'} ~ {r.periodEnd || '—'}
      </span>
    ),
  },
  {
    title: '件数',
    dataIndex: 'totalQty',
    width: 66,
    align: 'right',
    render: (v: number) => <span className="wfd-mono">{fmtInt(v)}</span>,
  },
  {
    title: '均价/件',
    dataIndex: 'avgUnitFee',
    width: 86,
    align: 'right',
    render: (v: number | null) => (
      <span className="wfd-mono wfd-fw-600">{fmtUsd(v)}</span>
    ),
  },
  {
    title: '区间',
    key: 'range',
    width: 120,
    align: 'right',
    render: (_, r) => (
      <span className="wfd-mono wfd-text-xs wfd-muted">
        {fmtUsd(r.minUnitFee)}–{fmtUsd(r.maxUnitFee)}
      </span>
    ),
  },
  {
    title: '附加费',
    dataIndex: 'hasUnder10',
    width: 82,
    align: 'center',
    render: (u10: boolean) =>
      u10 ? <Tag color="purple">Under$10</Tag> : <span className="wfd-muted">—</span>,
  },
];

export const WfsFeeSkuDrawer: React.FC<WfsFeeSkuDrawerProps> = ({
  row,
  windowDays,
  fxRate,
  onClose,
  onSaved,
}) => {
  const [status, setStatus] = useState<ActionStatus>('PENDING');
  const [caseId, setCaseId] = useState('');
  const [actualWeightG, setActualWeightG] = useState<number | null>(null);
  const [reimbursedUsd, setReimbursedUsd] = useState<number | null>(null);
  const [note, setNote] = useState('');
  const [saving, setSaving] = useState(false);

  const [history, setHistory] = useState<SkuHistoryResponse | null>(null);
  const [historyLoading, setHistoryLoading] = useState(false);
  const [copiedCase, setCopiedCase] = useState(false);

  useEffect(() => {
    if (!row) {
      setHistory(null);
      return;
    }
    setStatus(row.actionStatus);
    setCaseId(row.caseId || '');
    setActualWeightG(row.actualWeightG);
    setReimbursedUsd(row.reimbursedUsd);
    setNote(row.note || '');
    setCopiedCase(false);

    let cancelled = false;
    setHistoryLoading(true);
    workbenchBridge
      .apiFetch<SkuHistoryResponse>(
        `/api/wfs/fee-diagnosis/sku/history?sku=${encodeURIComponent(row.sku)}`,
      )
      .then((res) => {
        if (!cancelled) setHistory(res);
      })
      .catch(() => {
        if (!cancelled) setHistory(null);
      })
      .finally(() => {
        if (!cancelled) setHistoryLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [row?.sku]);

  const visual = row ? BUCKET_VISUALS[row.bucket] : null;
  const isLucky = row?.bucket === 'LUCKY_LOW_TIER';

  const simResult = useMemo(() => {
    if (actualWeightG === null || actualWeightG <= 0) return null;
    return predictApparelFeeByGrams(actualWeightG);
  }, [actualWeightG]);

  const weightSpikeHint = useMemo(() => {
    if (!history || history.storageHistory.length < 2) return null;
    const latest = history.storageHistory[0];
    if (!latest?.weightLb) return null;
    const prior = history.storageHistory
      .slice(1)
      .find((h) => h.weightLb && h.weightLb > 0.2 && latest.weightLb! >= h.weightLb * 1.45);
    if (!prior) return null;
    return {
      fromDate: prior.periodEnd || prior.periodStart || '历史',
      fromWt: prior.weightLb!,
      toDate: latest.periodEnd || latest.periodStart || '最新',
      toWt: latest.weightLb,
    };
  }, [history]);

  const copyText = async (text: string, label: string, markCase = false) => {
    try {
      await navigator.clipboard.writeText(text);
      workbenchBridge.showToast(`已复制${label}`);
      if (markCase) {
        setCopiedCase(true);
        setTimeout(() => setCopiedCase(false), 2400);
      }
    } catch {
      workbenchBridge.showToast('复制失败，请手动选中复制');
    }
  };

  const handleSave = async () => {
    if (!row) return;
    setSaving(true);
    try {
      const saved = await workbenchBridge.apiFetch<ActionRecord>('/api/wfs/fee-diagnosis/action', {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          sku: row.sku,
          parentSku: row.parentSku,
          actionStatus: status,
          caseId: caseId.trim() || null,
          actualWeightG,
          reimbursedUsd,
          note: note.trim() || null,
        }),
      });
      workbenchBridge.showToast('处置记录已保存');
      onSaved(saved);
    } catch (err) {
      workbenchBridge.showToast(err instanceof Error ? err.message : '保存失败');
    } finally {
      setSaving(false);
    }
  };

  const handleOpenOperationLog = () => {
    if (!row) return;
    const beforeFee = fmtUsd(row.chargedFee ?? row.effectiveBaseFee);
    const targetFee = fmtUsd(row.targetFee);
    workbenchBridge.openOperationDialog('SKU', row.sku, {
      title: `WFS 配送费处置 · ${row.sku}`,
      beforeValue: `配送费 ${beforeFee} | 实测 ${fmtDec(row.weightLb, 2)} lb (${fmtDec(row.dimWt139, 2)} lb 体积重)`,
      afterValue: `目标 ${targetFee} | 状态 ${ACTION_STATUS_OPTIONS.find((o) => o.value === status)?.short || status}${caseId ? ` | Case ${caseId}` : ''}`,
      note: [row.diagnosticReason, note].filter(Boolean).join('\n'),
    });
  };

  // Horizontal scale gauge normalized against max(2.2, weightLb, dimWt139)
  const gaugeMaxLb = row
    ? Math.max(2.2, (row.weightLb || 0) * 1.12, (row.dimWt139 || 0) * 1.12, (row.peerSizeMedianWtLb || 0) * 1.2)
    : 2.2;
  const pctOf = (lb: number | null | undefined) =>
    lb != null && lb >= 0 ? Math.min(100, Math.max(0, (lb / gaugeMaxLb) * 100)) : 0;

  return (
    <Drawer
      open={Boolean(row)}
      onClose={onClose}
      width={620}
      rootClassName="wb-detail-drawer wfd-inspector-drawer"
      title={null}
      closable={false}
      destroyOnClose={false}
      styles={{
        mask: { backdropFilter: 'blur(6px)', backgroundColor: 'rgba(15, 23, 42, 0.22)' },
        body: { padding: 0, background: '#f5f5f7' },
      }}
    >
      {row && visual ? (
        <div className="wfd-drawer-shell">
          {/* Frosted sticky top bar */}
          <header className="wfd-drawer-topbar">
            <div className="wfd-drawer-topbar-left">
              <span
                className="wfd-bucket-pill"
                style={{ color: visual.text, background: visual.bg, borderColor: visual.border }}
              >
                <i className="wfd-dot" style={{ background: visual.dot }} />
                {visual.label}
              </span>
              {row.retireRelistCandidate ? (
                <span className="wfd-mini-flag is-danger">可淘汰 / 重上候选</span>
              ) : null}
              {row.sizeInversionFlag ? (
                <HeroTooltip content={row.sizeInversionDetail || '小码反比大码贵'}>
                  <span className="wfd-mini-flag is-warn">尺码倒挂</span>
                </HeroTooltip>
              ) : null}
            </div>
            <HeroButton
              size="sm"
              radius="full"
              variant="flat"
              className="wfd-close-btn"
              onPress={onClose}
              aria-label="关闭 SKU 诊断详情"
            >
              完成
            </HeroButton>
          </header>

          <div className="wfd-drawer-scroll">
            {/* Identity Card */}
            <section className="wfd-sheet-card wfd-identity-card">
              {row.imageUrl ? (
                <img
                  src={row.imageUrl}
                  alt={row.sku}
                  className="wfd-drawer-thumb"
                  width={68}
                  height={68}
                />
              ) : (
                <div className="wfd-drawer-thumb is-fallback">{row.parentSku.slice(-4)}</div>
              )}
              <div className="wfd-identity-body">
                <div className="wfd-identity-sku-row">
                  <h3 className="wfd-identity-sku wfd-mono">{row.sku}</h3>
                  <HeroTooltip content="复制 SKU">
                    <HeroButton
                      isIconOnly
                      size="sm"
                      variant="light"
                      radius="full"
                      className="wfd-icon-btn"
                      onPress={() => void copyText(row.sku, 'SKU')}
                      aria-label="复制 SKU"
                    >
                      <CopyOutlined />
                    </HeroButton>
                  </HeroTooltip>
                </div>
                <div className="wfd-identity-meta">
                  <SkuLinkTag sku={row.parentSku} parentSku={row.parentSku} matched />
                  <span>{row.color}</span>
                  <span className="wfd-sep">·</span>
                  <span>{row.size} 码</span>
                  <span className="wfd-sep">·</span>
                  <span className="wfd-mono">售价 {fmtUsd(row.effectivePrice)}</span>
                  {row.replenishmentMode === 'CLEARANCE' ? (
                    <span className="wfd-mini-flag is-neutral">清算款</span>
                  ) : null}
                </div>
                <div className="wfd-identity-ids">
                  {row.itemId ? (
                    <button
                      type="button"
                      className="wfd-id-chip"
                      onClick={() => void copyText(row.itemId!, 'Item ID')}
                    >
                      Item {row.itemId} <CopyOutlined />
                    </button>
                  ) : null}
                  {row.gtin ? (
                    <button
                      type="button"
                      className="wfd-id-chip"
                      onClick={() => void copyText(row.gtin!, 'GTIN')}
                    >
                      GTIN {row.gtin} <CopyOutlined />
                    </button>
                  ) : null}
                  {row.itemUrl ? (
                    <a
                      href={row.itemUrl}
                      target="_blank"
                      rel="noreferrer"
                      className="wfd-id-chip is-link"
                    >
                      Walmart 页面 <ExportOutlined />
                    </a>
                  ) : null}
                </div>
              </div>
            </section>

            {/* Lucky protection warning */}
            {isLucky ? (
              <div className="wfd-alert-strip is-green" role="note">
                <SafetyCertificateOutlined className="wfd-alert-icon" />
                <div>
                  <strong>反向误测保护锁已开启</strong>
                  <p>
                    该 SKU 享 $3.95 低档运费，{windowDays} 天已反省约{' '}
                    <b>{fmtUsd(row.protectedWindowUsd)}</b>（在库 {fmtInt(row.wfsAvail)} 件反省{' '}
                    <b>{fmtUsd(row.protectedInvUsd)}</b>）。请勿发起重测、不要轻易改包装换标重上！
                  </p>
                </div>
              </div>
            ) : null}

            {/* Weight spike evidence alert */}
            {weightSpikeHint && !isLucky ? (
              <div className="wfd-alert-strip is-red" role="note">
                <WarningOutlined className="wfd-alert-icon" />
                <div>
                  <strong>检测到历史实测重量突增（强申诉证据）</strong>
                  <p>
                    曾于 <span className="wfd-mono">{weightSpikeHint.fromDate}</span> 实测{' '}
                    <b className="wfd-mono">{weightSpikeHint.fromWt.toFixed(2)} lb</b>，但在{' '}
                    <span className="wfd-mono">{weightSpikeHint.toDate}</span> 飙升至{' '}
                    <b className="wfd-mono">{weightSpikeHint.toWt.toFixed(2)} lb</b>（已自动写入下方英文 Case 模板）。
                  </p>
                </div>
              </div>
            ) : null}

            {/* Fee comparison & Savings Bento */}
            <section className="wfd-sheet-card">
              <div className="wfd-sheet-card-head">
                <h4>费用诊断与可省空间</h4>
                <span className="wfd-muted wfd-text-xs">来源：{feeSourceLabel(row.feeSource)}</span>
              </div>
              <div className="wfd-fee-compare-row">
                <div className="wfd-fee-box">
                  <span>当前实扣 / 基础档</span>
                  <strong className="wfd-mono">
                    {fmtUsd(row.chargedFee ?? row.effectiveBaseFee)}
                    {row.hasUnder10Surcharge ? (
                      <small className="wfd-fee-sub">（基础 {fmtUsd(row.effectiveBaseFee)} + $1）</small>
                    ) : null}
                  </strong>
                  <small className="wfd-muted">
                    占售价 {row.chargedFeeRatioPct != null ? `${row.chargedFeeRatioPct.toFixed(1)}%` : '—'}
                  </small>
                </div>
                <div className="wfd-fee-arrow" aria-hidden="true">→</div>
                <div className={`wfd-fee-box ${isLucky ? 'is-green' : row.savingPerUnitUsd > 0 ? 'is-blue' : ''}`}>
                  <span>{isLucky ? '同款正常基准' : '目标档位'}</span>
                  <strong className="wfd-mono">
                    {isLucky ? fmtUsd((row.effectiveBaseFee || 3.95) + row.protectedPerUnitUsd) : fmtUsd(row.targetFee)}
                  </strong>
                  <small>
                    {isLucky
                      ? `每单反省 ${fmtUsd(row.protectedPerUnitUsd)}`
                      : row.savingPerUnitUsd > 0
                        ? `每单可省 ${fmtUsd(row.savingPerUnitUsd)}（≈¥${(row.savingPerUnitUsd * fxRate).toFixed(1)}）`
                        : '已处合理档位'}
                  </small>
                </div>
              </div>

              <div className="wfd-mini-metrics">
                <div>
                  <span>{windowDays} 天销量</span>
                  <b className="wfd-mono">{fmtInt(row.soldWindow)} 件</b>
                </div>
                <div>
                  <span>WFS 在库</span>
                  <b className="wfd-mono">{fmtInt(row.wfsAvail)} 件</b>
                </div>
                <div>
                  <span>评论 / 评分</span>
                  <b className="wfd-mono">
                    {fmtInt(row.reviewCount)} 条{row.averageRating ? ` · ${row.averageRating.toFixed(1)}★` : ''}
                  </b>
                </div>
                <div>
                  <span>{isLucky ? `${windowDays}d 反省` : `${windowDays}d 多扣`}</span>
                  <b className={`wfd-mono ${isLucky ? 'wfd-c-green' : row.overpayWindowUsd > 0 ? 'wfd-c-red' : ''}`}>
                    {fmtUsd(isLucky ? row.protectedWindowUsd : row.overpayWindowUsd)}
                  </b>
                </div>
                <div>
                  <span>{isLucky ? '在库反省' : '在库可省'}</span>
                  <b className={`wfd-mono ${isLucky ? 'wfd-c-green' : row.invSavingsUsd > 0 ? 'wfd-c-blue' : ''}`}>
                    {fmtUsd(isLucky ? row.protectedInvUsd : row.invSavingsUsd)}
                  </b>
                </div>
                <div>
                  <span>体积膨胀</span>
                  <b className={`wfd-mono ${row.storageVolumeMultiplier && row.storageVolumeMultiplier >= 1.8 ? 'wfd-c-orange' : ''}`}>
                    {row.storageVolumeMultiplier != null ? `${row.storageVolumeMultiplier.toFixed(2)}x` : '—'}
                  </b>
                </div>
              </div>

              <p className="wfd-reason-box">{row.diagnosticReason}</p>

              {/* Precision Weight Gauge */}
              {row.weightLb != null ? (
                <div className="wfd-gauge-wrap">
                  <div className="wfd-gauge-labels">
                    <span>
                      实测重 <b className="wfd-mono">{row.weightLb.toFixed(2)} lb</b> ({fmtDec(row.weightG, 0)}g)
                      {row.overCutoffGrams != null ? (
                        <em className="wfd-c-amber"> · 仅超 +{row.overCutoffGrams.toFixed(1)}g</em>
                      ) : null}
                    </span>
                    <span className="wfd-muted wfd-mono">
                      尺寸 {row.lengthIn != null ? `${row.lengthIn.toFixed(1)}×${row.widthIn?.toFixed(1)}×${row.heightIn?.toFixed(1)} in` : '—'}
                      {row.dimWt139 != null ? ` · 体积重 ${row.dimWt139.toFixed(2)} lb` : ''}
                    </span>
                  </div>
                  <div className="wfd-gauge-track" aria-hidden="true">
                    {/* 0.75 lb cutoff line */}
                    <span
                      className="wfd-gauge-mark is-t1"
                      style={{ left: `${pctOf(0.75)}%` }}
                      title="0.75 lb (340.2g) = $3.95 真实门槛"
                    />
                    {/* 1.75 lb cutoff line */}
                    {gaugeMaxLb >= 1.8 ? (
                      <span
                        className="wfd-gauge-mark is-t2"
                        style={{ left: `${pctOf(1.75)}%` }}
                        title="1.75 lb = $5.45 真实门槛"
                      />
                    ) : null}
                    {/* Dim weight ghost bar */}
                    {row.dimWt139 != null && row.dimWt139 > 0 ? (
                      <span
                        className="wfd-gauge-bar is-dim"
                        style={{ width: `${pctOf(row.dimWt139)}%` }}
                      />
                    ) : null}
                    {/* Actual weight solid bar */}
                    <span
                      className="wfd-gauge-bar is-wt"
                      style={{
                        width: `${pctOf(row.weightLb)}%`,
                        background: visual.bar,
                      }}
                    />
                    {/* Peer median pin */}
                    {row.peerSizeMedianWtLb != null ? (
                      <span
                        className="wfd-gauge-peer"
                        style={{ left: `${pctOf(row.peerSizeMedianWtLb)}%` }}
                      />
                    ) : null}
                  </div>
                  <div className="wfd-gauge-legend">
                    <span><i style={{ background: visual.bar }} /> 实测重</span>
                    <span><i className="is-dim" /> 体积重 (÷139)</span>
                    <span><i className="is-t1" /> 0.75 lb ($3.95 线)</span>
                    {row.peerSizeMedianWtLb != null ? (
                      <span><i className="is-peer" /> 同码中位 {row.peerSizeMedianWtLb.toFixed(2)} lb</span>
                    ) : null}
                  </div>
                </div>
              ) : null}
            </section>

            {/* Manual Action & Live Gram Scale Calculator */}
            <section className="wfd-sheet-card">
              <div className="wfd-sheet-card-head">
                <h4>人工处置与实称复核</h4>
                {row.actionUpdatedAt ? (
                  <span className="wfd-muted wfd-text-xs">
                    更新于 {row.actionUpdatedAt.replace('T', ' ').slice(0, 16)}
                    {row.updatedBy ? ` · ${row.updatedBy}` : ''}
                  </span>
                ) : (
                  <span className="wfd-muted wfd-text-xs">建议：{row.recommendedActionLabel}</span>
                )}
              </div>

              <div className="wfd-form-grid">
                <label className="wfd-field">
                  <span>处置状态</span>
                  <Select
                    value={status}
                    onChange={(v) => setStatus(v as ActionStatus)}
                    options={ACTION_STATUS_OPTIONS.map((o) => ({
                      value: o.value,
                      label: o.label,
                    }))}
                    style={{ width: '100%' }}
                  />
                </label>
                <label className="wfd-field">
                  <span>Walmart Case 号</span>
                  <Input
                    value={caseId}
                    onChange={(e) => setCaseId(e.target.value)}
                    placeholder="如 CASE-12345678"
                    maxLength={120}
                    allowClear
                  />
                </label>
                <label className="wfd-field">
                  <span>本地电子秤实称 (克 / g)</span>
                  <InputNumber
                    value={actualWeightG}
                    onChange={(v) => setActualWeightG(v === null ? null : Number(v))}
                    min={0}
                    max={20000}
                    step={1}
                    precision={1}
                    placeholder="含包装袋，340g 内享 $3.95"
                    addonAfter="g"
                    style={{ width: '100%' }}
                  />
                </label>
                <label className="wfd-field">
                  <span>已追回 / 申请赔付 (USD)</span>
                  <InputNumber
                    value={reimbursedUsd}
                    onChange={(v) => setReimbursedUsd(v === null ? null : Number(v))}
                    min={0}
                    max={100000}
                    step={1}
                    precision={2}
                    prefix="$"
                    placeholder="0.00"
                    style={{ width: '100%' }}
                  />
                </label>
                <label className="wfd-field is-full">
                  <span>处置备注</span>
                  <Input.TextArea
                    value={note}
                    onChange={(e) => setNote(e.target.value)}
                    rows={2}
                    maxLength={2000}
                    placeholder="记录包装袋克重、吊牌减重方案、Case 回复进度或淘汰重上原因…"
                  />
                </label>
              </div>

              {/* Real-time gram scale feedback */}
              {simResult ? (
                <div className={`wfd-sim-pill ${simResult.fitsTier1 ? 'is-ok' : 'is-over'}`}>
                  {simResult.fitsTier1 ? (
                    <>
                      <CheckCircleOutlined />
                      <span>
                        折合 <b>{simResult.wtLb.toFixed(3)} lb</b>（+0.25 耗材 = {simResult.billLb.toFixed(2)} lb），
                        低于 {TIER1_CUTOFF_G.toFixed(1)}g 门槛 <b>{Math.abs(simResult.deltaToTier1G).toFixed(1)}g</b> → 预估进 <b>$3.95 档</b>！
                      </span>
                    </>
                  ) : (
                    <>
                      <WarningOutlined />
                      <span>
                        折合 <b>{simResult.wtLb.toFixed(3)} lb</b>（+0.25 耗材 = {simResult.billLb.toFixed(2)} lb），
                        超 340.2g 门槛 <b>+{simResult.deltaToTier1G.toFixed(1)}g</b> → 预估 <b>${simResult.fee.toFixed(2)} 档</b>
                        {simResult.deltaToTier1G <= 25 ? '（换薄磨砂袋/去卡纸有望压进）' : ''}
                      </span>
                    </>
                  )}
                </div>
              ) : null}

              <div className="wfd-drawer-actions">
                <HeroButton
                  size="sm"
                  radius="full"
                  variant="flat"
                  startContent={<FileTextOutlined />}
                  onPress={handleOpenOperationLog}
                >
                  记入运营记录
                </HeroButton>
                <HeroButton
                  size="sm"
                  radius="full"
                  color="primary"
                  isLoading={saving}
                  startContent={!saving ? <SaveOutlined /> : undefined}
                  onPress={() => void handleSave()}
                  className="wfd-primary-pill"
                >
                  保存处置记录
                </HeroButton>
              </div>
            </section>

            {/* English Case Dispute Template (hide for lucky/normal unless user opens) */}
            {!isLucky && row.bucket !== 'NORMAL' && row.bucket !== 'MISSING_DATA' ? (
              <section className="wfd-sheet-card">
                <div className="wfd-sheet-card-head">
                  <h4>Seller Center 英文申诉 Case 模板</h4>
                  <HeroButton
                    size="sm"
                    radius="full"
                    variant="flat"
                    color={copiedCase ? 'success' : 'primary'}
                    startContent={copiedCase ? <CheckCircleOutlined /> : <CopyOutlined />}
                    isDisabled={!history?.caseTemplateEn}
                    onPress={() =>
                      history?.caseTemplateEn &&
                      void copyText(history.caseTemplateEn, '英文申诉模板', true)
                    }
                  >
                    {copiedCase ? '已复制' : '一键复制话术'}
                  </HeroButton>
                </div>
                {historyLoading ? (
                  <div className="wfd-center-pad"><Spin size="small" /></div>
                ) : history?.caseTemplateEn ? (
                  <pre className="wfd-case-pre">{history.caseTemplateEn}</pre>
                ) : (
                  <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无模板" />
                )}
              </section>
            ) : null}

            {/* Historical Storage Measurement Trail */}
            <section className="wfd-sheet-card">
              <div className="wfd-sheet-card-head">
                <h4>Storage 历史实测尺寸轨迹</h4>
                <span className="wfd-muted wfd-text-xs">
                  {history ? `共 ${history.storageHistory.length} 期` : ''}
                </span>
              </div>
              {historyLoading ? (
                <div className="wfd-center-pad"><Spin size="small" /></div>
              ) : history && history.storageHistory.length > 0 ? (
                <Table<StorageHistoryRow>
                  size="small"
                  rowKey={(r, i) => `${r.periodStart}-${r.periodEnd}-${i}`}
                  columns={STORAGE_COLS}
                  dataSource={history.storageHistory}
                  pagination={false}
                  scroll={{ x: 520 }}
                />
              ) : (
                <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无 Storage 历史实测记录" />
              )}
            </section>

            {/* Historical Settlement Billing Trail */}
            <section className="wfd-sheet-card">
              <div className="wfd-sheet-card-head">
                <h4>Settlement 历史配送费账单</h4>
                <span className="wfd-muted wfd-text-xs">
                  {history ? `共 ${history.settlementHistory.length} 期` : ''}
                </span>
              </div>
              {historyLoading ? (
                <div className="wfd-center-pad"><Spin size="small" /></div>
              ) : history && history.settlementHistory.length > 0 ? (
                <Table<SettlementHistoryRow>
                  size="small"
                  rowKey={(r, i) => `${r.periodStart}-${r.periodEnd}-${r.hasUnder10}-${i}`}
                  columns={SETTLE_COLS}
                  dataSource={history.settlementHistory}
                  pagination={false}
                  scroll={{ x: 480 }}
                />
              ) : (
                <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无 Settlement 扣费记录" />
              )}
            </section>
          </div>
        </div>
      ) : null}
    </Drawer>
  );
};
