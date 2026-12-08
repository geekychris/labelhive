package com.datalabel.service;

import com.datalabel.domain.*;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@org.junit.jupiter.api.condition.EnabledIf(value = "com.datalabel.service.Survey14ITBase#dockerAvailable", disabledReason = "needs Docker")
class AllSkippedProgressIT extends Survey14ITBase {
    @SuppressWarnings("unchecked")
    long count(Long jobId) { return ((Number) ((Map<String, Object>) results.results(jobId, null, null).get("progress")).get("skippedNoJudgment")).longValue(); }

    @Test void countsUnitsWithASkipAndNoJudgment() {
        Job job = lightJob("a", "b", "c", "d");
        AppUser w1 = worker("w1"), w2 = worker("w2");
        Long a = unit(job.getId(), "a").getId(), b = unit(job.getId(), "b").getId(), c = unit(job.getId(), "c").getId();
        assertThat(count(job.getId())).isZero();

        skip(a, w1.getId());
        skip(a, w2.getId());      // two skips of one unit count once
        skip(b, w1.getId());
        skip(c, w1.getId());
        assertThat(count(job.getId())).isEqualTo(3);

        judgmentService.submit(b, w2.getId(), j("{\"choice\":\"not_a_face\"}"), 1);   // judged: no longer all-skipped
        assertThat(count(job.getId())).isEqualTo(2);

        unitService.archiveByExternalIds(job.getId(), j("{\"externalIds\":[\"c\"]}"));   // archived: excluded
        assertThat(count(job.getId())).isEqualTo(1);
    }
}
