package com.datalabel.service;

import com.datalabel.domain.*;
import com.datalabel.repository.*;
import com.datalabel.sdk.TemplateType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Deterministic version of the ordering guarantee (SPRING_DATASOURCE_URL or Testcontainers).
 * Transaction A takes the job's seq and inserts, then holds its transaction open. Submit B (another thread, another
 * unit, same job) must block on the job row lock, the feed must show neither, and after A commits the feed must show
 * A then B with consecutive seq. A reader that had seen B first could otherwise move its cursor past A for good.
 */
@SpringBootTest
class JudgmentFeedOrderingIT {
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
    @Autowired WorkerTrustRepository trusts;
    @Autowired JudgmentRepository judgments;
    @Autowired PasswordEncoder enc;
    @Autowired JobService jobService;
    @Autowired UnitService unitService;
    @Autowired JudgmentService judgmentService;
    @Autowired JudgmentFeedService feed;
    @Autowired TransactionTemplate tx;

    @BeforeEach void reset() { trusts.deleteAll(); units.deleteAll(); jobs.deleteAll(); users.deleteAll(); }

    JsonNode j(String s) { try { return mapper.readTree(s); } catch (Exception e) { throw new RuntimeException(e); } }

    AppUser worker(String name) { return users.save(AppUser.builder().username(name).role(Role.WORKER).passwordHash(enc.encode("x")).build()); }

    @SuppressWarnings("unchecked") static List<Map<String, Object>> rows(Map<String, Object> page) { return (List<Map<String, Object>>) page.get("judgments"); }

    @Test void aLateCommitCannotBeOvertakenByALaterSubmit() throws Exception {
        Job job = jobService.create(Job.builder().name("order").templateType(TemplateType.FACE_IDENTIFY).templateConfig(j("{}"))
                .goldCadence(0).minJudgments(1).maxJudgments(1).build());
        unitService.bulkImport(job.getId(), j("{\"units\":["
                + "{\"externalId\":\"a\",\"payload\":{\"images\":[\"u\"]}},{\"externalId\":\"b\",\"payload\":{\"images\":[\"u\"]}}]}"));
        Long unitA = units.findByJobIdAndExternalIdIn(job.getId(), List.of("a")).get(0).getId();
        Long unitB = units.findByJobIdAndExternalIdIn(job.getId(), List.of("b")).get(0).getId();
        AppUser wa = worker("wa"), wb = worker("wb");

        CountDownLatch aInserted = new CountDownLatch(1), releaseA = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<?> a = pool.submit(() -> tx.executeWithoutResult(st -> {
            jobs.bumpJudgmentSeq(job.getId());
            Long seq = jobs.currentJudgmentSeq(job.getId());
            judgments.saveAndFlush(Judgment.builder().unitId(unitA).userId(wa.getId()).jobId(job.getId()).seq(seq)
                    .answer(j("{\"choice\":\"not_a_face\"}")).build());
            aInserted.countDown();
            try { if (!releaseA.await(60, TimeUnit.SECONDS)) throw new IllegalStateException("A was never released"); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }));
        assertThat(aInserted.await(30, TimeUnit.SECONDS)).isTrue();

        Future<Judgment> b = pool.submit(() -> judgmentService.submit(unitB, wb.getId(), j("{\"choice\":\"not_a_face\"}"), 1));
        Thread.sleep(1500);
        assertThat(b.isDone()).as("B waits for A's job lock").isFalse();
        assertThat(rows(feed.feed(job.getId(), "", null))).as("neither is visible before A commits").isEmpty();

        releaseA.countDown();
        a.get(30, TimeUnit.SECONDS);
        b.get(30, TimeUnit.SECONDS);
        pool.shutdown();

        var out = rows(feed.feed(job.getId(), "", null));
        assertThat(out).hasSize(2);
        assertThat(out.get(0)).containsEntry("external_id", "a").containsEntry("cursor", "1");
        assertThat(out.get(1)).containsEntry("external_id", "b").containsEntry("cursor", "2");
    }
}
