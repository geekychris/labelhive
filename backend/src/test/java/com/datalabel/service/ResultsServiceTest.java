package com.datalabel.service;

import com.datalabel.domain.Job;
import com.datalabel.domain.Unit;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ResultsServiceTest {
    InMemoryRepos r = new InMemoryRepos();

    Unit unit(Job job, String ext, String gold) {
        return r.unitService().bulkImport(job.getId(), r.j("{\"units\":[{\"externalId\":\"" + ext + "\",\"payload\":{\"text\":\"t\"}"
                + (gold == null ? "" : ",\"goldAnswer\":" + gold) + "}]}")) == null ? null
                : r.units.values().stream().filter(u -> ext.equals(u.getExternalId())).findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked") List<Map<String, Object>> items(Map<String, Object> out) { return (List<Map<String, Object>>) out.get("items"); }
    @SuppressWarnings("unchecked") Map<String, Object> sub(Map<String, Object> out, String k) { return (Map<String, Object>) out.get(k); }

    @Test void singleChoiceConsensusAgreementAndProgress() {
        Job job = r.newJob("MULTIPLE_CHOICE", "{\"choices\":[\"pos\",\"neg\"]}", 3);
        Unit u = unit(job, "a", null);
        r.judge(u, 1, "{\"choice\":\"pos\"}", null);
        r.judge(u, 2, "{\"choice\":\"pos\"}", null);
        r.judge(u, 3, "{\"choice\":\"neg\"}", null);
        unit(job, "b", null);

        var out = r.resultsService().results(job.getId(), null, null);
        var a = items(out).get(0);
        assertThat(a.get("externalId")).isEqualTo("a");
        assertThat(a.get("judgmentCount")).isEqualTo(3);
        assertThat(a.get("consensus").toString()).contains("pos");
        assertThat((Double) a.get("agreement")).isEqualTo(0.333);
        assertThat(items(out).get(1).get("consensus")).isNull();
        assertThat(sub(out, "progress")).containsEntry("totalUnits", 2).containsEntry("completedUnits", 1L).containsEntry("judgments", 3L);
        assertThat(sub(out, "summary")).containsEntry("completed", false).containsEntry("goldAccuracy", null);
    }

    @Test void multiChoiceUsesPerOptionMajority() {
        Job job = r.newJob("MULTIPLE_CHOICE", "{\"choices\":[\"x\",\"y\",\"z\"],\"allowMultiple\":true}", 3);
        Unit u = unit(job, "a", null);
        r.judge(u, 1, "{\"choices\":[\"x\",\"y\"]}", null);
        r.judge(u, 2, "{\"choices\":[\"x\"]}", null);
        r.judge(u, 3, "{\"choices\":[\"x\",\"z\"]}", null);
        var c = items(r.resultsService().results(job.getId(), null, null)).get(0).get("consensus");
        assertThat(c.toString()).contains("x").doesNotContain("y").doesNotContain("z");
    }

    @Test void freeTextConsensusAndCompletedFlag() {
        Job job = r.newJob("FREE_TEXT", "{}", 1);
        Unit u = unit(job, "a", null);
        r.judge(u, 1, "{\"text\":\"short summary\"}", null);
        var out = r.resultsService().results(job.getId(), null, null);
        assertThat(items(out).get(0).get("consensus").toString()).contains("short summary");
        assertThat(sub(out, "summary")).containsEntry("completed", true);
    }

    @Test void goldFlagsAndAccuracy() {
        Job job = r.newJob("MULTIPLE_CHOICE", "{\"choices\":[\"pos\",\"neg\"]}", 1);
        Unit g = unit(job, "g", "{\"choice\":\"pos\"}");
        r.judge(g, 1, "{\"choice\":\"pos\"}", true);
        r.judge(g, 2, "{\"choice\":\"neg\"}", false);
        r.judge(g, 3, "{\"choice\":\"pos\"}", true);
        var out = r.resultsService().results(job.getId(), null, null);
        var row = items(out).get(0);
        assertThat(row).containsEntry("gold", true).containsEntry("goldCorrect", true);
        assertThat((Double) sub(out, "summary").get("goldAccuracy")).isEqualTo(0.667);
    }

    @Test void nonGoldJudgmentsWithNullGoldCorrectDoNotBreakResults() {
        Job job = r.newJob("MULTIPLE_CHOICE", "{\"choices\":[\"pos\",\"neg\"]}", 1);
        Unit u = unit(job, "a", null);
        r.judge(u, 1, "{\"choice\":\"pos\"}", null);
        assertThat(r.resultsService().results(job.getId(), null, null)).isNotNull();
    }

    @Test void cursorPagingWalksAllItemsOnce() {
        Job job = r.newJob("FREE_TEXT", "{}", 1);
        for (int i = 0; i < 5; i++) unit(job, "u" + i, null);
        var p1 = r.resultsService().results(job.getId(), null, 2);
        assertThat(items(p1)).hasSize(2);
        Long cursor = (Long) p1.get("nextCursor");
        var p2 = r.resultsService().results(job.getId(), cursor, 2);
        var p3 = r.resultsService().results(job.getId(), (Long) p2.get("nextCursor"), 2);
        assertThat(items(p3)).hasSize(1);
        assertThat(p3.get("nextCursor")).isNull();
        assertThat(items(p1).get(1).get("externalId")).isEqualTo("u1");
        assertThat(items(p2).get(0).get("externalId")).isEqualTo("u2");
    }

    @Test void resultsCarryNoWorkerIdentity() throws Exception {
        Job job = r.newJob("FREE_TEXT", "{}", 1);
        r.judge(unit(job, "a", null), 42, "{\"text\":\"x\"}", null);
        String json = r.m.writeValueAsString(r.resultsService().results(job.getId(), null, null));
        assertThat(json).doesNotContain("userId").doesNotContain("username").doesNotContain("42");
    }
}
