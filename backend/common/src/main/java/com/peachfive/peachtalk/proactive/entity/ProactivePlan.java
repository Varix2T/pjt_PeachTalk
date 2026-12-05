package com.peachfive.peachtalk.proactive.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;

/**
 * proactive_plans 테이블 (V14__create_proactive_plans.sql).
 * 캐릭터가 먼저 말을 걸 대화방과 시각. 배치 스캔 잡이 PLANNED로 만들고 발송 잡이 결과 상태로 바꾼다.
 * 같은 대화에 PLANNED는 하나만 (ux_proactive_plans_conversation_planned).
 * 일정 기반(SCHEDULE) 계획은 같은 일정·버전으로 PLANNED·SENT가 하나만 (V18 ux_proactive_plans_schedule_active).
 */
@Entity
@Table(name = "proactive_plans")
public class ProactivePlan {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "conversation_id", nullable = false)
    private Long conversationId;

    @Column(name = "send_at", nullable = false)
    private OffsetDateTime sendAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private ProactivePlanStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_type", nullable = false, length = 20)
    private ProactiveTriggerType triggerType;

    // 일정 기반(SCHEDULE) 계획일 때만 채운다 (321). 기억 모듈 일정의 event_id와 version_id. IDLE이면 null
    @Column(name = "schedule_id")
    private Long scheduleId;

    @Column(name = "schedule_version")
    private Long scheduleVersion;

    // SENT일 때 저장한 ASSISTANT 메시지 ID (발송 잡이 채운다)
    @Column(name = "sent_message_id")
    private Long sentMessageId;

    @Column(name = "replied", nullable = false)
    private boolean replied;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    protected ProactivePlan() {
        // JPA가 사용하는 기본 생성자
    }

    /** 스캔 잡이 만드는 새 계획(IDLE). 상태는 PLANNED로 시작한다 */
    public ProactivePlan(Long conversationId, OffsetDateTime sendAt, ProactiveTriggerType triggerType) {
        this.conversationId = conversationId;
        this.sendAt = sendAt;
        this.triggerType = triggerType;
        this.status = ProactivePlanStatus.PLANNED;
        this.replied = false;
        this.createdAt = OffsetDateTime.now();
    }

    /** 스캔 잡이 만드는 일정 기반 계획 (321). 발송 때 일정 ID·버전을 FastAPI에 넘겨 아직 유효한 일정인지 확인받는다 */
    public static ProactivePlan forSchedule(Long conversationId, OffsetDateTime sendAt, long eventId, long versionId) {
        ProactivePlan plan = new ProactivePlan(conversationId, sendAt, ProactiveTriggerType.SCHEDULE);
        plan.scheduleId = eventId;
        plan.scheduleVersion = versionId;
        return plan;
    }

    /** 발송 잡: FastAPI가 준 메시지를 ASSISTANT로 저장한 뒤 */
    public void markSent(Long sentMessageId) {
        requirePlanned();
        this.status = ProactivePlanStatus.SENT;
        this.sentMessageId = sentMessageId;
    }

    /** 발송 잡: FastAPI가 SKIP(할 말 없음) 또는 출력 차단으로 답한 경우. 메시지는 저장하지 않는다 */
    public void markSkipped() {
        requirePlanned();
        this.status = ProactivePlanStatus.SKIPPED;
    }

    /** 발송 잡: 잠금 실패(사용자가 대화 중)·FastAPI 오류·시간 초과. 다음 스캔이 이 send_at 기준으로 다시 계획한다.
     *  스캔 잡: 같은 대화에 일정 기반 계획을 넣으려고 잡혀 있던 IDLE 계획을 접을 때도 쓴다 (321) */
    public void cancel() {
        requirePlanned();
        this.status = ProactivePlanStatus.CANCELED;
    }

    // 한 계획을 두 번 처리하는 버그를 바로 드러내기 위한 방어
    private void requirePlanned() {
        if (status != ProactivePlanStatus.PLANNED) {
            throw new IllegalStateException("PLANNED 계획만 상태를 바꿀 수 있습니다: id=" + id + ", status=" + status);
        }
    }

    public Long getId() {
        return id;
    }

    public Long getConversationId() {
        return conversationId;
    }

    public OffsetDateTime getSendAt() {
        return sendAt;
    }

    public ProactivePlanStatus getStatus() {
        return status;
    }

    public ProactiveTriggerType getTriggerType() {
        return triggerType;
    }

    public Long getScheduleId() {
        return scheduleId;
    }

    public Long getScheduleVersion() {
        return scheduleVersion;
    }

    public Long getSentMessageId() {
        return sentMessageId;
    }

    public boolean isReplied() {
        return replied;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }
}
