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
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A light FACE_IDENTIFY job (1 judgment, no gold, cadence 0) against a real Postgres (Testcontainers; skipped
 * without Docker, runs in CI): no gold needed, one answer completes an item, the {@code since} feed pages every
 * judgment exactly once under concurrent answers, and archive-by-external-id stops serving items.
 */
@SpringBootTest
@EnabledIf(value = "com.datalabel.service.LightJobIT#dockerAvailable", disabledReason = "needs Docker")
class LightJobIT {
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
    @Autowired TaskFeedService taskFeed;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach void reset() {
        trusts.deleteAll(); units.deleteAll(); jobs.deleteAll(); users.deleteAll();
    }

    JsonNode j(String s) { try { return mapper.readTree(s); } catch (Exception e) { throw new RuntimeException(e); } }

    Job lightJob() {
        return jobService.create(Job.builder().name("faces").templateType(TemplateType.FACE_IDENTIFY)
                .templateConfig(j("{\"allowNewName\":true,\"extraChoices\":[\"different_people\",\"not_a_face\"],\"maxImages\":12}"))
                .goldCadence(0).minJudgments(1).maxJudgments(1).build());
    }

    void importItems(Job job, int n) {
        StringBuilder sb = new StringBuilder("{\"units\":[");
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(',');
            sb.append("{\"externalId\":\"photo-").append(i).append("\",\"payload\":{\"images\":[\"https://x.test/").append(i)
              .append(".jpg\"],\"candidates\":[{\"id\":\"p1\",\"name\":\"Ada\"},{\"id\":\"p2\",\"name\":\"Grace\"}]}}");
        }
        var res = unitService.bulkImport(job.getId(), j(sb.append("]}").toString()));
        assertThat(res).containsEntry("created", n);
        assertThat((List<?>) res.get("errors")).isEmpty();
    }

    AppUser worker(String name) { return users.save(AppUser.builder().username(name).role(Role.WORKER).passwordHash(enc.encode("x")).build()); }

    Unit unitOf(Job job, String ext) { return units.findByJobIdAndExternalIdIn(job.getId(), List.of(ext)).get(0); }

    @SuppressWarnings("unchecked") static List<Map<String, Object>> rows(Map<String, Object> page) { return (List<Map<String, Object>>) page.get("judgments"); }

    @Test void lightJobNeedsNoGoldAndOneAnswerCompletesAnItem() {
        Job job = lightJob();
        importItems(job, 3);
        AppUser w = worker("w1");

        assertThat(taskFeed.nextPageFor(job.getId(), w.getId(), 5)).hasSize(3);          // served with no gold anywhere
        Unit u = unitOf(job, "photo-0");
        judgmentService.submit(u.getId(), w.getId(), j("{\"candidateId\":\"p1\"}"), 900);

        assertThat(units.findById(u.getId()).orElseThrow().getStatus()).isEqualTo(UnitStatus.COMPLETED);
        assertThat(taskFeed.nextPageFor(job.getId(), w.getId(), 5)).hasSize(2);
        assertThat(trusts.findAll()).isEmpty();                                           // no quarantine bookkeeping
        assertThatThrownBy(() -> judgmentService.submit(u.getId(), worker("w2").getId(), j("{\"skip\":true}"), 1))
                .isInstanceOf(IllegalStateException.class);                               // already answered
        assertThatThrownBy(() -> judgmentService.submit(unitOf(job, "photo-1").getId(), w.getId(), j("{\"candidateId\":\"nope\"}"), 1))
                .isInstanceOf(IllegalArgumentException.class);                            // not a candidate of this item
        var page = feed.feed(job.getId(), "", null);
        assertThat(rows(page)).hasSize(1);
        assertThat(rows(page).get(0)).containsEntry("external_id", "photo-0").containsEntry("worker_username", "w1");
    }

    @Test void twoWorkersRacingForOneItemOnlyOneWins() throws Exception {
        Job job = lightJob();
        importItems(job, 1);
        Long unit = unitOf(job, "photo-0").getId();
        AppUser a = worker("a"), b = worker("b");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Boolean>> fs = new ArrayList<>();
        for (AppUser w : List.of(a, b)) fs.add(pool.submit(() -> {
            go.await();
            try { judgmentService.submit(unit, w.getId(), j("{\"candidateId\":\"p2\"}"), 1); return true; }
            catch (IllegalStateException e) { return false; }
        }));
        go.countDown();
        int wins = 0;
        for (var f : fs) if (f.get(30, TimeUnit.SECONDS)) wins++;
        pool.shutdown();
        assertThat(wins).isEqualTo(1);
        assertThat(judgments.countByUnitId(unit)).isEqualTo(1);
    }

    @Test void feedPagesEveryJudgmentExactlyOnceWhileWorkersAnswerConcurrently() throws Exception {
        Job job = lightJob();
        final int items = 60, workers = 6;
        importItems(job, items);
        List<AppUser> ws = new ArrayList<>();
        for (int i = 0; i < workers; i++) ws.add(worker("w" + i));
        List<Long> unitIds = new ArrayList<>();
        for (int i = 0; i < items; i++) unitIds.add(unitOf(job, "photo-" + i).getId());

        AtomicBoolean done = new AtomicBoolean(false);
        List<Long> seen = new ArrayList<>();
        Thread poller = new Thread(() -> {
            String cursor = "";
            while (true) {
                boolean finishing = done.get();                       // read first: one last full pass after writers stop
                var page = feed.feed(job.getId(), cursor, 3);
                for (var r : rows(page)) seen.add(Long.parseLong((String) r.get("cursor")));
                cursor = (String) page.get("next_cursor");
                if (rows(page).isEmpty() && finishing) break;
            }
        });
        poller.start();
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        List<Future<?>> fs = new ArrayList<>();
        for (int w = 0; w < workers; w++) {
            final AppUser me = ws.get(w); final int off = w;
            fs.add(pool.submit(() -> {
                for (int i = off; i < items; i += workers) judgmentService.submit(unitIds.get(i), me.getId(), j("{\"candidateId\":\"p1\"}"), 1);
            }));
        }
        for (var f : fs) f.get(60, TimeUnit.SECONDS);
        pool.shutdown();
        done.set(true);
        poller.join(30_000);

        assertThat(seen).hasSize(items).doesNotHaveDuplicates();
        assertThat(seen).isSorted();                                  // strictly increasing: commit order
        assertThat(seen).containsExactlyElementsOf(java.util.stream.LongStream.rangeClosed(1, items).boxed().toList());   // no gaps
        assertThat(jdbc.queryForObject("select judgment_seq from job where id = ?", Long.class, job.getId())).isEqualTo((long) items);
    }

    @Test void archiveByExternalIdStopsServingAndIsIdempotent() {
        Job job = lightJob();
        importItems(job, 3);
        AppUser w = worker("w1");
        Unit answered = unitOf(job, "photo-0");
        judgmentService.submit(answered.getId(), w.getId(), j("{\"newName\":\"Linus\"}"), 1);

        var first = unitService.archiveByExternalIds(job.getId(), j("{\"externalIds\":[\"photo-1\",\"photo-0\",\"ghost\"]}"));
        assertThat(first).containsEntry("archived", 2).containsEntry("alreadyArchived", 0);
        assertThat(first.get("notFound")).isEqualTo(List.of("ghost"));

        assertThat(taskFeed.nextPageFor(job.getId(), worker("w2").getId(), 10)).extracting(Unit::getExternalId).containsExactly("photo-2");
        Long archivedId = unitOf(job, "photo-1").getId();
        assertThatThrownBy(() -> judgmentService.submit(archivedId, w.getId(), j("{\"skip\":true}"), 1))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("archived");
        assertThat(rows(feed.feed(job.getId(), "", null))).hasSize(1);                  // the earlier judgment is still reported

        var second = unitService.archiveByExternalIds(job.getId(), j("{\"externalIds\":[\"photo-1\",\"photo-0\"]}"));
        assertThat(second).containsEntry("archived", 0).containsEntry("alreadyArchived", 2);
    }
}
