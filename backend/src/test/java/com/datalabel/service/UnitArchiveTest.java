package com.datalabel.service;

import com.datalabel.domain.Job;
import com.datalabel.domain.Unit;
import com.datalabel.domain.UnitStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;

class UnitArchiveTest {
    InMemoryRepos r = new InMemoryRepos();
    Job job;

    @BeforeEach void setup() {
        job = r.newJob("FREE_TEXT", "{}", 1);
        r.unitService().bulkImport(job.getId(), r.j("{\"units\":[{\"externalId\":\"a\",\"payload\":{\"t\":1}},{\"externalId\":\"b\",\"payload\":{\"t\":2}}]}"));
        when(r.unitRepo.archiveByIds(anyLong(), any())).thenAnswer(i -> {
            Collection<Long> ids = i.getArgument(1); int n = 0;
            for (Unit u : r.units.values()) if (ids.contains(u.getId()) && u.getStatus() != UnitStatus.ARCHIVED) { u.setStatus(UnitStatus.ARCHIVED); n++; }
            return n;
        });
    }

    Map<String, Object> archive(String json) { return r.unitService().archiveByExternalIds(job.getId(), r.j(json)); }
    UnitStatus status(String ext) { return r.units.values().stream().filter(u -> ext.equals(u.getExternalId())).findFirst().orElseThrow().getStatus(); }

    @Test void archivesKnownAndReportsUnknown() {
        var out = archive("{\"externalIds\":[\"a\",\"nope\"]}");
        assertThat(out).containsEntry("archived", 1).containsEntry("alreadyArchived", 0);
        assertThat(out.get("notFound")).isEqualTo(List.of("nope"));
        assertThat(status("a")).isEqualTo(UnitStatus.ARCHIVED);
        assertThat(status("b")).isEqualTo(UnitStatus.OPEN);
    }
    @Test void repeatIsIdempotent() {
        archive("{\"externalIds\":[\"a\"]}");
        var again = archive("{\"externalIds\":[\"a\"]}");
        assertThat(again).containsEntry("archived", 0).containsEntry("alreadyArchived", 1);
        assertThat(status("a")).isEqualTo(UnitStatus.ARCHIVED);
    }
    @Test void duplicatesCountOnce() {
        assertThat(archive("{\"externalIds\":[\"a\",\"a\",\"a\"]}")).containsEntry("archived", 1);
    }
    @Test void acceptsABareArrayAndEmptyList() {
        assertThat(archive("[\"b\"]")).containsEntry("archived", 1);
        assertThat(archive("{\"externalIds\":[]}")).containsEntry("archived", 0);
    }
    @Test void rejectsTooManyAndBadShapes() {
        StringBuilder sb = new StringBuilder("{\"externalIds\":[");
        for (int i = 0; i <= UnitService.BULK_LIMIT; i++) sb.append(i == 0 ? "" : ",").append("\"x").append(i).append('"');
        assertThatThrownBy(() -> archive(sb.append("]}").toString())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> archive("{}")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> archive("{\"externalIds\":[1]}")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> archive("{\"externalIds\":[\" \"]}")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> r.unitService().archiveByExternalIds(999L, r.j("{\"externalIds\":[]}"))).isInstanceOf(NoSuchElementException.class);
    }
}
