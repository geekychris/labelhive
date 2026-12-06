package com.datalabel.security;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** Sign-in checklist S1 and S4: no hand-built endpoints and no site or product names in app code. */
class NoSiteNamesTest {

    private static final Pattern SITE = Pattern.compile("(?i)cloud-?stack|hitorro\\.com");
    private static final Pattern ENDPOINTS = Pattern.compile("/oidc/(authorize|token|keys|end_session)");

    @Test void srcMainHasNoSiteNamesOrHandBuiltEndpoints() throws IOException {
        Path root = Path.of("src/main");
        assertThat(root).isDirectory();
        List<String> hits;
        try (Stream<Path> files = Files.walk(root)) {
            hits = files.filter(Files::isRegularFile).flatMap(f -> {
                try {
                    String text = Files.readString(f);
                    return Stream.of(SITE, ENDPOINTS).filter(p -> p.matcher(text).find()).map(p -> f + " ~ " + p);
                } catch (IOException e) {
                    return Stream.empty();   // binary file
                }
            }).toList();
        }
        assertThat(hits).isEmpty();
    }
}
