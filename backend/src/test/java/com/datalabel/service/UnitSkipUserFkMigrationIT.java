package com.datalabel.service;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

/** V14 against a real Postgres: orphan unit_skip rows are removed, then deleting a user cascades to their skips. */
@EnabledIf(value = "com.datalabel.service.UnitSkipUserFkMigrationIT#dockerAvailable", disabledReason = "needs Docker")
class UnitSkipUserFkMigrationIT {
    static boolean dockerAvailable() { return Survey14ITBase.dockerAvailable(); }

    static int count(Statement s, String sql) throws Exception { var rs = s.executeQuery(sql); rs.next(); return rs.getInt(1); }

    @Test void migrationDeletesOrphansThenCascadesUserDeletion() throws Exception {
        String ext = System.getenv("LABELHIVE_IT_JDBC_URL");
        PostgreSQLContainer<?> pg = ext == null ? new PostgreSQLContainer<>("postgres:16-alpine") : null;
        String user = System.getenv().getOrDefault("LABELHIVE_IT_JDBC_USER", ""), pw = System.getenv().getOrDefault("LABELHIVE_IT_JDBC_PASSWORD", "");
        String url;
        if (pg != null) { pg.start(); url = pg.getJdbcUrl(); user = pg.getUsername(); pw = pg.getPassword(); }
        else {   // existing server: migrate in a throwaway database
            String db = "mig_" + java.util.UUID.randomUUID().toString().replace("-", "");
            try (Connection c = DriverManager.getConnection(ext, user, pw); Statement st = c.createStatement()) { st.execute("CREATE DATABASE " + db); }
            url = ext.replaceFirst("/[^/?]+(\\?|$)", "/" + db + "$1");
        }
        try {
            Flyway.configure().dataSource(url, user, pw).target("13").load().migrate();
            try (Connection c = DriverManager.getConnection(url, user, pw);
                 Statement s = c.createStatement()) {
                s.execute("INSERT INTO job (id, name, template_type, template_config, gold_cadence, tasks_per_page,"
                        + " end_of_work_message, min_judgments, max_judgments, trust_floor, promote_agreement_min, auto_promote_to_gold, status)"
                        + " VALUES (1,'j','FACE_IDENTIFY','{}',0,1,'COME_BACK_LATER',1,1,0.7,0.9,false,'ACTIVE')");
                for (int i = 1; i <= 2; i++)
                    s.execute("INSERT INTO unit (id, job_id, external_id, payload, source, status, judgment_count, judgments_needed, is_exemplar)"
                            + " VALUES (" + i + ",1,'u" + i + "','{}','UPLOADED','OPEN',0,1,false)");
                s.execute("INSERT INTO app_user (id, username, password_hash, role) VALUES (10,'real','x','WORKER')");
                s.execute("INSERT INTO unit_skip (unit_id, user_id) VALUES (1,10),(2,10),(1,999)");   // 999: no such user
            }

            Flyway.configure().dataSource(url, user, pw).load().migrate();

            try (Connection c = DriverManager.getConnection(url, user, pw);
                 Statement s = c.createStatement()) {
                assertThat(count(s, "SELECT count(*) FROM unit_skip WHERE user_id = 999")).isZero();   // orphan gone
                assertThat(count(s, "SELECT count(*) FROM unit_skip WHERE user_id = 10")).isEqualTo(2);
                s.execute("DELETE FROM app_user WHERE id = 10");
                assertThat(count(s, "SELECT count(*) FROM unit_skip")).isZero();
                assertThat(count(s, "SELECT count(*) FROM unit")).isEqualTo(2);
            }
        } finally { if (pg != null) pg.stop(); }
    }
}
