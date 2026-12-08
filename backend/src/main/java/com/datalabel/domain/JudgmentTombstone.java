package com.datalabel.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/** A judgment that was hard-deleted; shown in the results feed as {@code deleted:true} at its own {@code seq}. */
@Entity
@Table(name = "judgment_tombstone")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class JudgmentTombstone {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "job_id", nullable = false)
    private Long jobId;

    @Column(nullable = false)
    private Long seq;

    @Column(name = "judgment_id", nullable = false)
    private Long judgmentId;

    @Column(name = "unit_id", nullable = false)
    private Long unitId;

    @Column(name = "external_id", length = 200)
    private String externalId;

    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;
}
