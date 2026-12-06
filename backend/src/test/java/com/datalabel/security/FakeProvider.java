package com.datalabel.security;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

/** An in-JVM OIDC provider that only serves a discovery document; for tests. */
final class FakeProvider implements AutoCloseable {

    private final HttpServer server;
    final AtomicInteger hits = new AtomicInteger();
    volatile int status = 200;
    volatile String issuerOverride;
    volatile String extra = "";
    /** Origin the document advertises for its endpoints; default: this server. */
    volatile String advertised;

    FakeProvider() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) { throw new IllegalStateException(e); }
        server.createContext("/.well-known/openid-configuration", ex -> {
            hits.incrementAndGet();
            String iss = issuerOverride != null ? issuerOverride : issuer();
            String adv = advertised != null ? advertised : issuer();
            byte[] body = ("{\"issuer\":\"" + iss + "\","
                    + "\"authorization_endpoint\":\"" + adv + "/authorize\","
                    + "\"token_endpoint\":\"" + adv + "/token?x=1\","
                    + "\"jwks_uri\":\"" + adv + "/jwks\","
                    + "\"end_session_endpoint\":\"" + adv + "/logout\""
                    + extra + "}").getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(status, status == 200 ? body.length : -1);
            if (status == 200) ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
    }

    String issuer() { return "http://127.0.0.1:" + server.getAddress().getPort(); }

    @Override public void close() { server.stop(0); }
}
