package com.ai.walmartads.supplychain;

import com.ai.walmartads.config.SupplyChainProperties;
import com.ai.walmartads.workspace.WorkspaceContext;
import com.ai.walmartads.workspace.WorkspaceOwnershipService;
import com.ai.walmartads.workspace.WorkspaceOwnershipService.Ownership;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class SupplyChainSyncService {

    private static final Logger log = LoggerFactory.getLogger(SupplyChainSyncService.class);
    /**
     * 定时同步的「新鲜度」阈值：数据超过这个时长没有成功同步过，就认为错过了本轮定时同步。
     * 浏览器凭证每次送达时都会检查一次，一旦过期就立刻补跑 —— 解决「08:00 电脑没开机，
     * cron 空转过去」导致物流/生产数据整天不更新的问题。
     */
    private static final Duration STALE_AFTER = Duration.ofHours(20);
    private static final int MAX_UNRESOLVED_AUDIT_CASES_PER_RUN = 100;

    private final SupplyChainProperties properties;
    private final SupplyChainClient client;
    private final SupplyChainRowMapper mapper;
    private final SupplyChainStore store;
    private final WorkspaceOwnershipService ownership;
    private final ApplicationEventPublisher events;
    private final Set<Long> runningWorkspaces = ConcurrentHashMap.newKeySet();

    public SupplyChainSyncService(
            SupplyChainProperties properties,
            SupplyChainClient client,
            SupplyChainRowMapper mapper,
            SupplyChainStore store,
            WorkspaceOwnershipService ownership,
            ApplicationEventPublisher events
    ) {
        this.properties = properties;
        this.client = client;
        this.mapper = mapper;
        this.store = store;
        this.ownership = ownership;
        this.events = events;
    }

    /** 数据是否已过期：从未成功同步，或距上次成功同步已超过 {@link #STALE_AFTER}。 */
    public boolean stale() {
        LocalDateTime lastSuccess = store.lastSuccessAt();
        return lastSuccess == null || lastSuccess.isBefore(LocalDateTime.now().minus(STALE_AFTER));
    }

    public SyncSummary syncNow(String triggeredBy) {
        long workspaceId = WorkspaceContext.requireId();
        if (!runningWorkspaces.add(workspaceId)) {
            return new SyncSummary("RUNNING", 0, 0, 0, 0, 0, 0,
                    "已有供应链同步任务正在执行", LocalDateTime.now());
        }
        long started = System.currentTimeMillis();
        long runId = 0;
        OwnershipAudit audit = new OwnershipAudit();
        try {
            runId = store.startRun(triggeredBy);
            if (!client.configured()) {
                String message = properties.enabled()
                        ? "供应链同步未配置令牌或只读账号"
                        : "供应链同步尚未启用";
                long duration = System.currentTimeMillis() - started;
                store.finishRun(runId, "SKIPPED", 0, 0, 0, 0, 0, duration, message);
                log.info("{}，本次任务安全跳过", message);
                return new SyncSummary("SKIPPED", 0, 0, 0, 0, 0, duration, message, LocalDateTime.now());
            }

            List<Map<String, Object>> rawOrders = client.fetchOrders();
            List<Map<String, Object>> rawProduction = client.fetchProductionOrders();
            List<Map<String, Object>> deliverySheets = client.fetchDeliverySheets();
            List<Map<String, Object>> rawDeliveryDetails = client.fetchDeliveryDetails(deliverySheets);
            List<Map<String, Object>> rawLogistics = client.fetchLogisticsRegisters();
            if (rawOrders.isEmpty() && rawProduction.isEmpty()
                    && deliverySheets.isEmpty() && rawLogistics.isEmpty()) {
                throw new IllegalStateException("四类只读接口同时返回空数据，已拒绝覆盖上一版快照");
            }
            if (!deliverySheets.isEmpty() && rawDeliveryDetails.isEmpty()) {
                throw new IllegalStateException("发货单存在但 SKU 明细为空，已拒绝覆盖上一版快照");
            }
            var scope = ownership.supplyScope();
            List<SupplyChainDeliveryDetail> mappedDeliveries = mapper.deliveries(rawDeliveryDetails);
            if (!rawDeliveryDetails.isEmpty() && mappedDeliveries.isEmpty()) {
                throw new IllegalStateException("发货单明细未解析出任何 SKU，已拒绝覆盖上一版快照");
            }
            List<SupplyChainDeliveryDetail> deliveries = mappedDeliveries.stream()
                    .filter(row -> audit.keep(scope.sku(row.styleNo(), row.sku()), "SUPPLY_CHAIN_DELIVERY",
                            row.sourceKey(), row.styleNo(), row.sku()))
                    .toList();
            List<SupplyChainOrder> mappedOrders = mapper.orders(rawOrders);
            List<SupplyChainOrder> orders = mappedOrders.stream()
                    .filter(row -> audit.keep(scope.sku(row.styleNo()), "SUPPLY_CHAIN_ORDER", row.sourceKey(), row.styleNo()))
                    .toList();
            List<SupplyChainProductionOrder> mappedProduction = mapper.productionOrders(rawProduction, deliveries);
            List<SupplyChainProductionOrder> production = mappedProduction.stream()
                    .filter(row -> audit.keep(scope.sku(row.styleNo(), row.sku()), "SUPPLY_CHAIN_PRODUCTION",
                            row.sourceKey(), row.styleNo(), row.sku()))
                    .toList();
            List<SupplyChainLogisticsRegister> mappedLogistics = mapper.logisticsRegisters(rawLogistics);
            List<SupplyChainLogisticsRegister> logistics = mappedLogistics.stream()
                    .filter(row -> audit.keep(scope.account(row.accountNumber()), "SUPPLY_CHAIN_LOGISTICS",
                            row.sourceKey(), row.accountNumber()))
                    .toList();
            if (!rawOrders.isEmpty() && mappedOrders.isEmpty()) {
                throw new IllegalStateException("生产订单未解析出有效记录，已拒绝覆盖上一版快照");
            }
            if (!rawProduction.isEmpty() && mappedProduction.isEmpty()) {
                throw new IllegalStateException("生产中订单未解析出任何 SKU，已拒绝覆盖上一版快照");
            }
            if (!rawLogistics.isEmpty() && mappedLogistics.isEmpty()) {
                throw new IllegalStateException("物流信息登记未解析出有效记录，已拒绝覆盖上一版快照");
            }
            if (orders.isEmpty() && production.isEmpty() && deliveries.isEmpty() && logistics.isEmpty()
                    && (audit.otherWorkspace > 0 || audit.unresolved > 0)) {
                throw new IllegalStateException("本轮供应链数据全被归属规则过滤，已保留上一版快照");
            }
            LocalDateTime snapshotAt = LocalDateTime.now();
            store.replaceSnapshot(orders, production, deliveries, logistics, snapshotAt);
            events.publishEvent(new SupplyChainSyncedEvent(logistics.size()));
            long duration = System.currentTimeMillis() - started;
            store.finishRun(runId, "SUCCESS", orders.size(), production.size(), deliverySheets.size(),
                    deliveries.size(), logistics.size(), duration, null, audit.otherWorkspace, audit.unresolved);
            log.info("供应链同步完成：订单={}，生产SKU={}，发货单={}，发货SKU={}，物流={}，其他店铺已过滤={}，待归属已过滤={}，耗时={}ms",
                    orders.size(), production.size(), deliverySheets.size(), deliveries.size(), logistics.size(),
                    audit.otherWorkspace, audit.unresolved, duration);
            return new SyncSummary("SUCCESS", orders.size(), production.size(), deliverySheets.size(),
                    deliveries.size(), logistics.size(), duration, null, snapshotAt);
        } catch (Exception exception) {
            long duration = System.currentTimeMillis() - started;
            String message = truncate(rootMessage(exception));
            if (runId > 0) {
                store.finishRun(runId, "FAILED", 0, 0, 0, 0, 0, duration, message, audit.otherWorkspace, audit.unresolved);
            }
            log.error("供应链四类数据同步失败：{}", message);
            return new SyncSummary("FAILED", 0, 0, 0, 0, 0, duration, message, LocalDateTime.now());
        } finally {
            runningWorkspaces.remove(workspaceId);
        }
    }

    public int recoverAbandonedRuns() {
        return store.recoverAbandonedRuns();
    }

    private final class OwnershipAudit {
        private int otherWorkspace;
        private int unresolved;
        private final Set<String> sampled = new HashSet<>();

        private boolean keep(Ownership decision, String source, String sourceKey, String... identifiers) {
            if (decision == Ownership.CURRENT) return true;
            if (decision == Ownership.OTHER_WORKSPACE) {
                otherWorkspace++;
                return false;
            }
            unresolved++;
            // Count every excluded row, but cap retained per-run samples if the upstream scope breaks.
            if (sampled.size() < MAX_UNRESOLVED_AUDIT_CASES_PER_RUN) {
                String identity = sourceKey == null || sourceKey.isBlank() ? Arrays.toString(identifiers) : sourceKey.trim();
                if (sampled.add(source + "\n" + identity)) {
                    ownership.auditUnresolved(source, sourceKey, identifiers);
                }
            }
            return false;
        }
    }

    public Map<String, Object> status() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("enabled", properties.enabled());
        result.put("configured", client.configured());
        result.put("running", runningWorkspaces.contains(WorkspaceContext.requireId()));
        result.put("cron", properties.resolvedCron());
        result.put("zone", properties.resolvedZone());
        result.put("activeSource", store.hasSuccessfulSnapshot() ? "SUPPLY_CHAIN" : "NONE");
        result.put("lastSuccessAt", store.lastSuccessAt());
        result.put("stale", stale());
        result.put("latestRun", store.latestRun());
        return result;
    }

    private static String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
    }

    private static String truncate(String message) {
        return message != null && message.length() > 2000 ? message.substring(0, 2000) : message;
    }

    public record SyncSummary(
            String status,
            int orderCount,
            int productionCount,
            int deliverySheetCount,
            int deliveryDetailCount,
            int logisticsCount,
            long durationMs,
            String message,
            LocalDateTime finishedAt
    ) {
    }
}
