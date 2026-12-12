package com.datalabel.security;

import com.datalabel.domain.ApiToken;
import com.datalabel.domain.ApiTokenScope;
import com.datalabel.domain.Role;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;

/** Authentication for a bearer token: carries the token's id and scope and the ADMIN role the routes need. */
public final class ApiTokenAuthentication extends AbstractAuthenticationToken {
    private final Long tokenId;
    private final ApiTokenScope scope;
    private final boolean includeWorkerIdentity;
    private final Long ownerUserId;

    ApiTokenAuthentication(ApiToken token) {
        super(AuthorityUtils.createAuthorityList("ROLE_ADMIN"));
        this.ownerUserId = null;
        this.tokenId = token.getId();
        this.scope = token.getScope() == null ? ApiTokenScope.JOB_READ : token.getScope();
        this.includeWorkerIdentity = token.isIncludeWorkerIdentity();
        setAuthenticated(true);
    }

    /** An account token: acts as its owner, with the authorities of the owner's current role. */
    ApiTokenAuthentication(ApiToken token, Role ownerRole) {
        super(RoleMapper.authoritiesFor(ownerRole));
        this.ownerUserId = token.getOwnerUserId();
        this.tokenId = token.getId();
        this.scope = token.getScope();
        this.includeWorkerIdentity = token.isIncludeWorkerIdentity();
        setAuthenticated(true);
    }

    public Long tokenId() { return tokenId; }
    public ApiTokenScope scope() { return scope; }
    /** The user an account token acts as; null for a job or service token. */
    public Long ownerUserId() { return ownerUserId; }
    public boolean isAccount() { return ownerUserId != null; }
    /** True when the token was created with {@code includeWorkerIdentity=true}. */
    public boolean includeWorkerIdentity() { return includeWorkerIdentity; }
    @Override public Object getCredentials() { return ""; }
    @Override public Object getPrincipal() { return "api-token:" + tokenId; }
}
