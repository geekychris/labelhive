package com.datalabel.service;

import com.datalabel.domain.Job;
import com.datalabel.domain.Unit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UnitBulkImportTest {
    InMemoryRepos r;
    UnitService svc;
    Job job;

    @BeforeEach void setup() {
        r = new InMemoryRepos();
        svc = r.unitService();
        job = r.newJob("MULTIPLE_CHOICE", "{\"choices\":[\"a\",\"b\"]}", 2);
    }

    String body(String... items) { return "{\"units\":[" + String.join(",", items) + "]}"; }
    String item(String id, String text) { return "{\"externalId\":\"" + id + "\",\"payload\":{\"text\":\"" + text + "\"}}"; }

    @SuppressWarnings("unchecked") List<Map<String, Object>> errors(Map<String, Object> out) { return (List<Map<String, Object>>) out.get("errors"); }

    @Test void createsUnitsKeyedByExternalId() {
        var out = svc.bulkImport(job.getId(), r.j(body(item("lbl-1", "hi"), item("lbl-2", "yo"))));
        assertThat(out).containsEntry("created", 2).containsEntry("unchanged", 0);
        assertThat(r.units.values()).extracting(Unit::getExternalId).containsExactlyInAnyOrder("lbl-1", "lbl-2");
        assertThat(r.units.values()).allMatch(u -> u.getJudgmentsNeeded() == 2);
    }

    @Test void repostingTheSameItemsCreatesNoDuplicates() {
        svc.bulkImport(job.getId(), r.j(body(item("lbl-1", "hi"))));
        var again = svc.bulkImport(job.getId(), r.j(body(item("lbl-1", "hi"))));
        assertThat(again).containsEntry("created", 0).containsEntry("unchanged", 1);
        assertThat(r.units).hasSize(1);
    }

    @Test void changedPayloadWithoutJudgmentsIsUpdated() {
        svc.bulkImport(job.getId(), r.j(body(item("lbl-1", "hi"))));
        var out = svc.bulkImport(job.getId(), r.j(body(item("lbl-1", "changed"))));
        assertThat(out).containsEntry("updated", 1);
        assertThat(r.units.values().iterator().next().getPayload().path("text").asText()).isEqualTo("changed");
    }

    @Test void changedPayloadWithJudgmentsIsLockedAndNotChanged() {
        svc.bulkImport(job.getId(), r.j(body(item("lbl-1", "hi"))));
        r.units.values().iterator().next().setJudgmentCount(1);
        var out = svc.bulkImport(job.getId(), r.j(body(item("lbl-1", "changed"))));
        assertThat(out).containsEntry("locked", 1).containsEntry("updated", 0);
        assertThat(r.units.values().iterator().next().getPayload().path("text").asText()).isEqualTo("hi");
    }

    @Test void badRowIsReportedByIndexWithoutAbortingTheOthers() {
        var out = svc.bulkImport(job.getId(), r.j(body(item("a", "x"),
                "{\"payload\":{\"text\":\"no id\"}}", item("c", "z"))));
        assertThat(out).containsEntry("created", 2);
        assertThat(errors(out)).hasSize(1);
        assertThat(errors(out).get(0)).containsEntry("index", 1);
        assertThat((String) errors(out).get(0).get("message")).contains("externalId");
    }

    @Test void rowWithoutPayloadIsAnError() {
        var out = svc.bulkImport(job.getId(), r.j(body("{\"externalId\":\"a\"}")));
        assertThat(errors(out)).hasSize(1);
        assertThat(r.units).isEmpty();
    }

    @Test void moreThanFiveThousandItemsIsRejected() {
        var arr = r.m.createArrayNode();
        for (int i = 0; i <= UnitService.BULK_LIMIT; i++) arr.addObject().put("externalId", "x" + i);
        assertThatThrownBy(() -> svc.bulkImport(job.getId(), arr)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("5000");
    }

    @Test void goldAnswersAreValidatedByTheTemplate() {
        var out = svc.bulkImport(job.getId(), r.j(body(
                "{\"externalId\":\"g1\",\"payload\":{\"text\":\"t\"},\"goldAnswer\":{\"choice\":\"a\"}}",
                "{\"externalId\":\"g2\",\"payload\":{\"text\":\"t\"},\"goldAnswer\":{\"choice\":\"zzz\"}}")));
        assertThat(out).containsEntry("created", 1);
        assertThat(errors(out)).hasSize(1);
        assertThat(errors(out).get(0)).containsEntry("externalId", "g2");
        assertThat(r.units.values().iterator().next().isGold()).isTrue();
    }

    @Test void duplicateIdInOneRequestIsOneUnit() {
        var out = svc.bulkImport(job.getId(), r.j(body(item("d", "x"), item("d", "x"))));
        assertThat(out).containsEntry("created", 1).containsEntry("unchanged", 1);
    }

    @Test void legacyUploadRejectsAnExternalIdAlreadyInTheJobWithAClearMessage() {
        svc.upload(job.getId(), r.j("[{\"externalId\":\"dup\",\"payload\":{\"text\":\"a\"}}]"));
        assertThatThrownBy(() -> svc.upload(job.getId(), r.j("[{\"externalId\":\"dup\",\"payload\":{\"text\":\"b\"}}]")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("duplicate externalId 'dup'");
    }

    @Test void legacyUploadRejectsDuplicatesInsideOneFileButAllowsMissingIds() {
        assertThatThrownBy(() -> svc.upload(job.getId(), r.j("[{\"externalId\":\"x\",\"payload\":{}},{\"externalId\":\"x\",\"payload\":{}}]")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("duplicate externalId");
        var ok = svc.upload(job.getId(), r.j("[{\"payload\":{\"text\":\"a\"}},{\"payload\":{\"text\":\"b\"}}]"));
        assertThat(ok).hasSize(2);
    }
}
