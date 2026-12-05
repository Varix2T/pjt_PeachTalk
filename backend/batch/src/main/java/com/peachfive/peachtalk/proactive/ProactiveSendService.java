package com.peachfive.peachtalk.proactive;

import com.peachfive.peachtalk.character.entity.Character;
import com.peachfive.peachtalk.character.entity.CharacterGroup;
import com.peachfive.peachtalk.character.repository.CharacterGroupRepository;
import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.chat.dto.AiChatRequest.AiMessage;
import com.peachfive.peachtalk.chat.dto.AiChatRequest.Persona;
import com.peachfive.peachtalk.chat.entity.Conversation;
import com.peachfive.peachtalk.chat.entity.Message;
import com.peachfive.peachtalk.chat.entity.MessageEmotion;
import com.peachfive.peachtalk.chat.entity.MessageRole;
import com.peachfive.peachtalk.chat.entity.MessageStatus;
import com.peachfive.peachtalk.chat.repository.ConversationRepository;
import com.peachfive.peachtalk.chat.repository.MessageRepository;
import com.peachfive.peachtalk.proactive.ProactiveRequest.Trigger;
import com.peachfive.peachtalk.proactive.entity.ProactivePlan;
import com.peachfive.peachtalk.proactive.entity.ProactiveTriggerType;
import com.peachfive.peachtalk.proactive.push.ProactivePushService;
import com.peachfive.peachtalk.proactive.repository.ProactivePlanRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;

/**
 * 계획 하나를 보낸다 (설계: backend/docs/proactive-message.md 4절).
 * 0. 관리자가 캐릭터를 숨겼으면 잠금·호출 없이 CANCELED (404)
 * 1. 대화방 잠금(chat:lock, 값 proactive:{planId}) → 못 잡으면 사용자가 대화 중이므로 CANCELED
 * 2. 페르소나·닉네임·최근 이력을 public에서 조회해 요청 조립 (/chat과 같은 조립, 사용자 메시지 없음).
 *    trigger는 계획의 trigger_type에 따라 IDLE(경과 시간) 또는 SCHEDULE(일정 ID·버전, 321)
 * 3. FastAPI 호출 → MESSAGE면 ASSISTANT 메시지 저장·SENT, SKIP·BLOCKED면 SKIPPED, 실패면 CANCELED
 * 4. SENT면 커밋 뒤 푸시 (ProactivePushService, 280. 실패해도 SENT 유지)
 * 5. finally 잠금 해제
 * 트랜잭션은 이 메서드를 부르는 Tasklet 스텝이 건다 (호출 1번 = 계획 1건 = 트랜잭션 1개).
 */
@Service
public class ProactiveSendService {

    private static final Logger log = LoggerFactory.getLogger(ProactiveSendService.class);
    private static final int HISTORY_LIMIT = 40;   // /chat과 같은 최근 20턴

    public enum Outcome { SENT, SKIPPED, CANCELED, DEFERRED }

    private final BatchReplyLock chatReplyLock;
    private final ConversationRepository conversationRepository;
    private final CharacterRepository characterRepository;
    private final CharacterGroupRepository characterGroupRepository;
    private final MemberRepository memberRepository;
    private final MessageRepository messageRepository;
    private final ProactivePlanRepository planRepository;
    private final ProactiveAiClient aiClient;
    private final ProactivePushService pushService;

    public ProactiveSendService(BatchReplyLock chatReplyLock, ConversationRepository conversationRepository,
                                CharacterRepository characterRepository,
                                CharacterGroupRepository characterGroupRepository,
                                MemberRepository memberRepository, MessageRepository messageRepository,
                                ProactivePlanRepository planRepository, ProactiveAiClient aiClient,
                                ProactivePushService pushService) {
        this.chatReplyLock = chatReplyLock;
        this.conversationRepository = conversationRepository;
        this.characterRepository = characterRepository;
        this.characterGroupRepository = characterGroupRepository;
        this.memberRepository = memberRepository;
        this.messageRepository = messageRepository;
        this.planRepository = planRepository;
        this.aiClient = aiClient;
        this.pushService = pushService;
    }

    public Outcome send(ProactivePlan plan) {
        // 계획을 잡은 뒤 관리자가 캐릭터를 숨겼으면 보내지 않는다 (S15P31C109-404). 잠금·FastAPI 호출 전에 접는다
        // 숨김을 풀면 다음 스캔이 다시 계획을 만든다
        if (isCharacterHidden(plan)) {
            log.info("선제발화 취소(숨긴 캐릭터): plan={}, conversation={}", plan.getId(), plan.getConversationId());
            return close(plan, Outcome.CANCELED);
        }
        String holder = "proactive:" + plan.getId() + ":" + UUID.randomUUID();
        BatchReplyLock.State state = chatReplyLock.acquire(plan.getConversationId(), holder);
        if (state == BatchReplyLock.State.BATCH_BUSY) {
            log.info("선제발화 보류(Batch 잠금): plan={}", plan.getId());
            return Outcome.DEFERRED;
        }
        if (state == BatchReplyLock.State.USER_BUSY) {
            // 사용자가 지금 대화 중(답변 생성 중). 끼어들지 않고 접는다. 사용자 메시지가 새 기준 시각이 된다
            log.info("선제발화 취소(대화 중): plan={}, conversation={}", plan.getId(), plan.getConversationId());
            return close(plan, Outcome.CANCELED);
        }
        boolean transactional = TransactionSynchronizationManager.isSynchronizationActive();
        if (transactional) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    chatReplyLock.unlock(plan.getConversationId(), holder);
                }
            });
        }
        try {
            return generateAndSave(plan);
        } finally {
            // Hold through commit/rollback; a successor must not observe uncommitted work.
            if (!transactional) chatReplyLock.unlock(plan.getConversationId(), holder);
        }
    }

    private Outcome generateAndSave(ProactivePlan plan) {
        Conversation conversation = conversationRepository.findById(plan.getConversationId())
                .orElseThrow(() -> new IllegalStateException("대화방이 없음: " + plan.getConversationId()));
        Character character = characterRepository.findById(conversation.getCharacterId())
                .orElseThrow(() -> new IllegalStateException("캐릭터가 없음: " + conversation.getCharacterId()));
        CharacterGroup group = characterGroupRepository.findById(character.getGroupId())
                .orElseThrow(() -> new IllegalStateException("캐릭터 그룹이 없음: " + character.getGroupId()));
        Member member = memberRepository.findById(conversation.getMemberId())
                .orElseThrow(() -> new IllegalStateException("회원이 없음: " + conversation.getMemberId()));

        // 최근 이력: 차단 메시지 제외, 오래된 순. 사용자 메시지가 없으니 기준 ID 없이 최신 40개
        List<Message> recent = messageRepository
                .findByConversationIdAndStatusAndIdLessThanOrderByIdDesc(
                        conversation.getId(), MessageStatus.NORMAL, Long.MAX_VALUE, Limit.of(HISTORY_LIMIT))
                .reversed();
        ProactiveRequest request = new ProactiveRequest(member.getId(), character.getId(),
                recent.stream().map(AiMessage::from).toList(),
                Persona.of(group, character, member),
                triggerOf(plan, recent));

        ProactiveResponse response;
        try {
            response = aiClient.generate(request);
        } catch (ProactiveAiException e) {
            // 분 단위로 재시도하지 않는다. 다음 스캔이 이 계획의 send_at 기준으로 N~M시간 뒤 새 계획을 만든다
            log.warn("선제발화 취소(FastAPI 실패, timeout={}): plan={}", e.isTimeout(), plan.getId());
            return close(plan, Outcome.CANCELED);
        }

        if (ProactiveResponse.MESSAGE.equals(response.result())
                && response.message() != null && response.message().text() != null
                && !response.message().text().isBlank()) {
            Message saved = messageRepository.save(new Message(conversation.getId(), MessageRole.ASSISTANT,
                    response.message().text(), MessageEmotion.from(response.message().emotion())));
            plan.markSent(saved.getId());
            planRepository.save(plan);
            log.info("선제발화 전송: plan={}, message={}", plan.getId(), saved.getId());
            // 앱이 알림을 눌렀을 때 메시지가 조회돼야 하므로 커밋 뒤에 보낸다. 수신 알림을 껐거나 기기가 없으면 안에서 생략
            pushService.sendAfterCommit(member, character, saved);
            return Outcome.SENT;
        }
        if (ProactiveResponse.SKIP.equals(response.result()) || ProactiveResponse.BLOCKED.equals(response.result())) {
            log.info("선제발화 건너뜀({}): plan={}, reason={}", response.result(), plan.getId(),
                    response.blocked() != null ? response.blocked().code() : response.reason());
            return close(plan, Outcome.SKIPPED);
        }
        log.warn("선제발화 취소(알 수 없는 result={}): plan={}", response.result(), plan.getId());
        return close(plan, Outcome.CANCELED);
    }

    // 왜 말을 거는지 힌트. 일정 기반 계획이면 일정 ID·버전을 넘겨 FastAPI가 "아직 유효한 일정인지" 확인하게 한다 (321).
    // 일정이 바뀌었거나 취소됐으면 FastAPI가 SKIP으로 답하고, 아래에서 SKIPPED로 닫힌다
    private static Trigger triggerOf(ProactivePlan plan, List<Message> recent) {
        if (plan.getTriggerType() == ProactiveTriggerType.SCHEDULE) {
            return Trigger.schedule(plan.getScheduleId(), plan.getScheduleVersion());
        }
        OffsetDateTime lastAt = recent.isEmpty() ? plan.getCreatedAt() : recent.getLast().getCreatedAt();
        long idleHours = Math.max(0, Duration.between(lastAt, OffsetDateTime.now()).toHours());
        return Trigger.idle(idleHours);
    }

    // 대화방·캐릭터를 못 찾는 경우는 여기서 판단하지 않고 아래 generateAndSave가 기존대로 처리한다
    private boolean isCharacterHidden(ProactivePlan plan) {
        return conversationRepository.findById(plan.getConversationId())
                .flatMap(conversation -> characterRepository.findById(conversation.getCharacterId()))
                .map(Character::isHidden)
                .orElse(false);
    }

    private Outcome close(ProactivePlan plan, Outcome outcome) {
        if (outcome == Outcome.SKIPPED) {
            plan.markSkipped();
        } else {
            plan.cancel();
        }
        planRepository.save(plan);
        return outcome;
    }
}
