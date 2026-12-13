package com.datalabel.security;

import com.datalabel.domain.ApiToken;
import com.datalabel.domain.ApiTokenScope;
import com.datalabel.repository.ApiTokenRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A bearer request must not write the token's authority into the context a signed-in session already holds. */
class ApiTokenFilterContextTest {
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    @Test void tokenRequestLeavesTheSessionContextUntouched() throws Exception {
        String token = String.join("", "lh", "_", UUID.randomUUID().toString());
        ApiTokenRepository repo = mock(ApiTokenRepository.class);
        when(repo.findByTokenHash(ApiTokens.hash(token))).thenReturn(Optional.of(
                ApiToken.builder().id(2L).name("ds").scope(ApiTokenScope.JOB_READ).jobId(7L).build()));

        // the context Spring loaded from a worker's session
        SecurityContext session = SecurityContextHolder.createEmptyContext();
        Authentication worker = new UsernamePasswordAuthenticationToken("worker1", null, AuthorityUtils.createAuthorityList("ROLE_WORKER"));
        session.setAuthentication(worker);
        SecurityContextHolder.setContext(session);

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/jobs/7");
        req.addHeader("Authorization", "Bearer " + token);
        AtomicReference<Authentication> seen = new AtomicReference<>();
        new ApiTokenFilter(new ApiTokens(repo)).doFilter(req, new MockHttpServletResponse(),
                (rq, rs) -> seen.set(SecurityContextHolder.getContext().getAuthentication()));

        assertThat(seen.get()).isInstanceOf(ApiTokenAuthentication.class);     // the request ran as the token
        assertThat(session.getAuthentication()).isSameAs(worker);               // the session's context was not changed
        assertThat(SecurityContextHolder.getContext()).isSameAs(session);       // and is back in place afterwards
    }
}
