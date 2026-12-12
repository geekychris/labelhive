package com.datalabel.security;

import com.datalabel.domain.ApiToken;
import com.datalabel.domain.ApiTokenScope;
import com.datalabel.repository.ApiTokenRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ApiTokensTest {
    static final Instant NOW = Instant.parse("2030-01-01T00:00:00Z");
    ApiTokenRepository repo = mock(ApiTokenRepository.class);
    ApiTokens tokens = new ApiTokens(repo, Clock.fixed(NOW, ZoneOffset.UTC));

    private void stored(String plain, Instant expires) {
        when(repo.findByTokenHash(ApiTokens.hash(plain))).thenReturn(Optional.of(
                ApiToken.builder().id(1L).scope(ApiTokenScope.READ_ONLY).ownerUserId(1L).expiresAt(expires).build()));
    }

    @Test void expiryIsCheckedAgainstTheClock() {
        stored("lh_a", NOW);
        stored("lh_b", NOW.plusSeconds(1));
        stored("lh_c", null);
        stored("lh_d", NOW.minusSeconds(1));
        assertThat(tokens.authenticate("lh_a")).isEmpty();
        assertThat(tokens.authenticate("lh_b")).isPresent();
        assertThat(tokens.authenticate("lh_c")).isPresent();
        assertThat(tokens.authenticate("lh_d")).isEmpty();
        assertThat(tokens.authenticate("nope")).isEmpty();
    }

    @Test void issueAccountStoresOnlyTheHash() {
        when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
        ApiTokens.Issued a = tokens.issueAccount("n", ApiTokenScope.READ_WRITE, 3L, 1L, Duration.ofDays(1), false);
        ApiTokens.Issued b = tokens.issueAccount("n", ApiTokenScope.READ_WRITE, 3L, 1L, null, false);
        assertThat(a.plaintext()).startsWith("lh_").hasSizeGreaterThanOrEqualTo(3 + 43).isNotEqualTo(b.plaintext());
        assertThat(a.token().getTokenHash()).isEqualTo(ApiTokens.hash(a.plaintext())).isNotEqualTo(a.plaintext());
        assertThat(a.token().getExpiresAt()).isEqualTo(NOW.plus(Duration.ofDays(1)));
        assertThat(b.token().getExpiresAt()).isNull();
        ArgumentCaptor<ApiToken> c = ArgumentCaptor.forClass(ApiToken.class);
        verify(repo, times(2)).save(c.capture());
        assertThat(c.getAllValues()).noneMatch(t -> a.plaintext().equals(t.getTokenHash()));
    }

    @Test void issueAccountRejectsBadInput() {
        assertThatThrownBy(() -> tokens.issueAccount("n", ApiTokenScope.SERVICE, 1L, 1L, null, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> tokens.issueAccount("n", ApiTokenScope.READ_ONLY, null, 1L, null, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> tokens.issue("n", null, ApiTokenScope.READ_ONLY)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void oldIssueOverloadsBehaveAsBefore() {
        when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
        ApiTokens.Issued j = tokens.issue("n", 7L);
        assertThat(j.token().getScope()).isEqualTo(ApiTokenScope.JOB_READ);
        assertThat(j.token().getExpiresAt()).isNull();
        assertThat(tokens.issue("n", null, ApiTokenScope.SERVICE).token().getJobId()).isNull();
        assertThatThrownBy(() -> tokens.issue("n", null)).isInstanceOf(IllegalArgumentException.class);
    }
}
