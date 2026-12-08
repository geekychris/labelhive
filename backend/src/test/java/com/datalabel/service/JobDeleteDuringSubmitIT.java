package com.datalabel.service;

import com.datalabel.domain.*;
import org.junit.jupiter.api.Test;

import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Submit locks unit then job; a delete used to lock job then units (the cascade). A holds the unit lock, B starts the
 * delete, then A submits (which needs the job row). Without the fix B holds the job row and waits for the unit: deadlock.
 * With it B waits on the unit first, A commits, then B deletes.
 */
@org.junit.jupiter.api.condition.EnabledIf(value = "com.datalabel.service.Survey14ITBase#dockerAvailable", disabledReason = "needs Docker")
class JobDeleteDuringSubmitIT extends Survey14ITBase {
    @Test void deleteDuringAnInFlightSubmitFinishesWithoutADeadlock() throws Exception {
        Job job = lightJob("a");
        Long unitId = unit(job.getId(), "a").getId();
        AppUser w = worker("w");

        CountDownLatch locked = new CountDownLatch(1), proceed = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<?> submit = pool.submit(() -> tx.executeWithoutResult(st -> {
            units.lockForUpdate(unitId);
            locked.countDown();
            try { if (!proceed.await(60, TimeUnit.SECONDS)) throw new IllegalStateException("never released"); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            judgmentService.submit(unitId, w.getId(), j("{\"choice\":\"not_a_face\"}"), 1);
        }));
        assertThat(locked.await(30, TimeUnit.SECONDS)).isTrue();
        Future<?> delete = pool.submit(() -> jobService.delete(job.getId()));
        Thread.sleep(1500);
        assertThat(delete.isDone()).as("delete waits for the in-flight submit's unit lock").isFalse();
        proceed.countDown();

        submit.get(30, TimeUnit.SECONDS);   // a deadlock would surface here as a failure of one of the two
        delete.get(30, TimeUnit.SECONDS);
        pool.shutdown();
        assertThat(jobs.findById(job.getId())).isEmpty();
        assertThat(units.countByJobId(job.getId())).isZero();
    }
}
