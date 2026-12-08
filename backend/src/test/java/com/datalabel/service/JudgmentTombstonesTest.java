package com.datalabel.service;

import com.datalabel.domain.*;
import com.datalabel.repository.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

class JudgmentTombstonesTest {
    JobRepository jobs = mock(JobRepository.class);
    UnitRepository units = mock(UnitRepository.class);
    JudgmentTombstoneRepository repo = mock(JudgmentTombstoneRepository.class);
    JudgmentTombstones svc = new JudgmentTombstones(jobs, units, repo);

    Judgment j(long id, Long seq) {
        Judgment x = new Judgment(); x.setId(id); x.setUnitId(100L); x.setSeq(seq); return x;
    }

    @Test void oneTombstonePerJudgmentWithItsOwnSeqFromTheJobCounter() {
        Unit u = new Unit(); u.setId(100L); u.setExternalId("photo-1");
        when(units.findById(100L)).thenReturn(Optional.of(u));
        when(jobs.bumpJudgmentSeq(1L)).thenReturn(1);
        when(jobs.currentJudgmentSeq(1L)).thenReturn(11L, 12L);

        svc.record(1L, List.of(j(5, 3L), j(6, 4L)));

        ArgumentCaptor<JudgmentTombstone> c = ArgumentCaptor.forClass(JudgmentTombstone.class);
        verify(repo, times(2)).save(c.capture());
        assertThat(c.getAllValues()).extracting(JudgmentTombstone::getSeq).containsExactly(11L, 12L);
        assertThat(c.getAllValues()).extracting(JudgmentTombstone::getJudgmentId).containsExactly(5L, 6L);
        assertThat(c.getAllValues().get(0).getExternalId()).isEqualTo("photo-1");
        assertThat(c.getAllValues().get(0).getJobId()).isEqualTo(1L);
    }

    @Test void judgmentsThatNeverHadASeqGetNone() {
        svc.record(1L, List.of(j(5, null)));
        verify(jobs, never()).bumpJudgmentSeq(anyLong());
        verifyNoInteractions(repo);
    }
}
