package com.datalabel.service;

import com.datalabel.domain.*;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@org.junit.jupiter.api.condition.EnabledIf(value = "com.datalabel.service.Survey14ITBase#dockerAvailable", disabledReason = "needs Docker")
class UnarchiveIT extends Survey14ITBase {
    @Test void unarchiveWorksAndIsIdempotent() {
        Job job = lightJob("a", "b", "c");
        Unit b = unit(job.getId(), "b");
        b.setJudgmentCount(1); b.setStatus(UnitStatus.COMPLETED);
        units.save(b);
        unitService.archiveByExternalIds(job.getId(), j("{\"externalIds\":[\"a\",\"b\"]}"));
        assertThat(unit(job.getId(), "a").getStatus()).isEqualTo(UnitStatus.ARCHIVED);

        var out = unitService.unarchiveByExternalIds(job.getId(), j("{\"externalIds\":[\"a\",\"b\",\"nope\"]}"));
        assertThat(out).containsEntry("unarchived", 2).containsEntry("notArchived", 0);
        assertThat(out.get("notFound")).isEqualTo(List.of("nope"));
        assertThat(unit(job.getId(), "a").getStatus()).isEqualTo(UnitStatus.OPEN);
        assertThat(unit(job.getId(), "b").getStatus()).isEqualTo(UnitStatus.COMPLETED);

        var again = unitService.unarchiveByExternalIds(job.getId(), j("{\"externalIds\":[\"a\",\"b\"]}"));
        assertThat(again).containsEntry("unarchived", 0).containsEntry("notArchived", 2);
        assertThat(unit(job.getId(), "a").getStatus()).isEqualTo(UnitStatus.OPEN);
        assertThat(unit(job.getId(), "c").getStatus()).isEqualTo(UnitStatus.OPEN);
    }
}
