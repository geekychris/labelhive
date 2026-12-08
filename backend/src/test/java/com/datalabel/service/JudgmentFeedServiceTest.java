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
    JudgmentFeedService svc = new JudgmentFeedService(jobs, judgments, units, users);

    @BeforeEach void setup() throws Exception {
        when(jobs.findById(5L)).thenReturn(Optional.of(new Job()));
        when(judgments.findByJobIdAndSeqGreaterThanOrderBySeqAsc(anyLong(), anyLong(), any(Pageable.class))).thenAnswer(i -> {
            long since = i.getArgument(1); Pageable p = i.getArgument(2);
            return all.stream().filter(j -> j.getSeq() > since).sorted(Comparator.comparing(Judgment::getSeq)).limit(p.getPageSize()).toList();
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
    @Test void rowsCarryExternalIdAnswerAndWorkerIdentity() {
        var r = rows(svc.feed(5L, "", 2));
        assertThat(r.get(0)).containsEntry("external_id", "photo-1").containsEntry("worker_sub", "sub-ann")
                .containsEntry("worker_username", "ann").containsEntry("cursor", "1");
        assertThat(r.get(0).get("answer").toString()).contains("skip");
        assertThat(r.get(1)).containsEntry("worker_sub", "bob").containsEntry("worker_username", "bob");   // local account: username
    }
}
