package com.datalabel.service;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Gives every integration test a fresh, isolated schema on a real Postgres.
 *
 * <ol>
 *   <li>{@code SPRING_DATASOURCE_URL} set: use that server (user/password from
 *       {@code SPRING_DATASOURCE_USERNAME}/{@code SPRING_DATASOURCE_PASSWORD}); no container is started.</li>
 *   <li>{@code TEST_DATABASE_URL} (or {@code DATABASE_URL_TEST}/{@code CLOUDWS_TEST_DATABASE_URL}, the postgres-server
 *       pack's {@code postgres://user:pass@host:port/db} URL).</li>
 *   <li>Otherwise, if Docker is reachable: one shared {@code postgres:16-alpine} Testcontainer per JVM.</li>
 *   <li>Otherwise: one embedded Postgres 16 per JVM (zonky binaries, run as the current user in a temp
 *       directory, stopped when the JVM exits). This is what Jenkins pr-check and agent workspaces get: they
 *       have neither a datasource nor Docker. {@code LABELHIVE_IT_EMBEDDED_PG=off} turns it off.</li>
 *   <li>With none of these (or the embedded server failing to start): fail with a clear message in CI
 *       ({@code CI=true}); outside CI skip with that message.</li>
 * </ol>
 */
final class PostgresTestSupport {
    private PostgresTestSupport() {}

    enum Mode { EXTERNAL, TESTCONTAINERS, EMBEDDED }

    /** Set to off/false/0/no to stop the ITs falling back to an embedded Postgres. */
    static final String EMBEDDED_SWITCH = "LABELHIVE_IT_EMBEDDED_PG";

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

    private static final String NO_DB_PREFIX = "LabelHive integration tests need a Postgres";

    static final String NO_DB_MESSAGE = NO_DB_PREFIX + ": set SPRING_DATASOURCE_URL "
            + "(+ SPRING_DATASOURCE_USERNAME/SPRING_DATASOURCE_PASSWORD, e.g. via pg-dev-up) or TEST_DATABASE_URL, "
            + "make Docker available for Testcontainers, or allow the embedded Postgres (" + EMBEDDED_SWITCH
            + " is off). Refusing to skip silently.";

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

    /** One embedded Postgres per JVM, started on first use; zonky stops it and deletes its directory at JVM exit. */
    private static final class EmbeddedHolder {
        static final EmbeddedPostgres PG = start();

        private static EmbeddedPostgres start() {
            try {
                return EmbeddedPostgres.builder().start();
            } catch (Exception e) {
                throw new IllegalStateException("embedded Postgres failed to start: " + e.getMessage(), e);
            }
        }
    }

    static DbHandle newSchema() {
        Target t;
        try {
            t = resolve(System.getenv(), PostgresTestSupport::dockerAvailable);
            if (t.mode() == Mode.TESTCONTAINERS) {
                PostgreSQLContainer<?> pg = Holder.PG;
                t = new Target(Mode.TESTCONTAINERS, pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
            } else if (t.mode() == Mode.EMBEDDED) {
                t = new Target(Mode.EMBEDDED, embedded().getJdbcUrl("postgres", "postgres"), "postgres", "");
            }
        } catch (IllegalStateException e) {
            // Outside CI with no database at all: skip with the message. In CI stay red.
            if (!inCi() && e.getMessage() != null
                    && e.getMessage().startsWith(NO_DB_PREFIX)) {
                org.junit.jupiter.api.Assumptions.abort("SKIPPED: " + e.getMessage());
            }
            throw e;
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

    static boolean inCi() {
        return "true".equalsIgnoreCase(System.getenv("CI"));
    }

    /**
     * Why the ITs have no database here, or empty when they have one. Starts the embedded Postgres when that is the
     * one they would use (it is shared, so the ITs reuse it); never starts a Testcontainer.
     */
    static Optional<String> unavailableReason() {
        try {
            Target t = resolve(System.getenv(), PostgresTestSupport::dockerAvailable);
            if (t.mode() == Mode.EMBEDDED) embedded();
            return Optional.empty();
        } catch (IllegalStateException e) {
            if (e.getMessage() != null && e.getMessage().startsWith(NO_DB_PREFIX)) return Optional.of(e.getMessage());
            return Optional.empty(); // a misconfiguration (e.g. no user): let the ITs run and report it
        }
    }

    private static EmbeddedPostgres embedded() {
        try {
            return EmbeddedHolder.PG;
        } catch (ExceptionInInitializerError | NoClassDefFoundError e) {
            // A failed start fails the holder's initialiser (first use), then NoClassDefFoundError (later uses).
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw new IllegalStateException(NO_DB_PREFIX + ": no datasource or Docker, and the embedded Postgres could "
                    + "not start (" + cause.getMessage() + "). Set SPRING_DATASOURCE_URL or TEST_DATABASE_URL, or make "
                    + "Docker available for Testcontainers.", cause);
        }
    }

    private static boolean dockerAvailable() {
        try {
            return DockerClientFactory.instance().isDockerAvailable();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Pure mode selection. For TESTCONTAINERS and EMBEDDED the url/user/password are filled in later. */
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
        if (embeddedAllowed(env.get(EMBEDDED_SWITCH))) return new Target(Mode.EMBEDDED, null, null, null);
        throw new IllegalStateException(NO_DB_MESSAGE);
    }

    static boolean embeddedAllowed(String value) {
        if (value == null) return true;
        String v = value.trim().toLowerCase(java.util.Locale.ROOT);
        return !(v.equals("off") || v.equals("false") || v.equals("0") || v.equals("no"));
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
