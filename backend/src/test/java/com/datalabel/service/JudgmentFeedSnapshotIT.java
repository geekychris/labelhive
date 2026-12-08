package com.datalabel.service;

import com.datalabel.domain.*;
import com.datalabel.repository.*;
import com.datalabel.sdk.TemplateType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

/**
 * The feed reads judgments and tombstones with two queries, each with its own READ COMMITTED snapshot. Deterministic
 * reproduction of the skip: after the judgment query has run, judgment 2 and tombstone 3 commit (a hook on the second
 * query). Without the {@code seq <= current} bound the tombstone query returns 3, the page ends at cursor 3, and
 * judgment 2 is never delivered. With it, page 1 stops at 1 and page 2 delivers judgment 2 then tombstone 3.
 * (Testcontainers; skipped without Docker, runs in CI.)
 */
@SpringBootTest
@EnabledIf(value = "com.datalabel.service.JudgmentFeedSnapshotIT#dockerAvailable", disabledReason = "needs Docker")
class JudgmentFeedSnapshotIT {
    static boolean dockerAvailable() { return DockerClientFactory.instance().isDockerAvailable(); }

    private static final PostgreSQLContainer<?> PG;
    static {
        if (DockerClientFactory.instance().isDockerAvailable()) {
            PG = new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("datalabel").withUsername("datalabel")
                    .withPassword(UUID.randomUUID().toString());
            PG.start();
        } else PG = null;
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("datalabel.oidc.issuer", () -> "https://auth.example.test");
        r.add("datalabel.oidc.client-secret", () -> "test-only-not-a-secret");
        r.add("datalabel.oidc.client-id", () -> "labelhive-test");
        r.add("spring.datasource.url", PG::getJdbcUrl);
        r.add("spring.datasource.username", PG::getUsername);
        r.add("spring.datasource.password", PG::getPassword);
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
    @Autowired JudgmentTombstones tombstones;
    @MockitoSpyBean JudgmentTombstoneRepository tombstoneRepo;

    @BeforeEach void reset() { tombstoneRepo.deleteAll(); trusts.deleteAll(); units.deleteAll(); jobs.deleteAll(); users.deleteAll(); }

    JsonNode j(String s) { try { return mapper.readTree(s); } catch (Exception e) { throw new RuntimeException(e); } }

    AppUser worker(String name) { return users.save(AppUser.builder().username(name).role(Role.WORKER).passwordHash(enc.encode("x")).build()); }

    @SuppressWarnings("unchecked") static List<Map<String, Object>> rows(Map<String, Object> page) { return (List<Map<String, Object>>) page.get("judgments"); }

    @Test void aJudgmentCommittingBetweenTheTwoReadsIsNotSkipped() throws Exception {
        Job job = jobService.create(Job.builder().name("snap").templateType(TemplateType.FACE_IDENTIFY).templateConfig(j("{}"))
                .goldCadence(0).minJudgments(1).maxJudgments(1).build());
        unitService.bulkImport(job.getId(), j("{\"units\":["
                + "{\"externalId\":\"a\",\"payload\":{\"images\":[\"u\"]}},{\"externalId\":\"b\",\"payload\":{\"images\":[\"u\"]}}]}"));
        Long unitA = units.findByJobIdAndExternalIdIn(job.getId(), List.of("a")).get(0).getId();
        Long unitB = units.findByJobIdAndExternalIdIn(job.getId(), List.of("b")).get(0).getId();
        AppUser wa = worker("wa"), wb = worker("wb");
        Judgment first = judgmentService.submit(unitA, wa.getId(), j("{\"choice\":\"not_a_face\"}"), 1);   // seq 1
        assertThat(first.getSeq()).isEqualTo(1L);

        TransactionTemplate separate = new TransactionTemplate(tx.getTransactionManager());
        separate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        java.util.concurrent.atomic.AtomicBoolean fired = new java.util.concurrent.atomic.AtomicBoolean();
        doAnswer(inv -> {
            if (fired.compareAndSet(false, true)) {
                separate.executeWithoutResult(st -> {
                    judgmentService.submit(unitB, wb.getId(), j("{\"choice\":\"not_a_face\"}"), 1);   // seq 2
                    tombstones.record(job.getId(), List.of(Judgment.builder().id(424242L).unitId(unitA).seq(1L).build()));   // seq 3
                });
            }
            return inv.callRealMethod();
        }).when(tombstoneRepo).findByJobIdAndSeqGreaterThanAndSeqLessThanEqualOrderBySeqAsc(any(), any(), any(), any());

        var page1 = feed.feed(job.getId(), "", null);
        assertThat(fired).isTrue();
        assertThat(rows(page1)).extracting(r -> r.get("cursor")).containsExactly("1");
        assertThat(page1.get("next_cursor")).isEqualTo("1");

        var page2 = feed.feed(job.getId(), (String) page1.get("next_cursor"), null);
        assertThat(rows(page2)).extracting(r -> r.get("cursor")).containsExactly("2", "3");
        assertThat(rows(page2).get(0)).containsEntry("external_id", "b");
        assertThat(rows(page2).get(1)).containsEntry("deleted", true).containsEntry("judgment_id", 424242L);
        assertThat(page2.get("next_cursor")).isEqualTo("3");
    }
}
