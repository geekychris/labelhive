package com.datalabel.service;

import com.datalabel.domain.Job;
import com.datalabel.domain.Unit;
import com.datalabel.domain.UnitStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Un-archive, bulk import and clone of archived units, against the in-memory repos. */
class UnitUnarchiveTest {
    InMemoryRepos r = new InMemoryRepos();
    Job job;

    @BeforeEach void setup() {
        job = r.newJob("FREE_TEXT", "{}", 2);
        r.unitService().bulkImport(job.getId(), r.j("{\"units\":[{\"externalId\":\"a\",\"payload\":{\"t\":1}},"
                + "{\"externalId\":\"b\",\"payload\":{\"t\":2}},{\"externalId\":\"c\",\"payload\":{\"t\":3}}]}"));
    }

    Unit unit(String ext) { return r.units.values().stream().filter(u -> ext.equals(u.getExternalId())).findFirst().orElseThrow(); }
    Map<String, Object> unarchive(String json) { return r.unitService().unarchiveByExternalIds(job.getId(), r.j(json)); }

    @Test void archivedBecomesOpenOrCompletedByJudgmentCount() {
        unit("a").setStatus(UnitStatus.ARCHIVED);
        Unit b = unit("b");
        b.setStatus(UnitStatus.ARCHIVED); b.setJudgmentCount(2); // target is 2
        var out = unarchive("{\"externalIds\":[\"a\",\"b\",\"zzz\"]}");
        assertThat(out).containsEntry("unarchived", 2).containsEntry("notArchived", 0);
        assertThat(out.get("notFound")).isEqualTo(List.of("zzz"));
        assertThat(unit("a").getStatus()).isEqualTo(UnitStatus.OPEN);
        assertThat(unit("b").getStatus()).isEqualTo(UnitStatus.COMPLETED);
    }

    @Test void secondCallIsANoOpAndLeavesOtherUnitsAlone() {
        unit("a").setStatus(UnitStatus.ARCHIVED);
        unarchive("{\"externalIds\":[\"a\"]}");
        var again = unarchive("{\"externalIds\":[\"a\",\"c\"]}");
        assertThat(again).containsEntry("unarchived", 0).containsEntry("notArchived", 2);
        assertThat(unit("a").getStatus()).isEqualTo(UnitStatus.OPEN);
        assertThat(unit("c").getStatus()).isEqualTo(UnitStatus.OPEN);
    }

    @Test void goldUnitsComeBackOpen() {
        Unit a = unit("a");
        a.setStatus(UnitStatus.ARCHIVED); a.setGoldAnswer(r.j("{\"text\":\"x\"}")); a.setJudgmentCount(5);
        unarchive("[\"a\"]");
        assertThat(a.getStatus()).isEqualTo(UnitStatus.OPEN);
    }

    @Test void validatesInput() {
        assertThatThrownBy(() -> unarchive("{}")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> unarchive("{\"externalIds\":[1]}")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> unarchive("{\"externalIds\":[\" \"]}")).isInstanceOf(IllegalArgumentException.class);
        StringBuilder sb = new StringBuilder("{\"externalIds\":[");
        for (int i = 0; i <= UnitService.BULK_LIMIT; i++) sb.append(i == 0 ? "" : ",").append("\"x").append(i).append('"');
        assertThatThrownBy(() -> unarchive(sb.append("]}").toString())).isInstanceOf(IllegalArgumentException.class);
        assertThat(unarchive("{\"externalIds\":[]}")).containsEntry("unarchived", 0);
    }

    @Test void unknownJobIsNotFound() {
        assertThatThrownBy(() -> r.unitService().unarchiveByExternalIds(999L, r.j("{\"externalIds\":[]}")))
                .isInstanceOf(NoSuchElementException.class);
    }

    @Test void bulkImportLeavesAnArchivedUnitAloneAndCountsIt() {
        Unit a = unit("a");
        a.setStatus(UnitStatus.ARCHIVED);
        var out = r.unitService().bulkImport(job.getId(), r.j("{\"units\":[{\"externalId\":\"a\",\"payload\":{\"t\":99}},"
                + "{\"externalId\":\"b\",\"payload\":{\"t\":2}}]}"));
        assertThat(out).containsEntry("archived", 1).containsEntry("unchanged", 1).containsEntry("updated", 0);
        assertThat(a.getStatus()).isEqualTo(UnitStatus.ARCHIVED);
        assertThat(a.getPayload().get("t").asInt()).isEqualTo(1);
    }

    @Test void bulkImportOmitsTheArchivedCounterWhenZero() {
        var out = r.unitService().bulkImport(job.getId(), r.j("{\"units\":[{\"externalId\":\"a\",\"payload\":{\"t\":1}}]}"));
        assertThat(out).doesNotContainKey("archived");
    }

    @Test void cloneKeepsArchivedUnitsArchived() {
        unit("a").setStatus(UnitStatus.ARCHIVED);
        Job copy = r.jobService().clone(job.getId(), true, false, 1L);
        Map<String, UnitStatus> st = new HashMap<>();
        r.units.values().stream().filter(u -> copy.getId().equals(u.getJobId())).forEach(u -> st.put(u.getExternalId(), u.getStatus()));
        assertThat(st).containsEntry("a", UnitStatus.ARCHIVED).containsEntry("b", UnitStatus.OPEN).containsEntry("c", UnitStatus.OPEN);
    }
}
