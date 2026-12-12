package com.datalabel.service;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Gives every integration test a fresh, isolated schema on a real Postgres.
 *
 * <ol>
 *   <li>{@code SPRING_DATASOURCE_URL} set: use that server (user/password from
 *       {@code SPRING_DATASOURCE_USERNAME}/{@code SPRING_DATASOURCE_PASSWORD}); no container is started.</li>
 *   <li>Otherwise, if Docker is reachable: one shared {@code postgres:16-alpine} Testcontainer per JVM.</li>
 *   <li>{@code TEST_DATABASE_URL} (or {@code DATABASE_URL_TEST}/{@code CLOUDWS_TEST_DATABASE_URL}, the postgres-server
 *       pack's {@code postgres://user:pass@host:port/db} URL) is tried before Docker.</li>
 *   <li>Otherwise: fail with a clear message in CI; outside CI skip with that message.</li>
 * </ol>
 */
final class PostgresTestSupport {
    private PostgresTestSupport() {}

    enum Mode { EXTERNAL, TESTCONTAINERS }

    record Target(Mode mode, String url, String username, String password) {}

    record DbHandle(String jdbcUrl, String username, String password, String schema) {
        void springProps(DynamicPropertyRegistry r) {
            r.add("spring.datasource.url", () -> jdbcUrl);
            r.add("spring.datasource.username", () -> username);
            r.add("spring.datasource.password", () -> password);
            r.add("spring.flyway.schemas", () -> schema);
            r.add("spring.flyway.default-schema", () -> schema);
        }

        FluentConfiguration flyway() {
            return Flyway.configure().dataSource(jdbcUrl, username, password).schemas(schema).defaultSchema(schema);
        }
    }

    static final String NO_DB_MESSAGE = "LabelHive integration tests need a Postgres: set SPRING_DATASOURCE_URL "
            + "(+ SPRING_DATASOURCE_USERNAME/SPRING_DATASOURCE_PASSWORD, e.g. via pg-dev-up) or make Docker "
            + "available for Testcontainers. Refusing to skip silently.";

    private static final class Holder {
        static final PostgreSQLContainer<?> PG = start();

        private static PostgreSQLContainer<?> start() {
            PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine")
                    .withDatabaseName("datalabel")
                    .withUsername("datalabel")
                    .withPassword(UUID.randomUUID().toString()); // throwaway; Ryuk reaps the container
            pg.start();
            return pg;
        }
    }

    static DbHandle newSchema() {
        Target t;
        try {
            t = resolve(System.getenv(), PostgresTestSupport::dockerAvailable);
        } catch (IllegalStateException e) {
            // Outside CI with no database at all: skip with the message. In CI stay red.
            if (!"true".equalsIgnoreCase(System.getenv("CI")) && NO_DB_MESSAGE.equals(e.getMessage())) {
                org.junit.jupiter.api.Assumptions.abort("SKIPPED: " + NO_DB_MESSAGE);
            }
            throw e;
        }
        if (t.mode() == Mode.TESTCONTAINERS) {
            PostgreSQLContainer<?> pg = Holder.PG;
            t = new Target(Mode.TESTCONTAINERS, pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
        }
        String schema = "it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        try (Connection c = DriverManager.getConnection(t.url(), t.username(), t.password());
             Statement st = c.createStatement()) {
            st.executeUpdate("create schema " + schema); // generated name: concatenation is safe
        } catch (Exception e) {
            throw new IllegalStateException("Could not create test schema on " + t.mode() + " Postgres: " + e.getMessage(), e);
        }
        return new DbHandle(withSchema(t.url(), schema), t.username(), t.password(), schema);
    }

    private static boolean dockerAvailable() {
        try {
            return DockerClientFactory.instance().isDockerAvailable();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Pure mode selection. For TESTCONTAINERS the url/user/password are filled in later. */
    static Target resolve(Map<String, String> env, BooleanSupplier docker) {
        String url = env.get("SPRING_DATASOURCE_URL");
        if (url != null && !url.isBlank()) {
            url = url.trim();
            requirePostgres(url);
            String user = env.get("SPRING_DATASOURCE_USERNAME");
            if (user == null || user.isBlank()) user = queryParam(url, "user");
            if (user == null || user.isBlank()) {
                throw new IllegalStateException("SPRING_DATASOURCE_URL is set but no user: set SPRING_DATASOURCE_USERNAME "
                        + "(or put user= in the URL).");
            }
            String pw = env.get("SPRING_DATASOURCE_PASSWORD");
            return new Target(Mode.EXTERNAL, url, user, pw == null ? "" : pw);
        }
        for (String key : new String[] {"TEST_DATABASE_URL", "DATABASE_URL_TEST", "CLOUDWS_TEST_DATABASE_URL"}) {
            Target packed = fromPackUrl(env.get(key));
            if (packed != null) return packed;
        }
        if (docker.getAsBoolean()) return new Target(Mode.TESTCONTAINERS, null, null, null);
        throw new IllegalStateException(NO_DB_MESSAGE);
    }

    private static final java.util.regex.Pattern PACK_URL = java.util.regex.Pattern.compile(
            "^postgres(?:ql)?://([^:@/]*)(?::([^@]*))?@([^:/?]+)(?::(\\d+))?/([^?]+)(?:\\?(.*))?$");

    /** Maps the postgres-server pack's postgres://user:pass@host:port/db?query URL to a JDBC target, or null if unset/unparsable. */
    private static Target fromPackUrl(String raw) {
        if (raw == null || raw.isBlank()) return null;
        var m = PACK_URL.matcher(raw.trim());
        if (!m.matches()) return null;
        String url = "jdbc:postgresql://" + m.group(3) + ":" + (m.group(4) == null ? "5432" : m.group(4)) + "/" + m.group(5)
                + (m.group(6) == null ? "" : "?" + m.group(6));
        return new Target(Mode.EXTERNAL, url, m.group(1), m.group(2) == null ? "" : m.group(2));
    }

    static String withSchema(String url, String schema) {
        requirePostgres(url);
        return url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema;
    }

    private static void requirePostgres(String url) {
        if (!url.startsWith("jdbc:postgresql:")) {
            throw new IllegalStateException("SPRING_DATASOURCE_URL must be a jdbc:postgresql: URL but was: " + url.replaceAll("//.*@", "//***@"));
        }
    }

    private static String queryParam(String url, String name) {
        int q = url.indexOf('?');
        if (q < 0) return null;
        for (String kv : url.substring(q + 1).split("&")) {
            if (kv.startsWith(name + "=")) return kv.substring(name.length() + 1);
        }
        return null;
    }
}
