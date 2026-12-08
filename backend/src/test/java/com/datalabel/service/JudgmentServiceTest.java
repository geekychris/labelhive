package com.datalabel.service;

import com.datalabel.domain.*;
import com.datalabel.repository.JobRepository;
import com.datalabel.repository.JudgmentRepository;
import com.datalabel.repository.UnitRepository;
import com.datalabel.sdk.TemplateRegistry;
import com.datalabel.sdk.TemplateType;
import com.datalabel.template.types.MultipleChoiceTemplate;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

class JudgmentServiceTest {

    private final ObjectMapper m = new ObjectMapper();
    private JudgmentRepository judgments;
    private UnitRepository units;
    private JobRepository jobs;
    private TrustService trust;
    private GoldPromotionService promotion;
    private TemplateRegistry templates;
    private JudgmentService svc;

    private JsonNode j(String s) { try { return m.readTree(s); } catch (Exception e) { throw new RuntimeException(e); } }

    private Job job() {
        Job job = new Job();
        job.setId(1L);
        job.setTemplateType(TemplateType.MULTIPLE_CHOICE);
        job.setTemplateConfig(j("{\"choices\":[\"yes\",\"no\"]}"));
        job.setMinJudgments(3);
        job.setTrustFloor(new BigDecimal("0.7"));
        return job;
    }

    private Unit unit(JsonNode goldAnswer) {
        Unit u = new Unit();
        u.setId(100L);
        u.setJobId(1L);
        u.setGoldAnswer(goldAnswer);
        u.setStatus(UnitStatus.OPEN);
        u.setJudgmentCount(0);
        return u;
    }

    @BeforeEach void setup() {
        judgments = mock(JudgmentRepository.class);
        units = mock(UnitRepository.class);
        jobs = mock(JobRepository.class);
        trust = mock(TrustService.class);
        promotion = mock(GoldPromotionService.class);
        templates = new TemplateRegistry(List.of(new MultipleChoiceTemplate()));
        svc = new JudgmentService(judgments, units, jobs, templates, trust, promotion);

        when(jobs.findById(1L)).thenReturn(Optional.of(job()));
        when(judgments.save(any(Judgment.class))).thenAnswer(inv -> {
            Judgment jx = inv.getArgument(0);
            jx.setId(999L);
            return jx;
        });
        when(units.save(any(Unit.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test void goldCorrectRecordsTrust() {
        when(units.findById(100L)).thenReturn(Optional.of(unit(j("{\"choice\":\"yes\"}"))));
        when(judgments.findByUnitIdAndUserId(100L, 10L)).thenReturn(Optional.empty());

        svc.submit(100L, 10L, j("{\"choice\":\"yes\"}"), 1234);

        ArgumentCaptor<Judgment> cap = ArgumentCaptor.forClass(Judgment.class);
        verify(judgments).save(cap.capture());
        assertThat(cap.getValue().isWasGold()).isTrue();
        assertThat(cap.getValue().getGoldCorrect()).isTrue();
        verify(trust).recordGoldOutcome(10L, 1L, true);
    }

    @Test void goldWrongRecordsTrustWithFalse() {
        when(units.findById(100L)).thenReturn(Optional.of(unit(j("{\"choice\":\"yes\"}"))));
        when(judgments.findByUnitIdAndUserId(100L, 10L)).thenReturn(Optional.empty());

        svc.submit(100L, 10L, j("{\"choice\":\"no\"}"), 1234);

        verify(trust).recordGoldOutcome(10L, 1L, false);
    }

    @Test void nonGoldDoesNotCallTrust() {
        when(units.findById(100L)).thenReturn(Optional.of(unit(null)));
        when(judgments.findByUnitIdAndUserId(100L, 10L)).thenReturn(Optional.empty());

        svc.submit(100L, 10L, j("{\"choice\":\"yes\"}"), 1234);

        verify(trust, never()).recordGoldOutcome(anyLong(), anyLong(), anyBoolean());
    }

    @Test void completesUnitOnceJudgmentsPerUnitReached() {
        Unit u = unit(null);
        u.setJudgmentCount(2); // about to hit 3
        when(units.findById(100L)).thenReturn(Optional.of(u));
        when(judgments.findByUnitIdAndUserId(100L, 10L)).thenReturn(Optional.empty());

        svc.submit(100L, 10L, j("{\"choice\":\"yes\"}"), 1234);

        ArgumentCaptor<Unit> cap = ArgumentCaptor.forClass(Unit.class);
        verify(units).save(cap.capture());
        assertThat(cap.getValue().getStatus()).isEqualTo(UnitStatus.COMPLETED);
        assertThat(cap.getValue().getJudgmentCount()).isEqualTo(3);
        verify(promotion).maybePromote(any(Unit.class), any(Job.class));
    }

    @Test void announcesTheJobFinishedOnlyWhenNoOpenNonGoldUnitIsLeft() {
        org.springframework.context.ApplicationEventPublisher events = mock(org.springframework.context.ApplicationEventPublisher.class);
        svc.setEvents(events);
        Unit u = unit(null);
        u.setJudgmentCount(2);
        when(units.findById(100L)).thenReturn(Optional.of(u));
        when(judgments.findByUnitIdAndUserId(anyLong(), anyLong())).thenReturn(Optional.empty());
        Unit other = unit(null);
        other.setId(101L);
        when(units.existsOpenNonGoldOtherThan(1L, 100L)).thenReturn(true); // another non-gold unit is still open

        svc.submit(100L, 10L, j("{\"choice\":\"yes\"}"), 1);
        verify(events, never()).publishEvent(any(Object.class));

        // Only a gold unit is still open: the job's real work is done.
        Unit gold = unit(j("{\"choice\":\"yes\"}"));
        gold.setId(102L);
        Unit last = unit(null);
        last.setId(103L);
        last.setJudgmentCount(2);
        when(units.findById(103L)).thenReturn(Optional.of(last));
        when(units.existsOpenNonGoldOtherThan(1L, 103L)).thenReturn(false); // only a gold unit is left open
        when(units.countByJobId(1L)).thenReturn(3L);
        svc.submit(103L, 11L, j("{\"choice\":\"yes\"}"), 1);
        ArgumentCaptor<Object> ev = ArgumentCaptor.forClass(Object.class);
        verify(events).publishEvent(ev.capture());
        assertThat(ev.getValue()).isEqualTo(new com.datalabel.mail.JobMail.JobFinished(1L, null, 3L));
    }

    @Test void rejectsDuplicateJudgmentForSameUser() {
        when(units.findById(100L)).thenReturn(Optional.of(unit(null)));
        when(judgments.findByUnitIdAndUserId(100L, 10L))
                .thenReturn(Optional.of(new Judgment()));

        assertThatThrownBy(() -> svc.submit(100L, 10L, j("{\"choice\":\"yes\"}"), 0))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test void rejectsAnswerFailingTemplateValidation() {
        when(units.findById(100L)).thenReturn(Optional.of(unit(null)));

        assertThatThrownBy(() -> svc.submit(100L, 10L, j("{\"choice\":\"maybe\"}"), 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private Job lightJob() {
        Job job = job();
        job.setGoldCadence(0); job.setMinJudgments(1); job.setMaxJudgments(1);
        return job;
    }

    @Test void lightJobOneAnswerCompletesTheUnitWithNoTrustRow() {
        when(jobs.findById(1L)).thenReturn(Optional.of(lightJob()));
        Unit u = unit(null); u.setJudgmentsNeeded(1);
        when(units.findById(100L)).thenReturn(Optional.of(u));
        when(judgments.findByUnitIdAndUserId(100L, 10L)).thenReturn(Optional.empty());
        when(jobs.bumpJudgmentSeq(1L)).thenReturn(1);
        when(jobs.currentJudgmentSeq(1L)).thenReturn(42L);

        Judgment out = svc.submit(100L, 10L, j("{\"choice\":\"yes\"}"), 5);

        assertThat(u.getStatus()).isEqualTo(UnitStatus.COMPLETED);
        assertThat(out.getSeq()).isEqualTo(42L);
        assertThat(out.getJobId()).isEqualTo(1L);
        verify(trust, never()).recordGoldOutcome(anyLong(), anyLong(), anyBoolean());
        verify(units).lockForUpdate(100L);
    }

    @Test void lightJobRejectsASecondAnswerToACompletedUnit() {
        when(jobs.findById(1L)).thenReturn(Optional.of(lightJob()));
        Unit u = unit(null); u.setJudgmentsNeeded(1); u.setJudgmentCount(1); u.setStatus(UnitStatus.COMPLETED);
        when(units.findById(100L)).thenReturn(Optional.of(u));
        assertThatThrownBy(() -> svc.submit(100L, 11L, j("{\"choice\":\"yes\"}"), 5))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("already answered");
        verify(judgments, never()).save(any());
    }

    @Test void answerToAnArchivedUnitIsRejected() {
        Unit u = unit(null); u.setStatus(UnitStatus.ARCHIVED);
        when(units.findById(100L)).thenReturn(Optional.of(u));
        assertThatThrownBy(() -> svc.submit(100L, 10L, j("{\"choice\":\"yes\"}"), 5))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("archived");
        verify(judgments, never()).save(any());
    }

    // ---- SURVEY-9 rework: lock scope, skip ----

    @Test void unitIsWrittenBeforeTheSeqBumpAndTheJudgmentInsertIsLast() {
        when(units.findById(100L)).thenReturn(Optional.of(unit(null)));
        when(judgments.findByUnitIdAndUserId(100L, 10L)).thenReturn(Optional.empty());
        when(jobs.bumpJudgmentSeq(1L)).thenReturn(1);
        when(jobs.currentJudgmentSeq(1L)).thenReturn(42L);

        Judgment out = svc.submit(100L, 10L, j("{\"choice\":\"yes\"}"), 1);

        org.mockito.InOrder order = inOrder(units, trust, jobs, judgments);
        order.verify(units).lockForUpdate(100L);
        order.verify(units).save(any(Unit.class));
        order.verify(units).flush();
        order.verify(jobs).bumpJudgmentSeq(1L);
        order.verify(jobs).currentJudgmentSeq(1L);
        order.verify(judgments).save(any(Judgment.class));
        order.verifyNoMoreInteractions();
        assertThat(out.getSeq()).isEqualTo(42L);
    }

    @Test void goldOutcomeIsRecordedBeforeTheJobLockIsTaken() {
        when(units.findById(100L)).thenReturn(Optional.of(unit(j("{\"choice\":\"yes\"}"))));
        when(judgments.findByUnitIdAndUserId(100L, 10L)).thenReturn(Optional.empty());
        svc.submit(100L, 10L, j("{\"choice\":\"yes\"}"), 1);
        org.mockito.InOrder order = inOrder(trust, jobs);
        order.verify(trust).recordGoldOutcome(10L, 1L, true);
        order.verify(jobs).bumpJudgmentSeq(1L);
    }

    @Test void completionNeverScansOpenUnits() {
        org.springframework.context.ApplicationEventPublisher events = mock(org.springframework.context.ApplicationEventPublisher.class);
        svc.setEvents(events);
        Unit u = unit(null); u.setJudgmentCount(2);
        when(units.findById(100L)).thenReturn(Optional.of(u));
        when(judgments.findByUnitIdAndUserId(100L, 10L)).thenReturn(Optional.empty());
        svc.submit(100L, 10L, j("{\"choice\":\"yes\"}"), 1);
        verify(units, never()).findByJobIdAndStatus(any(), any());
        verify(units).existsOpenNonGoldOtherThan(1L, 100L);
    }

    private Job lightFaceJob() {
        Job job = new Job();
        job.setId(1L);
        job.setTemplateType(TemplateType.FACE_IDENTIFY);
        job.setTemplateConfig(j("{}"));
        job.setGoldCadence(0);
        job.setMinJudgments(1); job.setMaxJudgments(1);
        return job;
    }

    private JudgmentService faceSvc(com.datalabel.repository.UnitSkipRepository skips) {
        JudgmentService s = new JudgmentService(judgments, units, jobs,
                new TemplateRegistry(List.of(new MultipleChoiceTemplate(), new com.datalabel.template.types.FaceIdentifyTemplate())),
                trust, promotion);
        s.setUnitSkips(skips);
        return s;
    }

    @Test void skipOnALightJobIsNotAJudgmentAndLeavesTheUnitOpen() {
        var skips = mock(com.datalabel.repository.UnitSkipRepository.class);
        when(jobs.findById(1L)).thenReturn(Optional.of(lightFaceJob()));
        Unit u = unit(null); u.setPayload(j("{\"images\":[\"a\"]}"));
        when(units.findById(100L)).thenReturn(Optional.of(u));
        when(judgments.findByUnitIdAndUserId(100L, 10L)).thenReturn(Optional.empty());

        Judgment out = faceSvc(skips).submit(100L, 10L, j("{\"skip\":true}"), 1);

        assertThat(out.getId()).isNull();
        verify(skips).record(100L, 10L);
        verify(judgments, never()).save(any(Judgment.class));
        verify(jobs, never()).bumpJudgmentSeq(anyLong());
        verify(units, never()).save(any(Unit.class));
        assertThat(u.getJudgmentCount()).isZero();
        assertThat(u.getStatus()).isEqualTo(UnitStatus.OPEN);
    }

    @Test void anAnswerOnALightJobStillCompletesTheUnit() {
        var skips = mock(com.datalabel.repository.UnitSkipRepository.class);
        when(jobs.findById(1L)).thenReturn(Optional.of(lightFaceJob()));
        Unit u = unit(null); u.setPayload(j("{\"images\":[\"a\"],\"candidates\":[{\"id\":\"p1\",\"name\":\"Ada\"}]}"));
        when(units.findById(100L)).thenReturn(Optional.of(u));
        when(judgments.findByUnitIdAndUserId(100L, 10L)).thenReturn(Optional.empty());

        faceSvc(skips).submit(100L, 10L, j("{\"candidateId\":\"p1\"}"), 1);

        verifyNoInteractions(skips);
        assertThat(u.getStatus()).isEqualTo(UnitStatus.COMPLETED);
        assertThat(u.getJudgmentCount()).isEqualTo(1);
    }

    @Test void skipOnANonLightJobStaysAJudgment() {
        // A multiple-choice job (cadence default 3): no template treats anything as a skip, behaviour unchanged.
        when(units.findById(100L)).thenReturn(Optional.of(unit(null)));
        when(judgments.findByUnitIdAndUserId(100L, 10L)).thenReturn(Optional.empty());
        svc.submit(100L, 10L, j("{\"choice\":\"yes\"}"), 1);
        verify(judgments).save(any(Judgment.class));
    }

    private Job autoPromoteJob() {
        Job job = job();
        job.setMinJudgments(1); job.setMaxJudgments(1);
        job.setAutoPromoteToGold(true);
        return job;
    }

    @Test void promotedFromJudgmentIdIsSetOnlyWhenPromotionCreditedThisJudgment() {
        when(jobs.findById(1L)).thenReturn(Optional.of(autoPromoteJob()));
        Unit u = unit(null); u.setJudgmentsNeeded(1);
        u.setSource(UnitSource.PROMOTED); u.setPromotedByUserId(10L);
        when(units.findById(100L)).thenReturn(Optional.of(u));
        when(judgments.findByUnitIdAndUserId(100L, 10L)).thenReturn(Optional.empty());
        when(promotion.maybePromote(any(Unit.class), any(Job.class), anyList())).thenReturn(true);

        svc.submit(100L, 10L, j("{\"choice\":\"yes\"}"), 1);

        assertThat(u.getPromotedFromJudgmentId()).isEqualTo(999L);
    }

    @Test void aUnitAnAdminPromotedByHandKeepsItsAttributionWhenThatAdminLaterAnswers() {
        when(jobs.findById(1L)).thenReturn(Optional.of(autoPromoteJob()));
        Unit u = unit(null); u.setJudgmentsNeeded(1);
        u.setSource(UnitSource.PROMOTED); u.setPromotedByUserId(10L); u.setPromotedFromJudgmentId(null);
        when(units.findById(100L)).thenReturn(Optional.of(u));
        when(judgments.findByUnitIdAndUserId(100L, 10L)).thenReturn(Optional.empty());
        when(promotion.maybePromote(any(Unit.class), any(Job.class), anyList())).thenReturn(false);

        svc.submit(100L, 10L, j("{\"choice\":\"yes\"}"), 1);

        assertThat(u.getPromotedFromJudgmentId()).isNull();
    }
}
