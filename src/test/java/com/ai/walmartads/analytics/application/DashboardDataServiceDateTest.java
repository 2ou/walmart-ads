package com.ai.walmartads.analytics.application;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DashboardDataServiceDateTest {

    @Test
    void bootstrapReportsTheLatestActiveOrderDateAndDoesNotUseAdvertisingAsAFallback() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var salesDate = LocalDate.of(2026, 12, 3);
        when(jdbc.queryForMap(anyString(), any(SqlParameterSource.class)))
                .thenReturn(Map.of("latest_date", LocalDate.of(2026, 12, 6)));
        when(jdbc.queryForObject(contains("file.active = true"), any(SqlParameterSource.class), eq(LocalDate.class)))
                .thenReturn(salesDate, (LocalDate) null);
        var service = new DashboardDataService(jdbc);

        var available = service.bootstrap().meta();
        assertThat(available.hasSalesData()).isTrue();
        assertThat(available.orderLatestDate()).isEqualTo(salesDate);

        var empty = service.bootstrap().meta();
        assertThat(empty.hasSalesData()).isFalse();
        assertThat(empty.orderLatestDate()).isNull();
    }

    @Test
    void usesTheLastDateCoveredByOrdersAdsAndTheUsBusinessCalendar() {
        LocalDate result = DashboardDataService.comparableLatestDate(
                LocalDate.of(2026, 9, 29),
                LocalDate.of(2026, 9, 30),
                LocalDate.of(2026, 9, 29)
        );

        assertThat(result).isEqualTo(LocalDate.of(2026, 9, 29));
    }

    @Test
    void holdsTheDashboardBackWhenAdvertisingDataIsBehindOrders() {
        LocalDate result = DashboardDataService.comparableLatestDate(
                LocalDate.of(2026, 9, 30),
                LocalDate.of(2026, 9, 28),
                LocalDate.of(2026, 9, 30)
        );

        assertThat(result).isEqualTo(LocalDate.of(2026, 9, 28));
    }

    @Test
    void ignoresAMissingSourceDateInsteadOfDroppingTheDashboardDate() {
        LocalDate result = DashboardDataService.comparableLatestDate(
                LocalDate.of(2026, 9, 29),
                null,
                LocalDate.of(2026, 9, 29)
        );

        assertThat(result).isEqualTo(LocalDate.of(2026, 9, 29));
    }
}
