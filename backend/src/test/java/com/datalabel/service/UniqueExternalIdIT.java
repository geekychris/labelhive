package com.datalabel.service;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V11 against a real Postgres (Testcontainers; skipped without Docker, runs in CI): the unique index on
 * (job_id, external_id), and that duplicates which already exist do not break the migration.
 */
@EnabledIf(value = "com.datalabel.service.UniqueExternalIdIT#dockerAvailable", disabledReason = "needs Docker")
class UniqueExternalIdIT {
    static boolean dockerAvailable() { return DockerClientFactory.instance().isDockerAvailable(); }

    @Test void migrationDeduplicatesThenEnforcesUniqueness() throws Exception {
        try (PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine")) {
            pg.start();
            Flyway before = Flyway.configure().dataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword())
                    .target("10").load();
            before.migrate();
            try (Connection c = DriverManager.getConnection(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
                 Statement s = c.createStatement()) {
                for (long id : new long[]{1, 2}) s.execute("INSERT INTO job (id, name, template_type, template_config, gold_cadence, tasks_per_page,"
                        + " end_of_work_message, min_judgments, max_judgments, trust_floor, promote_agreement_min, auto_promote_to_gold, status)"
                        + " VALUES (" + id + ",'j','FREE_TEXT','{}',3,1,'COME_BACK_LATER',1,1,0.7,0.9,false,'ACTIVE')");
                // job 1 already holds two units with the same external id (what a retried upload used to create)
                for (String ins : new String[]{"(1,'dup')", "(1,'dup')", "(1,'dup')", "(1,NULL)", "(1,NULL)", "(2,'dup')"})
                    s.execute("INSERT INTO unit (job_id, external_id, payload, source, status, judgment_count, judgments_needed, is_exemplar)"
                            + " VALUES " + ins.replace(")", ",'{}','UPLOADED','OPEN',0,1,false)"));
            }

            Flyway.configure().dataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword()).load().migrate();

            try (Connection c = DriverManager.getConnection(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
                 Statement s = c.createStatement()) {
                var rs = s.executeQuery("SELECT count(DISTINCT external_id), count(external_id) FROM unit WHERE job_id = 1");
                rs.next();
                assertThat(rs.getInt(1)).isEqualTo(3);           // all three kept, two renamed
                assertThat(rs.getInt(2)).isEqualTo(3);
                rs = s.executeQuery("SELECT count(*) FROM unit WHERE external_id = 'dup'");
                rs.next();
                assertThat(rs.getInt(1)).isEqualTo(2);           // the oldest of job 1 and the one in job 2
                s.execute("INSERT INTO unit (job_id, external_id, payload, source, status, judgment_count, judgments_needed, is_exemplar)"
                        + " VALUES (1,NULL,'{}','UPLOADED','OPEN',0,1,false)");       // nulls may repeat
                assertThatThrownBy(() -> s.execute("INSERT INTO unit (job_id, external_id, payload, source, status, judgment_count,"
                        + " judgments_needed, is_exemplar) VALUES (1,'dup','{}','UPLOADED','OPEN',0,1,false)"))
                        .isInstanceOf(SQLException.class).hasMessageContaining("uq_unit_job_external_id");
                rs = s.executeQuery("SELECT scope FROM api_token");
                assertThat(rs.next()).isFalse();
            }
        }
    }
}
