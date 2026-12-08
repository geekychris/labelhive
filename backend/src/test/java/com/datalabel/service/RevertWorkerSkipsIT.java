package com.datalabel.service;

import com.datalabel.domain.*;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@org.junit.jupiter.api.condition.EnabledIf(value = "com.datalabel.service.Survey14ITBase#dockerAvailable", disabledReason = "needs Docker")
class RevertWorkerSkipsIT extends Survey14ITBase {
    @Test void revertWorkerDeletesTheirSkipsForThatJobOnly() {
        Job job = lightJob("a", "b"), other = lightJob("x");
        AppUser w = worker("w"), v = worker("v");
        Long a = unit(job.getId(), "a").getId(), b = unit(job.getId(), "b").getId(), x = unit(other.getId(), "x").getId();
        judgmentService.submit(a, w.getId(), j("{\"choice\":\"not_a_face\"}"), 1);
        skip(b, w.getId());
        skip(b, v.getId());
        skip(x, w.getId());
        assertThat(units.findRandomUnlabeledNotJudgedBy(job.getId(), w.getId(), 10)).isEmpty();

        var out = workerOps.revertWorker(job.getId(), w.getId());

        assertThat(out).containsEntry("removedJudgments", 1).containsEntry("removedSkips", 1);
        assertThat(skips.findAll()).extracting(s -> s.getId().getUnitId(), s -> s.getId().getUserId())
                .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple(b, v.getId()), org.assertj.core.groups.Tuple.tuple(x, w.getId()));
        assertThat(units.findRandomUnlabeledNotJudgedBy(job.getId(), w.getId(), 10)).extracting(Unit::getId)
                .containsExactlyInAnyOrder(a, b);   // both served to the worker again
    }

    @Test void revertWorkerKeepsAnArchivedUnitArchived() {
        Job job = lightJob("a");
        AppUser w = worker("w");
        Long a = unit(job.getId(), "a").getId();
        judgmentService.submit(a, w.getId(), j("{\"choice\":\"not_a_face\"}"), 1);
        unitService.archiveByExternalIds(job.getId(), j("{\"externalIds\":[\"a\"]}"));
        workerOps.revertWorker(job.getId(), w.getId());
        assertThat(units.findById(a).orElseThrow().getStatus()).isEqualTo(UnitStatus.ARCHIVED);
    }
}
