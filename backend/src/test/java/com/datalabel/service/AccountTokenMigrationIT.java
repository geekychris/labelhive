package com.datalabel.service;

import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** V15 over V14 data: old tokens survive with no expiry; the CHECK shapes account tokens; deleting the owner removes them. */
class AccountTokenMigrationIT {
    @Test void v15KeepsOldTokensAndConstrainsAccountTokens() throws Exception {
        var pg = PostgresTestSupport.newSchema();
        pg.flyway().target("14").load().migrate();
        try (Connection c = DriverManager.getConnection(pg.jdbcUrl(), pg.username(), pg.password());
             Statement s = c.createStatement()) {
            s.execute("INSERT INTO job (id, name, template_type, template_config, gold_cadence, tasks_per_page,"
                    + " end_of_work_message, min_judgments, max_judgments, trust_floor, promote_agreement_min, auto_promote_to_gold, status)"
                    + " VALUES (1,'j','FREE_TEXT','{}',3,1,'COME_BACK_LATER',1,1,0.7,0.9,false,'ACTIVE')");
            s.execute("INSERT INTO api_token (name, token_hash, job_id, scope) VALUES ('old','h1',1,'JOB_READ')");
            s.execute("INSERT INTO api_token (name, token_hash, scope) VALUES ('svc','h2','SERVICE')");
        }
        pg.flyway().load().migrate();
        try (Connection c = DriverManager.getConnection(pg.jdbcUrl(), pg.username(), pg.password());
             Statement s = c.createStatement()) {
            var rs = s.executeQuery("SELECT count(*) FROM api_token WHERE expires_at IS NULL AND owner_user_id IS NULL");
            assertThat(rs.next()).isTrue();
            assertThat(rs.getLong(1)).isEqualTo(2);
            s.execute("INSERT INTO app_user (id, username, password_hash, role) VALUES (500,'own','x','ADMIN')");
            assertThatThrownBy(() -> s.execute("INSERT INTO api_token (name, token_hash, scope) VALUES ('a','h3','READ_ONLY')"))
                    .isInstanceOf(SQLException.class).hasMessageContaining("api_token_scope_job");
            assertThatThrownBy(() -> s.execute("INSERT INTO api_token (name, token_hash, scope, job_id, owner_user_id) VALUES ('a','h4','READ_ONLY',1,500)"))
                    .isInstanceOf(SQLException.class).hasMessageContaining("api_token_scope_job");
            s.execute("INSERT INTO api_token (name, token_hash, scope, owner_user_id, expires_at) VALUES ('a','h5','READ_WRITE',500, now())");
            s.execute("DELETE FROM app_user WHERE id = 500");
            rs = s.executeQuery("SELECT count(*) FROM api_token WHERE scope = 'READ_WRITE'");
            assertThat(rs.next()).isTrue();
            assertThat(rs.getLong(1)).isZero();
        }
    }
}
