package com.datalabel.service;

import com.datalabel.domain.*;
import com.datalabel.repository.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

/** The {@code ?since=} judgment feed over map-backed repositories. */
class JudgmentFeedServiceTest {
    final ObjectMapper m = new ObjectMapper();
    JobRepository jobs = mock(JobRepository.class);
    JudgmentRepository judgments = mock(JudgmentRepository.class);
    UnitRepository units = mock(UnitRepository.class);
    AppUserRepository users = mock(AppUserRepository.class);
    List<Judgment> all = new ArrayList<>();
    JudgmentTombstoneRepository tombs = mock(JudgmentTombstoneRepository.class);
    final byte[] secret = "test-secret".getBytes();
    WorkerPseudonyms pseudo = new WorkerPseudonyms("test-secret", null);
    JudgmentFeedService svc = new JudgmentFeedService(jobs, judgments, units, users, tombs, pseudo);

    @BeforeEach void setup() throws Exception {
        when(jobs.findById(5L)).thenReturn(Optional.of(new Job()));
        when(jobs.currentJudgmentSeq(5L)).thenReturn(5L);
        when(judgments.findByJobIdAndSeqGreaterThanAndSeqLessThanEqualOrderBySeqAsc(anyLong(), anyLong(), anyLong(), any(Pageable.class))).thenAnswer(i -> {
            long since = i.getArgument(1); long max = i.getArgument(2); Pageable p = i.getArgument(3);
            return all.stream().filter(j -> j.getSeq() > since && j.getSeq() <= max).sorted(Comparator.comparing(Judgment::getSeq)).limit(p.getPageSize()).toList();
        });
        Unit u = new Unit(); u.setId(10L); u.setExternalId("photo-1");
        when(units.findAllById(any())).thenReturn(List.of(u));
        AppUser sub = new AppUser(); sub.setId(1L); sub.setUsername("ann"); sub.setOidcSubject("sub-ann");
        AppUser local = new AppUser(); local.setId(2L); local.setUsername("bob");
        when(users.findAllById(any())).thenReturn(List.of(sub, local));
        for (int s = 1; s <= 5; s++) {
            Judgment j = new Judgment(); j.setId(100L - s); j.setSeq((long) s); j.setJobId(5L); j.setUnitId(10L);
            j.setUserId(s % 2 == 1 ? 1L : 2L); j.setAnswer(m.readTree("{\"skip\":true}"));
            all.add(j);
        }
    }

    @SuppressWarnings("unchecked") List<Map<String, Object>> rows(Map<String, Object> o) { return (List<Map<String, Object>>) o.get("judgments"); }

    @Test void emptyOrZeroSinceReturnsEverything() {
        assertThat(rows(svc.feed(5L, "", null))).hasSize(5);
        assertThat(rows(svc.feed(5L, "0", null))).hasSize(5);
        assertThat(svc.feed(5L, "", null).get("next_cursor")).isEqualTo("5");
    }
    @Test void limitCapsAndNextCursorResumesWithoutDuplicatesOrGaps() {
        List<String> seen = new ArrayList<>();
        String cursor = "";
        for (int guard = 0; guard < 10; guard++) {
            var page = svc.feed(5L, cursor, 2);
            rows(page).forEach(r -> seen.add((String) r.get("cursor")));
            if (rows(page).isEmpty()) break;
            cursor = (String) page.get("next_cursor");
        }
        assertThat(seen).containsExactly("1", "2", "3", "4", "5");
        assertThat(cursor).isEqualTo("5");
    }
    @Test void emptyPageEchoesTheCursor() {
        var page = svc.feed(5L, "5", 10);
        assertThat(rows(page)).isEmpty();
        assertThat(page.get("next_cursor")).isEqualTo("5");
    }
    @Test void badCursorIsRejected() {
        for (String bad : new String[]{"abc", "-1", "1.5"})
            assertThatThrownBy(() -> svc.feed(5L, bad, null)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void unknownJobIsNotFound() {
        assertThatThrownBy(() -> svc.feed(99L, "", null)).isInstanceOf(NoSuchElementException.class);
    }
    @Test void rowsCarryOnlyAPseudonymByDefault() {
        var r = rows(svc.feed(5L, "", 2));
        assertThat(r.get(0)).containsEntry("external_id", "photo-1").containsEntry("cursor", "1");
        assertThat(r.get(0).get("answer").toString()).contains("skip");
        assertThat((String) r.get(0).get("worker")).matches("[0-9a-f]{16}");
        assertThat(r.get(0)).doesNotContainKeys("worker_sub", "worker_username");
        assertThat(rows(svc.feed(5L, "", 2, false)).get(1)).doesNotContainKeys("worker_sub", "worker_username");
        verifyNoInteractions(users);   // identity is not even looked up
    }
    @Test void identityIsAddedOnlyWhenAllowed() {
        var r = rows(svc.feed(5L, "", 2, true));
        assertThat(r.get(0)).containsEntry("worker_sub", "sub-ann").containsEntry("worker_username", "ann")
                .containsKey("worker");
        assertThat(r.get(1)).containsEntry("worker_sub", "bob").containsEntry("worker_username", "bob");   // local account: username
    }
    @Test void identityRowsSayWhetherWorkerSubIsAnOidcSubject() {
        var r = rows(svc.feed(5L, "", 2, true));
        assertThat(r.get(0)).containsEntry("worker_oidc", true).containsEntry("worker_sub", "sub-ann");
        assertThat(r.get(1)).containsEntry("worker_oidc", false).containsEntry("worker_sub", null)
                .containsEntry("worker_username", "bob");
    }
    @Test void pseudonymIsStablePerWorkerAndJobAndDiffersAcrossJobsAndWorkers() {
        var r = rows(svc.feed(5L, "", 5));
        assertThat(r.get(0).get("worker")).isEqualTo(r.get(2).get("worker")).isEqualTo(r.get(4).get("worker"));
        assertThat(r.get(0).get("worker")).isNotEqualTo(r.get(1).get("worker"));
        assertThat(WorkerPseudonyms.pseudonym(secret, 5L, 1L)).isEqualTo(r.get(0).get("worker"));
        assertThat(WorkerPseudonyms.pseudonym(secret, 6L, 1L)).isNotEqualTo(r.get(0).get("worker"));
        assertThat(WorkerPseudonyms.pseudonym("other".getBytes(), 5L, 1L)).isNotEqualTo(r.get(0).get("worker"));
    }
    @Test void aCursorAheadOfTheJobIsRejected() {
        when(jobs.currentJudgmentSeq(5L)).thenReturn(5L);
        assertThat(rows(svc.feed(5L, "5", null))).isEmpty();
        assertThatThrownBy(() -> svc.feed(5L, "6", null)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does not belong");
    }
    @Test void tombstonesMergeInSeqOrderWithoutAnswerOrWorker() {
        JudgmentTombstone t = JudgmentTombstone.builder().jobId(5L).seq(3L).judgmentId(55L).unitId(10L).externalId("photo-1").build();
        all.removeIf(j -> j.getSeq() == 3L);   // judgment 3 was deleted
        when(tombs.findByJobIdAndSeqGreaterThanAndSeqLessThanEqualOrderBySeqAsc(anyLong(), anyLong(), anyLong(), any(Pageable.class))).thenAnswer(i ->
                (long) i.getArgument(1) < 3L ? List.of(t) : List.of());
        var r = rows(svc.feed(5L, "", 10));
        assertThat(r.stream().map(x -> x.get("cursor"))).containsExactly("1", "2", "3", "4", "5");
        assertThat(r.get(2)).containsEntry("deleted", true).containsEntry("judgment_id", 55L)
                .containsEntry("external_id", "photo-1").doesNotContainKeys("answer", "worker", "worker_sub");
        assertThat(r.get(1)).doesNotContainKey("deleted");
        var page = svc.feed(5L, "2", 1);   // the limit applies to the merged list
        assertThat(rows(page)).hasSize(1);
        assertThat(page.get("next_cursor")).isEqualTo("3");
    }
    @Test void bothQueriesAreBoundedByTheCommittedCounter() {
        // seq 6 is visible to the judgment query but the counter read first said 5: it must not be delivered yet.
        Judgment late = new Judgment(); late.setId(1L); late.setSeq(6L); late.setJobId(5L); late.setUnitId(10L); late.setUserId(1L);
        late.setAnswer(m.createObjectNode()); all.add(late);
        var page = svc.feed(5L, "", 100);
        assertThat(rows(page)).hasSize(5);
        assertThat(page.get("next_cursor")).isEqualTo("5");
        verify(judgments).findByJobIdAndSeqGreaterThanAndSeqLessThanEqualOrderBySeqAsc(eq(5L), eq(0L), eq(5L), any(Pageable.class));
        verify(tombs).findByJobIdAndSeqGreaterThanAndSeqLessThanEqualOrderBySeqAsc(eq(5L), eq(0L), eq(5L), any(Pageable.class));
    }
    @Test void aNullCounterGivesAnEmptyPageBoundedAtZero() {
        when(jobs.currentJudgmentSeq(5L)).thenReturn(null);
        assertThat(rows(svc.feed(5L, "", 10))).isEmpty();
        verify(judgments).findByJobIdAndSeqGreaterThanAndSeqLessThanEqualOrderBySeqAsc(eq(5L), eq(0L), eq(0L), any(Pageable.class));
    }
}
