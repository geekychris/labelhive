package com.datalabel.domain;

import jakarta.persistence.*;
import lombok.*;

import java.io.Serializable;

/** A worker skipped a unit of a light job: not a judgment, never counted, never in the results feed. */
@Entity
@Table(name = "unit_skip")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor
public class UnitSkip {
    @EmbeddedId
    private Key id;

    @Embeddable
    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @EqualsAndHashCode
    public static class Key implements Serializable {
        @Column(name = "unit_id", nullable = false) private Long unitId;
        @Column(name = "user_id", nullable = false) private Long userId;
    }
}
