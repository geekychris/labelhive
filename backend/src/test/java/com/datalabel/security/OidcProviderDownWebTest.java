package com.datalabel.security;

import com.datalabel.controller.AuthController;
import com.datalabel.controller.MeController;
import com.datalabel.repository.AppUserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** The provider is down: the app still starts, sign-in answers 503, the rest of the app works. */
@WebMvcTest(controllers = {MeController.class, AuthController.class, LoginController.class})
@Import({OidcSecurityConfig.class, CurrentUser.class})
@TestPropertySource(properties = {
        "datalabel.oidc.issuer=http://127.0.0.1:9",
        "datalabel.oidc.client-id=labelhive",
        "datalabel.oidc.client-secret=test-only-not-a-secret",  // ggignore: test-only placeholder credentials
})
class OidcProviderDownWebTest {

    @Autowired MockMvc mvc;
    @MockitoBean AppUserRepository users;

    @Test void startingSignInGivesAFriendly503NotA500() throws Exception {
        mvc.perform(get("/oauth2/authorization/oidc"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "5"))
                .andExpect(content().string(containsString("temporarily unavailable")));
    }

    @Test void healthAndApiStillAnswer() throws Exception {
        mvc.perform(get("/api/me")).andExpect(status().isUnauthorized());
    }
}
