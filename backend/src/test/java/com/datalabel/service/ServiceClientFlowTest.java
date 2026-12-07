package com.datalabel.service;

import com.datalabel.domain.Job;
import com.datalabel.domain.Unit;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the survey app does, through the service layer: create a job per preset, bulk-import items, workers
 * judge, read results. Pins the JSON field names the survey app parses.
 */
class ServiceClientFlowTest {
    InMemoryRepos r = new InMemoryRepos();

    JsonNode tree(Object o) { return r.m.valueToTree(o); }

    Job create(String type, String config) {
        Job job = new Job();
        job.setName("survey"); job.setTemplateType(type); job.setTemplateConfig(r.j(config));
        job.setMinJudgments(2); job.setCreatedByTokenId(9L);
        return r.jobService().create(job);
    }

    @Test void everyPresetShapeRunsEndToEnd() {
        String[][] presets = {
                {"MULTIPLE_CHOICE", "{\"choices\":[\"positive\",\"neutral\",\"negative\",\"mixed\"]}", "{\"choice\":\"positive\"}"},
                {"MULTIPLE_CHOICE", "{\"choices\":[\"price\",\"service\"],\"allowMultiple\":true}", "{\"choices\":[\"price\"]}"},
                {"FREE_TEXT", "{}", "{\"text\":\"a summary\"}"},
        };
        for (String[] p : presets) {
            Job job = create(p[0], p[1]);
            var imp = r.unitService().bulkImport(job.getId(), r.j(
                    "{\"units\":[{\"externalId\":\"lbl-1\",\"payload\":{\"text\":\"great\",\"question\":\"Q\"}}]}"));
            assertThat(imp).containsEntry("created", 1);
            Unit u = r.units.values().stream().filter(x -> x.getJobId().equals(job.getId())).findFirst().orElseThrow();
            r.judge(u, 1, p[2], null);
            r.judge(u, 2, p[2], null);

            JsonNode res = tree(r.resultsService().results(job.getId(), null, null));
            assertThat(res.at("/progress/totalUnits").asInt()).isEqualTo(1);
            assertThat(res.at("/summary/completed").asBoolean()).isTrue();
            JsonNode item = res.at("/items/0");
            assertThat(item.path("externalId").asText()).isEqualTo("lbl-1");
            assertThat(item.path("consensus")).isEqualTo(r.j(p[2]));
            assertThat(item.path("agreement").asDouble()).isEqualTo(1.0);
            assertThat(item.has("judgmentCount")).isTrue();
            assertThat(res.has("nextCursor")).isTrue();
            assertThat(res.at("/summary").has("goldAccuracy")).isTrue();
        }
    }

    @Test void spanPresetJobIsAccepted() {
        Job job = create("SPAN_ANNOTATION", "{\"labels\":[\"issue\"]}");
        assertThat(job.getCreatedByTokenId()).isEqualTo(9L);
        assertThat(r.unitService().bulkImport(job.getId(), r.j(
                "{\"units\":[{\"externalId\":\"s1\",\"payload\":{\"text\":\"slow delivery\"}}]}"))).containsEntry("created", 1);
    }

    @Test void jobSerializationExposesIdAndStatusForTheClient() {
        Job job = create("FREE_TEXT", "{}");
        JsonNode json = tree(job);
        assertThat(json.has("id")).isTrue();
        assertThat(json.path("status").asText()).isEqualTo("ACTIVE");
        assertThat(json.path("minJudgments").asInt()).isEqualTo(2);
    }
}
