package com.datalabel.domain;

/**
 * What an API token may do. {@code JOB_READ}: GET under one job. {@code SERVICE}: create jobs and drive only those.
 * {@code READ_ONLY} / {@code READ_WRITE}: account tokens, owned by a user and acting with that user's role.
 */
public enum ApiTokenScope {
    JOB_READ, SERVICE, READ_ONLY, READ_WRITE;

    public boolean isAccount() { return this == READ_ONLY || this == READ_WRITE; }
}
