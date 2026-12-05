package com.peachfive.peachtalk.event;

import com.peachfive.peachtalk.character.entity.Character;
import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.chat.entity.Message;
import com.peachfive.peachtalk.chat.repository.MessageRepository;
import com.peachfive.peachtalk.event.entity.CharacterEvent;
import com.peachfive.peachtalk.event.entity.CharacterEventDelivery;
import com.peachfive.peachtalk.event.entity.CharacterEventDeliveryStatus;
import com.peachfive.peachtalk.event.repository.CharacterEventDeliveryRepository;
import com.peachfive.peachtalk.event.repository.CharacterEventRepository;
import com.peachfive.peachtalk.proactive.BatchReplyLock;
import com.peachfive.peachtalk.proactive.entity.ProactivePlanStatus;
import com.peachfive.peachtalk.proactive.entity.ProactiveTriggerType;
import com.peachfive.peachtalk.proactive.push.ProactivePushService;
import com.peachfive.peachtalk.proactive.repository.ProactivePlanRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.entity.MemberStatus;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 캐릭터 이벤트 메시지 발송 (S15P31C109-418, 설계: backend/docs/character-event-message.md 2절).
 * 문구는 관리자가 쓴 그대로 보낸다({닉네임}만 바꾼다). FastAPI는 부르지 않는다.
 *
 * 펼치기(expand): 시각이 된 이벤트를 잠그고 SENDING으로 바꾼 뒤, 그 캐릭터와 대화방이 있는 활성 회원을 PENDING으로 한 번에 넣는다.
 *                 캐릭터가 숨겨졌으면 CANCELED로 끝낸다.
 * 보내기(deliver): PENDING 1건마다 대화방 잠금(chat:lock, 값 event:{deliveryId}) → ASSISTANT 메시지 저장 → SENT →
 *                 그 대화방의 PLANNED IDLE 선제발화 취소 → 커밋 뒤 푸시. 잠금을 못 잡으면 PENDING으로 남겨 다음 분에 다시 시도하고,
 *                 상한을 넘으면 FAILED.
 * 트랜잭션은 이 메서드들을 부르는 Tasklet 스텝이 건다 (호출 1번 = 이벤트 1건 펼치기 또는 발송 1건 = 트랜잭션 1개).
 */
@Service
public class CharacterEventSendService {

    private static final Logger log = LoggerFactory.getLogger(CharacterEventSendService.class);

    public enum Outcome { SENT, RETRY, FAILED }

    private final CharacterEventRepository eventRepository;
    private final CharacterEventDeliveryRepository deliveryRepository;
    private final CharacterRepository characterRepository;
    private final MemberRepository memberRepository;
    private final MessageRepository messageRepository;
    private final ProactivePlanRepository planRepository;
    private final BatchReplyLock chatReplyLock;
    private final ProactivePushService pushService;
    private final CharacterEventProperties properties;

    public CharacterEventSendService(CharacterEventRepository eventRepository,
                                     CharacterEventDeliveryRepository deliveryRepository,
                                     CharacterRepository characterRepository, MemberRepository memberRepository,
                                     MessageRepository messageRepository, ProactivePlanRepository planRepository,
                                     BatchReplyLock chatReplyLock, ProactivePushService pushService,
                                     CharacterEventProperties properties) {
        this.eventRepository = eventRepository;
        this.deliveryRepository = deliveryRepository;
        this.characterRepository = characterRepository;
        this.memberRepository = memberRepository;
        this.messageRepository = messageRepository;
        this.planRepository = planRepository;
        this.chatReplyLock = chatReplyLock;
        this.pushService = pushService;
        this.properties = properties;
    }

    /** 이벤트 하나를 펼친다. 관리자가 그사이 고치거나 취소했으면(행 잠금 뒤 SCHEDULED가 아니면) 아무것도 하지 않는다 */
    public void expand(Long eventId) {
        CharacterEvent event = eventRepository.findForUpdate(eventId).orElse(null);
        if (event == null || !event.isScheduled()) {
            return;
        }
        Character character = characterRepository.findById(event.getCharacterId())
                .orElseThrow(() -> new IllegalStateException("캐릭터가 없음: " + event.getCharacterId()));
        if (character.isHidden()) {
            // 등록 뒤 관리자가 캐릭터를 숨겼다 (404). 숨긴 캐릭터는 새 메시지를 만들지 않는다
            event.cancel();
            eventRepository.save(event);
            log.info("이벤트 취소(숨긴 캐릭터): event={}, character={}", event.getId(), character.getId());
            return;
        }
        // 상태를 먼저 바꾼다: 아래 INSERT가 영속성 컨텍스트를 비우기 전에 이 변경이 함께 flush된다
        event.startSending();
        eventRepository.save(event);
        int recipients = deliveryRepository.insertRecipients(event.getId(), character.getId());
        log.info("이벤트 펼침: event={}, character={}, recipients={}", event.getId(), character.getId(), recipients);
    }

    /** PENDING 발송 1건을 처리한다 */
    public Outcome deliver(CharacterEventDelivery delivery) {
        CharacterEvent event = eventRepository.findById(delivery.getEventId())
                .orElseThrow(() -> new IllegalStateException("이벤트가 없음: " + delivery.getEventId()));
        Member member = memberRepository.findById(delivery.getMemberId())
                .orElseThrow(() -> new IllegalStateException("회원이 없음: " + delivery.getMemberId()));
        Character character = characterRepository.findById(event.getCharacterId())
                .orElseThrow(() -> new IllegalStateException("캐릭터가 없음: " + event.getCharacterId()));

        // 펼친 뒤 보내기 전에 회원이 탈퇴·이용 제한되었거나 캐릭터가 숨겨졌으면 보내지 않는다
        if (member.getStatus() != MemberStatus.ACTIVE || character.isHidden()) {
            delivery.markFailed();
            deliveryRepository.save(delivery);
            log.info("이벤트 발송 안 함(회원 상태 {} / 숨김 {}): delivery={}", member.getStatus(), character.isHidden(),
                    delivery.getId());
            return Outcome.FAILED;
        }

        Long conversationId = delivery.getConversationId();
        String holder = "event:" + delivery.getId() + ":" + UUID.randomUUID();
        if (chatReplyLock.acquire(conversationId, holder) != BatchReplyLock.State.ACQUIRED) {
            // 사용자가 답변을 기다리는 중이거나 다른 배치 메시지가 들어가는 중. 끼어들지 않고 다음 분에 다시 본다
            delivery.recordLockFailure(properties.lockMaxAttempts());
            deliveryRepository.save(delivery);
            boolean failed = delivery.getStatus() == CharacterEventDeliveryStatus.FAILED;
            log.info("이벤트 발송 {}(대화방 잠금 실패 {}회): delivery={}", failed ? "포기" : "보류",
                    delivery.getAttempts(), delivery.getId());
            return failed ? Outcome.FAILED : Outcome.RETRY;
        }
        // 커밋·롤백이 끝난 뒤 잠금을 푼다: 다음 요청이 아직 커밋되지 않은 메시지를 보지 않게 (선제발화와 같은 방식)
        boolean transactional = TransactionSynchronizationManager.isSynchronizationActive();
        if (transactional) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    chatReplyLock.unlock(conversationId, holder);
                }
            });
        }
        try {
            Message saved = messageRepository.save(
                    Message.characterEvent(conversationId, event.bodyFor(member.getNickname()), event.getId()));
            delivery.markSent(saved.getId());
            deliveryRepository.save(delivery);
            cancelPlannedIdle(conversationId);
            log.info("이벤트 발송: event={}, delivery={}, message={}", event.getId(), delivery.getId(), saved.getId());
            // 수신 알림을 껐거나 기기가 없으면 안에서 생략한다. 실패해도 SENT는 그대로다
            pushService.sendAfterCommit(member, character, saved);
            return Outcome.SENT;
        } finally {
            if (!transactional) chatReplyLock.unlock(conversationId, holder);
        }
    }

    // 이벤트 직후 IDLE 선제발화가 연달아 가지 않게 잡혀 있던 IDLE 계획을 접는다.
    // 다음 스캔이 이벤트 메시지 시각을 기준으로 다시 계획한다. 일정 기반(SCHEDULE) 계획은 그대로 둔다
    private void cancelPlannedIdle(Long conversationId) {
        planRepository.findByConversationIdAndStatus(conversationId, ProactivePlanStatus.PLANNED)
                .filter(plan -> plan.getTriggerType() == ProactiveTriggerType.IDLE)
                .ifPresent(plan -> {
                    plan.cancel();
                    planRepository.save(plan);
                    log.info("이벤트 발송으로 IDLE 선제발화 취소: plan={}, conversation={}", plan.getId(), conversationId);
                });
    }
}
