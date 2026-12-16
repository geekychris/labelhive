package com.datalabel.service;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PostgresTestSupportTest {

    @Test void externalWhenUrlSet() {
        var t = PostgresTestSupport.resolve(Map.of("SPRING_DATASOURCE_URL", "jdbc:postgresql://h:5432/d",
                "SPRING_DATASOURCE_USERNAME", "u", "SPRING_DATASOURCE_PASSWORD", "p"), () -> { throw new AssertionError("docker must not be probed"); });
        assertThat(t.mode()).isEqualTo(PostgresTestSupport.Mode.EXTERNAL);
        assertThat(t.url()).isEqualTo("jdbc:postgresql://h:5432/d");
        assertThat(t.username()).isEqualTo("u");
        assertThat(t.password()).isEqualTo("p");
    }

    @Test void userFallsBackToUrlParam() {
        var t = PostgresTestSupport.resolve(Map.of("SPRING_DATASOURCE_URL", "jdbc:postgresql://h/d?user=bob"), () -> false);
        assertThat(t.username()).isEqualTo("bob");
        assertThat(t.password()).isEmpty();
        assertThatThrownBy(() -> PostgresTestSupport.resolve(Map.of("SPRING_DATASOURCE_URL", "jdbc:postgresql://h/d"), () -> false))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("SPRING_DATASOURCE_USERNAME");
    }

    @Test void urlQueryHandling() {
        assertThat(PostgresTestSupport.withSchema("jdbc:postgresql://h/d", "s")).isEqualTo("jdbc:postgresql://h/d?currentSchema=s");
        assertThat(PostgresTestSupport.withSchema("jdbc:postgresql://h/d?ssl=false", "s")).isEqualTo("jdbc:postgresql://h/d?ssl=false&currentSchema=s");
        assertThatThrownBy(() -> PostgresTestSupport.withSchema("jdbc:mysql://h/d", "s"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("jdbc:postgresql");
    }

    @Test void blankUrlIsNotSet() {
        var t = PostgresTestSupport.resolve(Map.of("SPRING_DATASOURCE_URL", "  "), () -> true);
        assertThat(t.mode()).isEqualTo(PostgresTestSupport.Mode.TESTCONTAINERS);
    }

    @Test void neitherAvailableFailsLoudly() {
        assertThatThrownBy(() -> PostgresTestSupport.resolve(Map.of(PostgresTestSupport.EMBEDDED_SWITCH, "off"), () -> false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SPRING_DATASOURCE_URL").hasMessageContaining("Testcontainers")
                .hasMessageContaining(PostgresTestSupport.EMBEDDED_SWITCH);
    }

    /** SURVEY-17: Jenkins pr-check and agent workspaces have no datasource and no Docker: the ITs start an embedded Postgres. */
    @Test void embeddedWhenNoDatasourceAndNoDocker() {
        assertThat(PostgresTestSupport.resolve(Map.of(), () -> false).mode()).isEqualTo(PostgresTestSupport.Mode.EMBEDDED);
        assertThat(PostgresTestSupport.resolve(Map.of(PostgresTestSupport.EMBEDDED_SWITCH, "on"), () -> false).mode())
                .isEqualTo(PostgresTestSupport.Mode.EMBEDDED);
        // Docker, when there, still wins over the embedded server.
        assertThat(PostgresTestSupport.resolve(Map.of(), () -> true).mode()).isEqualTo(PostgresTestSupport.Mode.TESTCONTAINERS);
    }

    @Test void embeddedSwitchValues() {
        assertThat(PostgresTestSupport.embeddedAllowed(null)).isTrue();
        assertThat(PostgresTestSupport.embeddedAllowed("")).isTrue();
        for (String off : new String[] {"off", "OFF", " false ", "0", "no"}) {
            assertThat(PostgresTestSupport.embeddedAllowed(off)).as(off).isFalse();
        }
    }

    /** SURVEY-17: the postgres-server pack exports TEST_DATABASE_URL; the ITs must use it instead of needing Docker. */
    @Test void packTestDatabaseUrlIsUsedWithoutDocker() {
        var t = PostgresTestSupport.resolve(Map.of("TEST_DATABASE_URL", "postgres://u:p@h:5433/d?sslmode=disable"),
                () -> { throw new AssertionError("docker must not be probed"); });
        assertThat(t.mode()).isEqualTo(PostgresTestSupport.Mode.EXTERNAL);
        assertThat(t.url()).startsWith("jdbc:postgresql://h:5433/d");
        assertThat(t.username()).isEqualTo("u");
        assertThat(t.password()).isEqualTo("p");
    }
}
