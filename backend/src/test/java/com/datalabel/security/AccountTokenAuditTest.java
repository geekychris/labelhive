package com.datalabel.security;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.datalabel.domain.*;
import com.datalabel.repository.AppUserRepository;
import com.datalabel.repository.ApiTokenRepository;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class AccountTokenAuditTest {
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    Logger logger = (Logger) LoggerFactory.getLogger(AuditLog.LOGGER);
    ApiTokenRepository repo = mock(ApiTokenRepository.class);
    AppUserRepository users = mock(AppUserRepository.class);

    @BeforeEach void attach() { appender.start(); logger.addAppender(appender); }
    @AfterEach void detach() { logger.detachAppender(appender); }

    List<String> lines() { return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList(); }

    int call(String plain, String method, String path) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest(method, path);
        req.addHeader("Authorization", "Bearer " + plain);
        MockHttpServletResponse res = new MockHttpServletResponse();
        new ApiTokenFilter(new ApiTokens(repo), null, users).doFilter(req, res, (a, b) -> {});
        return res.getStatus();
    }

    ApiToken put(String plain, ApiToken t) {
        t.setTokenHash(ApiTokens.hash(plain));
        when(repo.findByTokenHash(ApiTokens.hash(plain))).thenReturn(Optional.of(t));
        return t;
    }

    @Test void createAndRevokeAreLogged() {
        AuditLog.tokenCreated(5L, "READ_ONLY", 2L, 1L, "2030-01-01T00:00:00Z");
        AuditLog.tokenRevoked(5L, "READ_ONLY", 2L, 1L);
        assertThat(lines()).hasSize(2);
        assertThat(lines().get(0)).contains("created", "id=5", "scope=READ_ONLY", "owner=2", "actor=1");
        assertThat(lines().get(1)).contains("revoked", "id=5", "owner=2", "actor=1");
    }

    @Test void refusalsAndDenialsAreLoggedWithoutTheToken() throws Exception {
        when(users.findById(1L)).thenReturn(Optional.of(AppUser.builder().id(1L).role(Role.ADMIN).build()));
        String unknown = "lh_" + UUID.randomUUID(), revoked = "lh_" + UUID.randomUUID(), expired = "lh_" + UUID.randomUUID(),
                ghost = "lh_" + UUID.randomUUID(), ro = "lh_" + UUID.randomUUID();
        ApiToken r = ApiToken.builder().id(2L).scope(ApiTokenScope.READ_ONLY).ownerUserId(1L).revokedAt(Instant.now()).build();
        put(revoked, r);
        put(expired, ApiToken.builder().id(3L).scope(ApiTokenScope.READ_ONLY).ownerUserId(1L).expiresAt(Instant.now().minusSeconds(9)).build());
        put(ghost, ApiToken.builder().id(4L).scope(ApiTokenScope.READ_ONLY).ownerUserId(8L).build());
        put(ro, ApiToken.builder().id(5L).scope(ApiTokenScope.READ_ONLY).ownerUserId(1L).build());
        assertThat(call(unknown, "GET", "/api/jobs")).isEqualTo(401);
        assertThat(call(revoked, "GET", "/api/jobs")).isEqualTo(401);
        assertThat(call(expired, "GET", "/api/jobs")).isEqualTo(401);
        assertThat(call(ghost, "GET", "/api/jobs")).isEqualTo(401);
        assertThat(call(ro, "POST", "/api/jobs\n/x")).isEqualTo(HttpServletResponse.SC_FORBIDDEN);
        String all = String.join("\n", lines());
        assertThat(all).contains("reason=invalid", "reason=revoked id=2", "reason=expired id=3", "reason=owner_missing id=4",
                "denied id=5", "method=POST", "path=/api/jobs_/x");
        for (String t : List.of(unknown, revoked, expired, ghost, ro)) {
            assertThat(all).doesNotContain(t).doesNotContain(ApiTokens.hash(t));
        }
        assertThat(lines()).allMatch(l -> !l.contains("\n"));
    }
}
