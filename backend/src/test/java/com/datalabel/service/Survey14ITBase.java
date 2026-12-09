package com.datalabel.service;

import com.datalabel.domain.*;
import com.datalabel.repository.*;
import com.datalabel.sdk.TemplateType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;

/**
 * Shared Postgres (SPRING_DATASOURCE_URL or Testcontainers, a fresh schema per class; see PostgresTestSupport) and helpers for the
 * SURVEY-14 integration tests: one light FACE_IDENTIFY job per test, units "a", "b", ..., and workers.
 */
@SpringBootTest
abstract class Survey14ITBase {
    private static final PostgresTestSupport.DbHandle DB = PostgresTestSupport.newSchema();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("datalabel.oidc.issuer", () -> "https://auth.example.test");
        r.add("datalabel.oidc.client-secret", () -> "test-only-not-a-secret");
        r.add("datalabel.oidc.client-id", () -> "labelhive-test");
        DB.springProps(r);
    }

    @Autowired ObjectMapper mapper;
    @Autowired AppUserRepository users;
    @Autowired JobRepository jobs;
    @Autowired UnitRepository units;
    @Autowired UnitSkipRepository skips;
    @Autowired WorkerTrustRepository trusts;
    @Autowired JudgmentRepository judgments;
    @Autowired PasswordEncoder enc;
    @Autowired JobService jobService;
    @Autowired UnitService unitService;
    @Autowired JudgmentService judgmentService;
    @Autowired WorkerOpsService workerOps;
    @Autowired ResultsService results;
    @Autowired TransactionTemplate tx;

    @BeforeEach void reset() { skips.deleteAll(); judgments.deleteAll(); trusts.deleteAll(); units.deleteAll(); jobs.deleteAll(); users.deleteAll(); }

    JsonNode j(String s) { try { return mapper.readTree(s); } catch (Exception e) { throw new RuntimeException(e); } }

    AppUser worker(String name) { return users.save(AppUser.builder().username(name).role(Role.WORKER).passwordHash(enc.encode("x")).build()); }

    Job lightJob(String... externalIds) {
        Job job = jobService.create(Job.builder().name("s14").templateType(TemplateType.FACE_IDENTIFY).templateConfig(j("{}"))
                .goldCadence(0).minJudgments(1).maxJudgments(1).build());
        importUnits(job.getId(), "{\"images\":[\"u\"]}", externalIds);
        return job;
    }

    void importUnits(Long jobId, String payload, String... externalIds) {
        StringBuilder sb = new StringBuilder("{\"units\":[");
        for (int i = 0; i < externalIds.length; i++)
            sb.append(i == 0 ? "" : ",").append("{\"externalId\":\"").append(externalIds[i]).append("\",\"payload\":").append(payload).append('}');
        unitService.bulkImport(jobId, j(sb.append("]}").toString()));
    }

    Unit unit(Long jobId, String ext) { return units.findByJobIdAndExternalIdIn(jobId, List.of(ext)).get(0); }

    void skip(Long unitId, Long userId) { tx.executeWithoutResult(s -> skips.record(unitId, userId)); }
}
