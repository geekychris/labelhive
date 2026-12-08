package com.datalabel.service;

import com.datalabel.domain.*;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;

/** A bulk import of a changed payload must never write an old status over a concurrent archive, in either order. */
@org.junit.jupiter.api.condition.EnabledIf(value = "com.datalabel.service.Survey14ITBase#dockerAvailable", disabledReason = "needs Docker")
class ArchiveRaceBulkImportIT extends Survey14ITBase {
    static final String CHANGED = "{\"units\":[{\"externalId\":\"a\",\"payload\":{\"images\":[\"changed\"]}}]}";

    @Test void archiveCommittedBeforeTheImportWins() {
        Job job = lightJob("a");
        unitService.archiveByExternalIds(job.getId(), j("{\"externalIds\":[\"a\"]}"));
        var out = unitService.bulkImport(job.getId(), j(CHANGED));
        assertThat(out).containsEntry("archived", 1).containsEntry("updated", 0);
        Unit u = unit(job.getId(), "a");
        assertThat(u.getStatus()).isEqualTo(UnitStatus.ARCHIVED);
        assertThat(u.getPayload().toString()).contains("\"u\"").doesNotContain("changed");
    }

    @Test void archiveCommittedWhileTheImportWaitsForTheRowWins() throws Exception {
        Job job = lightJob("a");
        Long id = unit(job.getId(), "a").getId();
        CountDownLatch locked = new CountDownLatch(1), release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        // A: holds the row, archives it, commits after the import has started waiting.
        Future<?> archive = pool.submit(() -> tx.executeWithoutResult(st -> {
            units.lockForUpdate(id);
            locked.countDown();
            try { if (!release.await(60, TimeUnit.SECONDS)) throw new IllegalStateException("never released"); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            units.archiveByIds(job.getId(), List.of(id));
        }));
        assertThat(locked.await(30, TimeUnit.SECONDS)).isTrue();
        Future<java.util.Map<String, Object>> imp = pool.submit(() -> unitService.bulkImport(job.getId(), j(CHANGED)));
        Thread.sleep(1500);
        assertThat(imp.isDone()).as("the import waits for the row lock").isFalse();
        release.countDown();
        archive.get(30, TimeUnit.SECONDS);
        assertThat(imp.get(30, TimeUnit.SECONDS)).containsEntry("archived", 1);
        pool.shutdown();
        Unit u = unit(job.getId(), "a");
        assertThat(u.getStatus()).isEqualTo(UnitStatus.ARCHIVED);
        assertThat(u.getPayload().toString()).doesNotContain("changed");
    }

    @Test void importCommittedFirstThenArchiveStaysArchived() throws Exception {
        Job job = lightJob("a");
        Long id = unit(job.getId(), "a").getId();
        CountDownLatch inside = new CountDownLatch(1), release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<?> imp = pool.submit(() -> tx.executeWithoutResult(st -> {
            unitService.bulkImport(job.getId(), j(CHANGED));
            inside.countDown();
            try { if (!release.await(60, TimeUnit.SECONDS)) throw new IllegalStateException("never released"); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }));
        assertThat(inside.await(30, TimeUnit.SECONDS)).isTrue();
        Future<?> archive = pool.submit(() -> unitService.archiveByExternalIds(job.getId(), j("{\"externalIds\":[\"a\"]}")));
        Thread.sleep(1500);
        assertThat(archive.isDone()).isFalse();
        release.countDown();
        imp.get(30, TimeUnit.SECONDS);
        archive.get(30, TimeUnit.SECONDS);
        pool.shutdown();
        assertThat(units.findById(id).orElseThrow().getStatus()).isEqualTo(UnitStatus.ARCHIVED);
    }
}
