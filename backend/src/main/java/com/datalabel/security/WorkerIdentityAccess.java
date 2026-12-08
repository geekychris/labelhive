package com.datalabel.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Who may see real worker identities (user id, username, OIDC subject): a signed-in admin session, or an API token
 * created with {@code includeWorkerIdentity=true}. Everyone else gets the per-job pseudonym
 * ({@link com.datalabel.service.WorkerPseudonyms}). Tokens carry ROLE_ADMIN for routing, so the role alone proves
 * nothing for them: the authentication type decides.
 */
public final class WorkerIdentityAccess {
    private WorkerIdentityAccess() {}

    public static boolean mayReadWorkerIdentity() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof ApiTokenAuthentication t) return t.includeWorkerIdentity();
        return auth != null && auth.isAuthenticated()
                && auth.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }
}
