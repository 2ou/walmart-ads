package com.ai.walmartads.inventory.application;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import static org.assertj.core.api.Assertions.assertThat;

class RetireSelectionCenterMigrationTest {
    @Test
    void removesSelectionTablesAndOnlyInactiveConnectorRowsWithCurrentMcpReplacement() {
        var dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:retire_selection;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
                create table wm_ads_shipment_record (
                    id bigint primary key, workspace_id bigint not null,
                    source_type varchar(32) not null, current_version boolean not null
                )
                """);
        jdbc.update("""
                insert into wm_ads_shipment_record values
                    (1, 7, 'PROJECT_CONNECTOR', false),
                    (2, 7, 'PROJECT_CONNECTOR', true),
                    (3, 7, 'LINGXING_MCP', true),
                    (4, 7, 'LINGXING_MCP', false),
                    (5, 7, 'FILE_UPLOAD', false),
                    (6, 8, 'PROJECT_CONNECTOR', false),
                    (7, 8, 'PROJECT_CONNECTOR', true),
                    (8, 9, 'LINGXING_MCP', false),
                    (9, 9, 'PROJECT_CONNECTOR', false)
                """);
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V89__selection_center.sql"),
                new ClassPathResource("db/migration/V95__retire_selection_center_and_wfs_connector_backup.sql"))
                .execute(dataSource);

        assertThat(jdbc.queryForList("select id from wm_ads_shipment_record order by id", Long.class))
                .containsExactly(2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L);
        assertThat(jdbc.queryForObject("""
                select count(*) from information_schema.tables
                 where table_schema = 'public' and table_name like 'wm_selection%'
                """, Integer.class)).isZero();
    }
}
