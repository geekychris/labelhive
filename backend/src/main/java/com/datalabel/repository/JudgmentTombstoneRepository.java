package com.datalabel.repository;

import com.datalabel.domain.JudgmentTombstone;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface JudgmentTombstoneRepository extends JpaRepository<JudgmentTombstone, Long> {
    List<JudgmentTombstone> findByJobIdAndSeqGreaterThanOrderBySeqAsc(Long jobId, Long seq, Pageable page);
}
