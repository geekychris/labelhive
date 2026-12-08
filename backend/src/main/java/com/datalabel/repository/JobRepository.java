package com.datalabel.repository;

import com.datalabel.domain.Job;
import com.datalabel.domain.JobStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface JobRepository extends JpaRepository<Job, Long> {
    /**
     * Takes the next per-job judgment sequence number. The UPDATE locks the job row until the caller's transaction
     * commits, so sequence order equals commit order: a reader that has seen seq N can never later see a smaller one.
     * Call {@link #currentJudgmentSeq} afterwards in the same transaction.
     */
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query(value = "update job set judgment_seq = judgment_seq + 1 where id = :id", nativeQuery = true)
    int bumpJudgmentSeq(@org.springframework.data.repository.query.Param("id") Long id);

    @org.springframework.data.jpa.repository.Query(value = "select judgment_seq from job where id = :id", nativeQuery = true)
    Long currentJudgmentSeq(@org.springframework.data.repository.query.Param("id") Long id);

    List<Job> findByStatus(JobStatus status);
    boolean existsByName(String name);
}
