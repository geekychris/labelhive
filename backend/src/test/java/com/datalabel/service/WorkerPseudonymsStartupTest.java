package com.datalabel.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.*;

class WorkerPseudonymsStartupTest {
    final Logger logger = (Logger) LoggerFactory.getLogger(WorkerPseudonyms.class);
    final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    PreparedStatement ins = mock(PreparedStatement.class), sel = mock(PreparedStatement.class);

    @BeforeEach void setup() throws Exception {
        DataSource ds = mock(DataSource.class);
        Connection c = mock(Connection.class);
        ResultSet rs = mock(ResultSet.class);
        when(jdbc.getDataSource()).thenReturn(ds);
        when(ds.getConnection()).thenReturn(c);
        when(c.prepareStatement(contains("insert into server_secret"))).thenReturn(ins);
        when(c.prepareStatement(contains("select value"))).thenReturn(sel);
        when(sel.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(true);
        when(rs.getString(1)).thenReturn("stored-generated-secret");
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach void teardown() { logger.detachAppender(appender); }

    @Test void blankSecretIsCreatedAtStartupNotOnFirstUse() throws Exception {
        new WorkerPseudonyms("", jdbc).initialize();
        verify(ins).executeUpdate();
        assertThat(appender.list).isEmpty();
    }

    @Test void blankSecretIsCreatedOnceAcrossStartupAndUse() throws Exception {
        var p = new WorkerPseudonyms(" ", jdbc);
        p.initialize();
        p.of(1L, 2L);
        verify(ins, times(1)).executeUpdate();
    }

    @Test void configuredSecretEqualToTheStoredOneLogsNothing() {
        new WorkerPseudonyms("stored-generated-secret", jdbc).initialize();
        assertThat(appender.list).isEmpty();
    }

    @Test void configuredSecretDifferingFromTheStoredOneWarnsWithoutLeakingEither() throws Exception {
        new WorkerPseudonyms("configured-secret-value", jdbc).initialize();
        assertThat(appender.list).hasSize(1);
        ILoggingEvent e = appender.list.get(0);
        assertThat(e.getLevel()).isEqualTo(Level.WARN);
        assertThat(e.getFormattedMessage()).contains("LABELHIVE_FEED_SECRET")
                .doesNotContain("configured-secret-value").doesNotContain("stored-generated-secret");
        verify(ins, never()).executeUpdate();   // a configured secret never writes
    }

    @Test void configuredSecretWithNothingStoredLogsNothing() throws Exception {
        ResultSet empty = mock(ResultSet.class);
        when(sel.executeQuery()).thenReturn(empty);
        when(empty.next()).thenReturn(false);
        new WorkerPseudonyms("configured", jdbc).initialize();
        assertThat(appender.list).isEmpty();
    }
}
