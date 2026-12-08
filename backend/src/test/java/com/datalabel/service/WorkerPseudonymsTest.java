package com.datalabel.service;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class WorkerPseudonymsTest {
    @Test void sixteenLowercaseHexAndStable() {
        byte[] k = "secret".getBytes();
        String a = WorkerPseudonyms.pseudonym(k, 1L, 2L);
        assertThat(a).matches("[0-9a-f]{16}").isEqualTo(WorkerPseudonyms.pseudonym(k, 1L, 2L));
    }
    @Test void differsByJobWorkerAndSecret() {
        byte[] k = "secret".getBytes();
        String a = WorkerPseudonyms.pseudonym(k, 1L, 2L);
        assertThat(a).isNotEqualTo(WorkerPseudonyms.pseudonym(k, 2L, 2L))
                .isNotEqualTo(WorkerPseudonyms.pseudonym(k, 1L, 3L))
                .isNotEqualTo(WorkerPseudonyms.pseudonym("other".getBytes(), 1L, 2L));
        // "1:23" vs "12:3": the separator keeps the pair unambiguous
        assertThat(WorkerPseudonyms.pseudonym(k, 1L, 23L)).isNotEqualTo(WorkerPseudonyms.pseudonym(k, 12L, 3L));
    }
    @Test void configuredSecretIsUsedAndDatabaseUntouched() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        var p = new WorkerPseudonyms("secret", jdbc);
        assertThat(p.of(1L, 2L)).isEqualTo(WorkerPseudonyms.pseudonym("secret".getBytes(), 1L, 2L));
        verifyNoInteractions(jdbc);
    }
    @Test void blankSecretIsGeneratedOnceStoredAndReused() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(String.class), eq("feed_pseudonym"))).thenReturn("stored-key");
        var p = new WorkerPseudonyms("  ", jdbc);
        String a = p.of(1L, 2L);
        assertThat(a).isEqualTo(p.of(1L, 2L)).isEqualTo(WorkerPseudonyms.pseudonym("stored-key".getBytes(), 1L, 2L));
        verify(jdbc, times(1)).update(contains("server_secret"), eq("feed_pseudonym"), any());
    }
}
