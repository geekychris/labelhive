package com.datalabel.repository;

import com.datalabel.domain.UnitSkip;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UnitSkipRepository extends JpaRepository<UnitSkip, UnitSkip.Key> {
    /** Idempotent: a second skip of the same unit by the same worker is a no-op. */
    @Modifying
    @Query(value = "insert into unit_skip (unit_id, user_id) values (:unitId, :userId) on conflict do nothing", nativeQuery = true)
    int record(@Param("unitId") Long unitId, @Param("userId") Long userId);

    /** Removes a worker's skips on every unit of a job. Returns rows deleted. */
    @Modifying
    @Query(value = "delete from unit_skip where user_id = :userId and unit_id in (select id from unit where job_id = :jobId)",
            nativeQuery = true)
    int deleteByUserAndJob(@Param("userId") Long userId, @Param("jobId") Long jobId);
}
