package com.datalabel.service;

import com.datalabel.domain.*;
import com.datalabel.repository.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** A concern EDIT hard-deletes the unit's judgments: feed readers must be told. */
class ConcernServiceTombstoneTest {
    @Test void editPayloadWritesTombstonesAfterTheUnitSave() throws Exception {
        UnitConcernRepository concerns = mock(UnitConcernRepository.class);
        UnitRepository units = mock(UnitRepository.class);
        JudgmentRepository judgments = mock(JudgmentRepository.class);
        JudgmentTombstones tomb = mock(JudgmentTombstones.class);
        ConcernService svc = new ConcernService(concerns, units, judgments);
        svc.setTombstones(tomb);
        Unit u = new Unit(); u.setId(100L); u.setJobId(1L); u.setStatus(UnitStatus.COMPLETED); u.setJudgmentCount(1);
        when(units.findById(100L)).thenReturn(Optional.of(u));
        Judgment jd = new Judgment(); jd.setId(9L); jd.setUnitId(100L); jd.setSeq(2L);
        when(judgments.findByUnitId(100L)).thenReturn(List.of(jd));
        when(concerns.findByUnitIdOrderByRaisedAtDesc(100L)).thenReturn(List.of());

        var res = svc.editPayload(100L, new ObjectMapper().readTree("{\"images\":[\"x\"]}"), 1L, "n");

        assertThat(res.judgmentsDiscarded()).isEqualTo(1);
        org.mockito.InOrder order = inOrder(judgments, units, tomb);
        order.verify(judgments).deleteByUnitId(100L);
        order.verify(units).save(u);
        order.verify(tomb).record(1L, List.of(jd));
        assertThat(u.getStatus()).isEqualTo(UnitStatus.OPEN);
    }

    @Test void editPayloadFlushesUnitAndJudgmentWritesBeforeTheTombstoneTakesTheJobLock() throws Exception {
        UnitConcernRepository concerns = mock(UnitConcernRepository.class);
        UnitRepository units = mock(UnitRepository.class);
        JudgmentRepository judgments = mock(JudgmentRepository.class);
        JudgmentTombstones tomb = mock(JudgmentTombstones.class);
        ConcernService svc = new ConcernService(concerns, units, judgments);
        svc.setTombstones(tomb);
        Unit u = new Unit(); u.setId(100L); u.setJobId(1L); u.setStatus(UnitStatus.COMPLETED);
        when(units.findById(100L)).thenReturn(Optional.of(u));
        Judgment jd = new Judgment(); jd.setId(9L); jd.setUnitId(100L); jd.setSeq(2L);
        when(judgments.findByUnitId(100L)).thenReturn(List.of(jd));
        when(concerns.findByUnitIdOrderByRaisedAtDesc(100L)).thenReturn(List.of());

        svc.editPayload(100L, new ObjectMapper().readTree("{}"), 1L, "n");

        org.mockito.InOrder order = inOrder(units, judgments, tomb);
        order.verify(units).flush();
        order.verify(judgments).flush();
        order.verify(tomb).record(1L, List.of(jd));
    }
}
