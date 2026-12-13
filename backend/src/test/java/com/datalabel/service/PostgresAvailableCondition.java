package com.datalabel.service;

import org.junit.jupiter.api.extension.ConditionEvaluationResult;
import org.junit.jupiter.api.extension.ExecutionCondition;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.util.Optional;

/**
 * Skips every {@code *IT} class, before the class is initialised, when there is no Postgres for it and the run is
 * not CI (SURVEY-17). Most ITs take their database in a static initialiser or a {@code @DynamicPropertySource},
 * where an abort from {@link PostgresTestSupport#newSchema()} surfaces as an error, not a skip; this condition runs
 * first. In CI ({@code CI=true}) it never skips: the ITs run and fail loudly. Registered for every test through
 * {@code META-INF/services} and {@code junit-platform.properties} (extension autodetection).
 */
public final class PostgresAvailableCondition implements ExecutionCondition {
    @Override
    public ConditionEvaluationResult evaluateExecutionCondition(ExtensionContext context) {
        Optional<Class<?>> cls = context.getTestClass();
        if (cls.isEmpty() || !cls.get().getSimpleName().endsWith("IT")) {
            return ConditionEvaluationResult.enabled("not an integration test");
        }
        if (PostgresTestSupport.inCi()) {
            return ConditionEvaluationResult.enabled("CI: integration tests always run");
        }
        return PostgresTestSupport.unavailableReason()
                .map(reason -> ConditionEvaluationResult.disabled("SKIPPED: " + reason))
                .orElseGet(() -> ConditionEvaluationResult.enabled("Postgres available"));
    }
}
