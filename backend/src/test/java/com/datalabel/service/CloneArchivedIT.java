package com.datalabel.service;

import com.datalabel.domain.*;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@org.junit.jupiter.api.condition.EnabledIf(value = "com.datalabel.service.Survey14ITBase#dockerAvailable", disabledReason = "needs Docker")
class CloneArchivedIT extends Survey14ITBase {
    @Test void archivedUnitsStayArchivedInTheClone() {
        Job job = lightJob("a", "b", "c");
        unitService.archiveByExternalIds(job.getId(), j("{\"externalIds\":[\"a\"]}"));
        Unit b = unit(job.getId(), "b");
        b.setStatus(UnitStatus.COMPLETED); b.setJudgmentCount(1);
        units.save(b);

        Job copy = jobService.clone(job.getId(), true, false, null);
        assertThat(unit(copy.getId(), "a").getStatus()).isEqualTo(UnitStatus.ARCHIVED);
        Unit cb = unit(copy.getId(), "b"), cc = unit(copy.getId(), "c");
        assertThat(cb.getStatus()).isEqualTo(UnitStatus.OPEN);
        assertThat(cb.getJudgmentCount()).isZero();
        assertThat(cc.getStatus()).isEqualTo(UnitStatus.OPEN);
        assertThat(unit(job.getId(), "a").getStatus()).isEqualTo(UnitStatus.ARCHIVED);   // original untouched
    }
}
