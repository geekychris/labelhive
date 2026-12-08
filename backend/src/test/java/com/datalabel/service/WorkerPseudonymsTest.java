package com.datalabel.service;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;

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
    @Test void blankSecretIsGeneratedOnceStoredOnItsOwnConnectionAndReused() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DataSource ds = mock(DataSource.class);
        Connection c = mock(Connection.class);
        PreparedStatement ins = mock(PreparedStatement.class), sel = mock(PreparedStatement.class);
        ResultSet rs = mock(ResultSet.class);
        when(jdbc.getDataSource()).thenReturn(ds);
        when(ds.getConnection()).thenReturn(c);
        when(c.prepareStatement(contains("insert into server_secret"))).thenReturn(ins);
        when(c.prepareStatement(contains("select value"))).thenReturn(sel);
        when(sel.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(true);
        when(rs.getString(1)).thenReturn("stored-key");
        var p = new WorkerPseudonyms("  ", jdbc);
        String a = p.of(1L, 2L);
        assertThat(a).isEqualTo(p.of(1L, 2L)).isEqualTo(WorkerPseudonyms.pseudonym("stored-key".getBytes(), 1L, 2L));
        verify(ins, times(1)).executeUpdate();
        verify(c).setAutoCommit(true);   // not the caller's (read-only) transaction
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }
}
