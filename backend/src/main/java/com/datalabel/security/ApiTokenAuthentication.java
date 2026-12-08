package com.datalabel.security;

import com.datalabel.domain.ApiToken;
import com.datalabel.domain.ApiTokenScope;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;

/** Authentication for a bearer token: carries the token's id and scope and the ADMIN role the routes need. */
public final class ApiTokenAuthentication extends AbstractAuthenticationToken {
    private final Long tokenId;
    private final ApiTokenScope scope;
    private final boolean includeWorkerIdentity;

    ApiTokenAuthentication(ApiToken token) {
        super(AuthorityUtils.createAuthorityList("ROLE_ADMIN"));
        this.tokenId = token.getId();
        this.scope = token.getScope() == null ? ApiTokenScope.JOB_READ : token.getScope();
        this.includeWorkerIdentity = token.isIncludeWorkerIdentity();
        setAuthenticated(true);
    }

    public Long tokenId() { return tokenId; }
    public ApiTokenScope scope() { return scope; }
    /** True when the token was created with {@code includeWorkerIdentity=true}. */
    public boolean includeWorkerIdentity() { return includeWorkerIdentity; }
    @Override public Object getCredentials() { return ""; }
    @Override public Object getPrincipal() { return "api-token:" + tokenId; }
}
