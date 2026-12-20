package com.datalabel.service;

import com.datalabel.domain.*;
import com.datalabel.repository.AppUserRepository;
import com.datalabel.repository.JobRepository;
import com.datalabel.repository.UnitConcernRepository;
import com.datalabel.repository.UnitRepository;
import com.datalabel.repository.WorkerTrustRepository;
import com.datalabel.sdk.TemplateType;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Full end-to-end submit-and-quarantine flow against a real Postgres: the one in
 * {@code SPRING_DATASOURCE_URL} when set (e.g. pg-dev-up), otherwise a Testcontainer.
 * Each run gets a fresh schema; with neither available the test fails (see {@link PostgresTestSupport}).
 */
@SpringBootTest
class EndToEndIT {

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        // The OIDC client is configured but never contacted by these service-level tests.
        r.add("datalabel.oidc.issuer", () -> "https://auth.example.test");
        r.add("datalabel.oidc.client-secret", () -> "test-only-not-a-secret");
        r.add("datalabel.oidc.client-id", () -> "labelhive-test");
        PostgresTestSupport.newSchema().springProps(r);
    }

    @Autowired ObjectMapper mapper;
    @Autowired AppUserRepository users;
    @Autowired JobRepository jobs;
    @Autowired UnitRepository units;
    @Autowired UnitConcernRepository concerns;
    @Autowired WorkerTrustRepository trusts;
    @Autowired PasswordEncoder enc;
    @Autowired JobService jobService;
    @Autowired UnitService unitService;
    @Autowired JudgmentService judgmentService;
    @Autowired AgreementService agreementService;
    @Autowired TaskFeedService feedService;

    @BeforeEach void reset() {
        concerns.deleteAll();
        trusts.deleteAll();
        units.deleteAll();
        jobs.deleteAll();
        users.deleteAll();
    }

    @Test void wholeFlowQuarantinesBadWorker() throws Exception {
        var admin = users.save(AppUser.builder().username("admin").role(Role.ADMIN).passwordHash(enc.encode("x")).build());
        var w     = users.save(AppUser.builder().username("worker").role(Role.WORKER).passwordHash(enc.encode("x")).build());

        var job = jobService.create(Job.builder()
                .name("test")
                .templateType(TemplateType.MULTIPLE_CHOICE)
                .templateConfig(mapper.readTree("{\"choices\":[\"yes\",\"no\"]}"))
                .goldCadence(1)
                .tasksPerPage(1)
                .minJudgments(3)
                .trustFloor(new BigDecimal("0.700"))
                .promoteAgreementMin(new BigDecimal("0.900"))
                .status(JobStatus.ACTIVE)
                .createdBy(admin.getId())
                .build());

        var batch = mapper.createArrayNode();
        for (int i = 0; i < 6; i++) {
            var n = mapper.createObjectNode();
            n.set("payload", mapper.createObjectNode().put("text", "q" + i));
            n.set("goldAnswer", mapper.createObjectNode().put("choice", "yes"));
            batch.add(n);
        }
        var created = unitService.upload(job.getId(), batch);

        for (Unit u : created) {
            judgmentService.submit(u.getId(), w.getId(),
                    mapper.createObjectNode().put("choice", "no"), 100);
        }

        var trust = trusts.findByUserIdAndJobId(w.getId(), job.getId()).orElseThrow();
        assertThat(trust.getGoldAttempts()).isEqualTo(6);
        assertThat(trust.getGoldCorrect()).isZero();
        assertThat(trust.getStatus()).isEqualTo(TrustStatus.QUARANTINED);

        var report = agreementService.jobReport(job.getId());
        assertThat(report.get("goldUnits")).isEqualTo(6L);

        var mistakes = agreementService.goldMistakes(job.getId(), w.getId());
        assertThat(mistakes).hasSize(6);
    }

    @Test void autoPromotionLiftsHighAgreementUnitsToGold() throws Exception {
        var admin = users.save(AppUser.builder().username("admin2").role(Role.ADMIN).passwordHash(enc.encode("x")).build());
        var w1    = users.save(AppUser.builder().username("w1").role(Role.WORKER).passwordHash(enc.encode("x")).build());
        var w2    = users.save(AppUser.builder().username("w2").role(Role.WORKER).passwordHash(enc.encode("x")).build());
        var w3    = users.save(AppUser.builder().username("w3").role(Role.WORKER).passwordHash(enc.encode("x")).build());

        var job = jobService.create(Job.builder()
                .name("auto-promote")
                .templateType(TemplateType.MULTIPLE_CHOICE)
                .templateConfig(mapper.readTree("{\"choices\":[\"yes\",\"no\"]}"))
                .goldCadence(99)
                .tasksPerPage(1)
                .minJudgments(3)
                .trustFloor(new BigDecimal("0.700"))
                .promoteAgreementMin(new BigDecimal("0.900"))
                .autoPromoteToGold(true)
                .status(JobStatus.ACTIVE)
                .createdBy(admin.getId())
                .build());

        // One non-gold unit, three workers all answer "yes".
        var batch = mapper.createArrayNode();
        var n = mapper.createObjectNode();
        n.set("payload", mapper.createObjectNode().put("text", "promote me"));
        batch.add(n);
        var created = unitService.upload(job.getId(), batch);
        Unit u = created.get(0);

        judgmentService.submit(u.getId(), w1.getId(), mapper.createObjectNode().put("choice", "yes"), 100);
        judgmentService.submit(u.getId(), w2.getId(), mapper.createObjectNode().put("choice", "yes"), 100);
        judgmentService.submit(u.getId(), w3.getId(), mapper.createObjectNode().put("choice", "yes"), 100);

        Unit reloaded = units.findById(u.getId()).orElseThrow();
        assertThat(reloaded.isGold()).isTrue();
        assertThat(reloaded.getSource()).isEqualTo(UnitSource.PROMOTED);
        assertThat(reloaded.getGoldAnswer().get("choice").asText()).isEqualTo("yes");
        assertThat(reloaded.getGoldExplanation()).contains("Auto-promoted");
    }

    @Test void flaggedUnitDropsOutOfWorkerFeedUntilConcernResolved() throws Exception {
        // Without this guard, the same flagged image loops back as the next task
        // since no judgment was filed and the feed only excludes already-judged units.
        var admin = users.save(AppUser.builder().username("admin3").role(Role.ADMIN).passwordHash(enc.encode("x")).build());
        var w     = users.save(AppUser.builder().username("flagger").role(Role.WORKER).passwordHash(enc.encode("x")).build());

        var job = jobService.create(Job.builder()
                .name("flag-feed")
                .templateType(TemplateType.MULTIPLE_CHOICE)
                .templateConfig(mapper.readTree("{\"choices\":[\"yes\",\"no\"]}"))
                .goldCadence(1)
                .tasksPerPage(1)
                .minJudgments(3)
                .trustFloor(new BigDecimal("0.700"))
                .promoteAgreementMin(new BigDecimal("0.900"))
                .status(JobStatus.ACTIVE)
                .createdBy(admin.getId())
                .build());

        // Two gold + two non-gold so both feed pools are exercised.
        var batch = mapper.createArrayNode();
        for (int i = 0; i < 2; i++) {
            var n = mapper.createObjectNode();
            n.set("payload", mapper.createObjectNode().put("text", "g" + i));
            n.set("goldAnswer", mapper.createObjectNode().put("choice", "yes"));
            batch.add(n);
        }
        for (int i = 0; i < 2; i++) {
            var n = mapper.createObjectNode();
            n.set("payload", mapper.createObjectNode().put("text", "ng" + i));
            batch.add(n);
        }
        var created = unitService.upload(job.getId(), batch);

        // Pick one gold and one non-gold to flag.
        Unit flaggedGold    = created.stream().filter(u -> u.getGoldAnswer() != null).findFirst().orElseThrow();
        Unit flaggedNonGold = created.stream().filter(u -> u.getGoldAnswer() == null).findFirst().orElseThrow();

        concerns.save(UnitConcern.builder()
                .unitId(flaggedGold.getId()).raisedByUserId(w.getId())
                .body("looks wrong").status(ConcernStatus.OPEN).build());
        concerns.save(UnitConcern.builder()
                .unitId(flaggedNonGold.getId()).raisedByUserId(w.getId())
                .body("looks wrong").status(ConcernStatus.OPEN).build());

        // Hit the feed many times — the flagged units must never come back.
        for (int i = 0; i < 30; i++) {
            var page = feedService.nextPageFor(job.getId(), w.getId(), 1);
            for (Unit u : page) {
                assertThat(u.getId()).isNotEqualTo(flaggedGold.getId());
                assertThat(u.getId()).isNotEqualTo(flaggedNonGold.getId());
            }
        }

        // A *different* worker still sees those units — concerns are per-worker.
        var w2 = users.save(AppUser.builder().username("other").role(Role.WORKER).passwordHash(enc.encode("x")).build());
        boolean sawFlaggedGold = false;
        for (int i = 0; i < 50 && !sawFlaggedGold; i++) {
            var page = feedService.nextPageFor(job.getId(), w2.getId(), 1);
            sawFlaggedGold = page.stream().anyMatch(u -> u.getId().equals(flaggedGold.getId()));
        }
        assertThat(sawFlaggedGold).isTrue();
    }
}
