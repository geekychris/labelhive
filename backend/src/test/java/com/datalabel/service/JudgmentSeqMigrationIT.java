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

/** V12 over V11 data (Testcontainers; skipped without Docker, runs in CI): seq backfill, job counter, unique index, legacy-insert trigger. */
@EnabledIf(value = "com.datalabel.service.JudgmentSeqMigrationIT#dockerAvailable", disabledReason = "needs Docker")
class JudgmentSeqMigrationIT {
    static boolean dockerAvailable() { return DockerClientFactory.instance().isDockerAvailable(); }

    @Test void backfillsSeqPerJobInIdOrderAndSetsTheCounter() throws Exception {
        try (PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine")) {
            pg.start();
            Flyway.configure().dataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword()).target("11").load().migrate();
            try (Connection c = DriverManager.getConnection(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
                 Statement s = c.createStatement()) {
                for (long id : new long[]{1, 2, 3}) s.execute("INSERT INTO job (id, name, template_type, template_config, gold_cadence, tasks_per_page,"
                        + " end_of_work_message, min_judgments, max_judgments, trust_floor, promote_agreement_min, auto_promote_to_gold, status)"
                        + " VALUES (" + id + ",'j','FREE_TEXT','{}',3,1,'COME_BACK_LATER',1,1,0.7,0.9,false,'ACTIVE')");
                for (long u : new long[]{1, 2, 3}) s.execute("INSERT INTO app_user (id, username, password_hash, role) VALUES (" + u + ",'u" + u + "','x','WORKER')");
                // units 10,11 in job 1; unit 20 in job 2; job 3 has none
                for (String ins : new String[]{"(10,1,'a')", "(11,1,'b')", "(20,2,'c')"})
                    s.execute("INSERT INTO unit (id, job_id, external_id, payload, source, status, judgment_count, judgments_needed, is_exemplar)"
                            + " VALUES " + ins.replace(")", ",'{}','UPLOADED','OPEN',0,1,false)"));
                // interleaved ids across jobs: 100(j1) 101(j2) 102(j1) 103(j1)
                s.execute("INSERT INTO judgment (id, unit_id, user_id, answer) VALUES (100,10,1,'{}'),(101,20,1,'{}'),(102,10,2,'{}'),(103,11,1,'{}')");
            }
            Flyway.configure().dataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword()).load().migrate();
            try (Connection c = DriverManager.getConnection(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
                 Statement s = c.createStatement()) {
                var rs = s.executeQuery("SELECT id, job_id, seq FROM judgment ORDER BY id");
                long[][] want = {{100, 1, 1}, {101, 2, 1}, {102, 1, 2}, {103, 1, 3}};
                for (long[] w : want) {
                    assertThat(rs.next()).isTrue();
                    assertThat(new long[]{rs.getLong(1), rs.getLong(2), rs.getLong(3)}).containsExactly(w);
                }
                rs = s.executeQuery("SELECT id, judgment_seq FROM job ORDER BY id");
                long[] counters = new long[3];
                while (rs.next()) counters[(int) rs.getLong(1) - 1] = rs.getLong(2);
                assertThat(counters).containsExactly(3, 1, 0);
                assertThatThrownBy(() -> s.execute("INSERT INTO judgment (unit_id, user_id, answer, job_id, seq) VALUES (11,2,'{}',1,3)"))
                        .isInstanceOf(SQLException.class).hasMessageContaining("uq_judgment_job_seq");
                // A legacy writer (old code after a rollback): no job_id, no seq. The trigger fills job_id from the unit
                // and takes the next seq from the job counter.
                s.execute("INSERT INTO judgment (unit_id, user_id, answer) VALUES (11,2,'{}')");
                rs = s.executeQuery("SELECT job_id, seq FROM judgment WHERE unit_id = 11 AND user_id = 2");
                assertThat(rs.next()).isTrue();
                assertThat(new long[]{rs.getLong(1), rs.getLong(2)}).containsExactly(1, 4);
                s.execute("INSERT INTO judgment (unit_id, user_id, answer) VALUES (20,2,'{}')");
                rs = s.executeQuery("SELECT job_id, seq FROM judgment WHERE unit_id = 20 AND user_id = 2");
                assertThat(rs.next()).isTrue();
                assertThat(new long[]{rs.getLong(1), rs.getLong(2)}).containsExactly(2, 2);       // per job, not global
                rs = s.executeQuery("SELECT id, judgment_seq FROM job ORDER BY id");
                long[] after = new long[3];
                while (rs.next()) after[(int) rs.getLong(1) - 1] = rs.getLong(2);
                assertThat(after).containsExactly(4, 2, 0);                                       // counter advanced with the inserts
                // An explicit seq is left alone (the app sets its own), and the counter does not move.
                s.execute("INSERT INTO judgment (unit_id, user_id, answer, job_id, seq) VALUES (10,3,'{}',1,5)");
                rs = s.executeQuery("SELECT judgment_seq FROM job WHERE id = 1");
                assertThat(rs.next()).isTrue();
                assertThat(rs.getLong(1)).isEqualTo(4);
            }
        }
    }
}
