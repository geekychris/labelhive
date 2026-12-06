package com.datalabel.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;

import static org.assertj.core.api.Assertions.assertThat;

class OidcFailureHandlerTest {

    private final OidcFailureHandler handler = new OidcFailureHandler();

    @Test void noRoleIs403WithTheRefusalPageAndNoSession() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpServletResponse res = new MockHttpServletResponse();
        handler.onAuthenticationFailure(req, res,
                new OAuth2AuthenticationException(new OAuth2Error(OidcSignInUserService.NO_ROLE)));
        assertThat(res.getStatus()).isEqualTo(403);
        assertThat(res.getContentAsString()).contains("no LabelHive role").doesNotContain("cloud");
        assertThat(req.getSession(false)).isNull();
    }

    @Test void anyOtherFailureIs401() throws Exception {
        MockHttpServletResponse res = new MockHttpServletResponse();
        handler.onAuthenticationFailure(new MockHttpServletRequest(), res,
                new OAuth2AuthenticationException(new OAuth2Error("invalid_token")));
        assertThat(res.getStatus()).isEqualTo(401);
        assertThat(res.getContentAsString()).contains("Sign-in failed");
    }
}
