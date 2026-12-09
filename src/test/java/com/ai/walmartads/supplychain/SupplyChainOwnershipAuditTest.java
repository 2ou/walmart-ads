package com.ai.walmartads.supplychain;

import com.ai.walmartads.config.SupplyChainProperties;
import com.ai.walmartads.workspace.WorkspaceContext;
import com.ai.walmartads.workspace.WorkspaceOwnershipService;
import com.ai.walmartads.workspace.WorkspacePrincipal;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SupplyChainOwnershipAuditTest {
    private SupplyChainClient client;
    private SupplyChainStore store;
    private WorkspaceOwnershipService ownership;
    private SupplyChainSyncService service;

    @BeforeEach
    void setUp() {
        WorkspaceContext.set(new WorkspacePrincipal(1, "PINKSIR", "ACTIVE", "1", "PINKSIR", "PNK", true, 1));
        client = mock(SupplyChainClient.class);
        when(client.configured()).thenReturn(true);
        store = mock(SupplyChainStore.class);
        when(store.startRun("TEST")).thenReturn(10L);
        ownership = mock(WorkspaceOwnershipService.class);
        when(ownership.supplyScope()).thenReturn(new WorkspaceOwnershipService.OwnershipScope(
                List.of("PNK"), List.of("ABC"), Set.of("PINKSIR"), Set.of("OTHERSTORE")));
        service = new SupplyChainSyncService(mock(SupplyChainProperties.class), client,
                new SupplyChainRowMapper(new ObjectMapper()), store, ownership, mock(ApplicationEventPublisher.class));
    }

    @AfterEach
    void tearDown() {
        WorkspaceContext.clear();
    }

    @Test
    void countsAllFilteredRowsButRetainsLimitedUnresolvedMetadata() {
        List<Map<String, Object>> records = new ArrayList<>();
        records.add(Map.of("id", "mine", "accountNumber", "PINKSIR"));
        records.add(Map.of("id", "other", "accountNumber", "OTHERSTORE"));
        for (int i = 0; i < 109; i++) records.add(Map.of("id", "unknown-" + i));
        when(client.fetchLogisticsRegisters()).thenReturn(records);

        assertThat(service.syncNow("TEST").logisticsCount()).isEqualTo(1);
        verify(ownership, times(100)).auditUnresolved(eq("SUPPLY_CHAIN_LOGISTICS"), anyString(), isNull());
        verify(store).finishRun(eq(10L), eq("SUCCESS"), eq(0), eq(0), eq(0), eq(0),
                eq(1), anyLong(), isNull(), eq(1), eq(109));
    }

    @Test
    void rejectsAnEntireSnapshotOfOtherWorkspacesWithoutWritingAnAuditPayload() {
        when(client.fetchLogisticsRegisters()).thenReturn(List.of(Map.of("id", "other", "accountNumber", "OTHERSTORE")));

        assertThat(service.syncNow("TEST").message()).contains("全被归属规则过滤");
        verify(store, never()).replaceSnapshot(anyList(), anyList(), anyList(), anyList(), any());
        verify(ownership, never()).auditUnresolved(anyString(), anyString(), any(String[].class));
        verify(store).finishRun(eq(10L), eq("FAILED"), eq(0), eq(0), eq(0), eq(0),
                eq(0), anyLong(), contains("保留"), eq(1), eq(0));
    }
}
