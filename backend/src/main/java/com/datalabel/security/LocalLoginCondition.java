package com.datalabel.security;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** Matches when local accounts may sign in (standalone, or the explicit flag next to OIDC). */
public class LocalLoginCondition implements Condition {
    @Override public boolean matches(ConditionContext ctx, AnnotatedTypeMetadata md) {
        return SignInMode.of(ctx.getEnvironment()).local();
    }
}
