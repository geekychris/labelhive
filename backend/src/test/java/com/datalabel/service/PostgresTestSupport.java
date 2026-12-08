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
 *   <li>Otherwise: fail with a clear message. Never skip silently.</li>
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

    /** Which source will be used, for logging. */
    static Mode mode() {
        return resolve(System.getenv(), PostgresTestSupport::dockerAvailable).mode();
    }

    static DbHandle newSchema() {
        Target t = resolve(System.getenv(), PostgresTestSupport::dockerAvailable);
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
        if (docker.getAsBoolean()) return new Target(Mode.TESTCONTAINERS, null, null, null);
        throw new IllegalStateException(NO_DB_MESSAGE);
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
