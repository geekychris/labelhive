package com.datalabel.security;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** Matches when {@code OIDC_ISSUER} is set. */
public class OidcEnabledCondition implements Condition {
    @Override public boolean matches(ConditionContext ctx, AnnotatedTypeMetadata md) {
        return SignInMode.of(ctx.getEnvironment()).oidc();
    }
}
