package com.peachfive.peachtalk.proactive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.peachfive.peachtalk.character.entity.Character;
import com.peachfive.peachtalk.character.entity.CharacterGroup;
import com.peachfive.peachtalk.character.repository.CharacterGroupRepository;
import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.chat.entity.Conversation;
import com.peachfive.peachtalk.chat.entity.Message;
import com.peachfive.peachtalk.chat.entity.MessageEmotion;
import com.peachfive.peachtalk.chat.entity.MessageRole;
import com.peachfive.peachtalk.chat.repository.ConversationRepository;
import com.peachfive.peachtalk.chat.repository.MessageRepository;
import static org.mockito.ArgumentMatchers.anyString;
import com.peachfive.peachtalk.proactive.ProactiveSendService.Outcome;
import com.peachfive.peachtalk.proactive.entity.ProactivePlan;
import com.peachfive.peachtalk.proactive.entity.ProactivePlanStatus;
import com.peachfive.peachtalk.proactive.entity.ProactiveTriggerType;
import com.peachfive.peachtalk.proactive.push.ProactivePushService;
import com.peachfive.peachtalk.proactive.repository.ProactivePlanRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 발송 서비스의 상태 전이 (설계 4절). DB·Redis·FastAPI는 전부 가짜(Mockito)라 Spring 없이 돈다.
 * 잠금 실패 → CANCELED / MESSAGE → 저장·SENT / SKIP·BLOCKED → SKIPPED / 호출 실패 → CANCELED, 잠금은 항상 해제.
 */
class ProactiveSendServiceTest {

    private static final long PLAN_ID = 7L;
    private static final long CONVERSATION_ID = 42L;


    private final BatchReplyLock lock = mock(BatchReplyLock.class);
    private final ConversationRepository conversationRepository = mock(ConversationRepository.class);
    private final CharacterRepository characterRepository = mock(CharacterRepository.class);
    private final CharacterGroupRepository groupRepository = mock(CharacterGroupRepository.class);
    private final MemberRepository memberRepository = mock(MemberRepository.class);
    private final MessageRepository messageRepository = mock(MessageRepository.class);
    private final ProactivePlanRepository planRepository = mock(ProactivePlanRepository.class);
    private final ProactiveAiClient aiClient = mock(ProactiveAiClient.class);
    private final ProactivePushService pushService = mock(ProactivePushService.class);

    private final ProactiveSendService service = new ProactiveSendService(lock, conversationRepository,
            characterRepository, groupRepository, memberRepository, messageRepository, planRepository, aiClient,
            pushService);

    private ProactivePlan plan;
    private Character character;
    private Member member;

    @BeforeEach
    void setUp() {
        plan = new ProactivePlan(CONVERSATION_ID, OffsetDateTime.now().minusMinutes(1), ProactiveTriggerType.IDLE);
        ReflectionTestUtils.setField(plan, "id", PLAN_ID);

        Conversation conversation = mock(Conversation.class);
        when(conversation.getId()).thenReturn(CONVERSATION_ID);
        when(conversation.getMemberId()).thenReturn(1L);
        when(conversation.getCharacterId()).thenReturn(2L);
        when(conversationRepository.findById(CONVERSATION_ID)).thenReturn(Optional.of(conversation));

        character = mock(Character.class);
        when(character.getId()).thenReturn(2L);
        when(character.getGroupId()).thenReturn(3L);
        when(character.getName()).thenReturn("아야");
        when(character.getPersonaProfile()).thenReturn("프로필");
        when(character.getPersonaVersion()).thenReturn(1);
        when(characterRepository.findById(2L)).thenReturn(Optional.of(character));

        CharacterGroup group = mock(CharacterGroup.class);
        when(group.getContext()).thenReturn("세계관");
        when(groupRepository.findById(3L)).thenReturn(Optional.of(group));

        member = mock(Member.class);
        when(member.getId()).thenReturn(1L);
        when(member.getNickname()).thenReturn("복숭아");
        when(memberRepository.findById(1L)).thenReturn(Optional.of(member));

        when(messageRepository.findByConversationIdAndStatusAndIdLessThanOrderByIdDesc(
                eq(CONVERSATION_ID), any(), anyLong(), any())).thenReturn(List.of());
        when(messageRepository.save(any(Message.class))).thenAnswer(invocation -> {
            Message saved = invocation.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", 501L);
            return saved;
        });
        when(lock.acquire(eq(CONVERSATION_ID), anyString())).thenReturn(BatchReplyLock.State.ACQUIRED);
    }

    @Test
    void stale_batch_lock_preserves_plan_for_retry() {
        when(lock.acquire(eq(CONVERSATION_ID), anyString())).thenReturn(BatchReplyLock.State.BATCH_BUSY);
        assertThat(service.send(plan)).isEqualTo(Outcome.DEFERRED);
        assertThat(plan.getStatus()).isEqualTo(ProactivePlanStatus.PLANNED);
        verify(planRepository, never()).save(any());
        verify(aiClient, never()).generate(any());
        verify(lock, never()).unlock(anyLong(), any());
    }

    @Test
    void release_waits_for_transaction_completion() {
        when(aiClient.generate(any())).thenReturn(new ProactiveResponse("SKIP", null, "local test", null));
        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            service.send(plan);
            verify(lock, never()).unlock(anyLong(), any());
            var synchronizations = org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations();
            assertThat(synchronizations).hasSize(1);
            synchronizations.getFirst().afterCompletion(0);
            verify(lock).unlock(eq(CONVERSATION_ID), anyString());
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
    }

    // 계획을 잡은 뒤 관리자가 캐릭터를 숨긴 경우 (S15P31C109-404)
    @Test
    void 숨긴_캐릭터면_잠금도_FastAPI도_없이_취소한다() {
        when(character.isHidden()).thenReturn(true);

        Outcome outcome = service.send(plan);

        assertThat(outcome).isEqualTo(Outcome.CANCELED);
        assertThat(plan.getStatus()).isEqualTo(ProactivePlanStatus.CANCELED);
        verify(planRepository).save(plan);
        verify(lock, never()).acquire(anyLong(), anyString());
        verify(aiClient, never()).generate(any());
        verify(messageRepository, never()).save(any());
    }

    @Test
    void 잠금을_못_잡으면_취소하고_FastAPI를_부르지_않는다() {
        when(lock.acquire(eq(CONVERSATION_ID), anyString())).thenReturn(BatchReplyLock.State.USER_BUSY);

        Outcome outcome = service.send(plan);

        assertThat(outcome).isEqualTo(Outcome.CANCELED);
        assertThat(plan.getStatus()).isEqualTo(ProactivePlanStatus.CANCELED);
        verify(aiClient, never()).generate(any());
        verify(lock, never()).unlock(anyLong(), any());   // 내 잠금이 아니므로 풀지 않는다
    }

    @Test
    void MESSAGE면_ASSISTANT_메시지를_저장하고_SENT로_바꾼다() {
        when(aiClient.generate(any())).thenReturn(new ProactiveResponse(ProactiveResponse.MESSAGE,
                new ProactiveResponse.Message("잘 지내?", "happy"), null, null));

        Outcome outcome = service.send(plan);

        assertThat(outcome).isEqualTo(Outcome.SENT);
        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(messageRepository).save(captor.capture());
        assertThat(captor.getValue().getConversationId()).isEqualTo(CONVERSATION_ID);
        assertThat(captor.getValue().getRole()).isEqualTo(MessageRole.ASSISTANT);
        assertThat(captor.getValue().getText()).isEqualTo("잘 지내?");
        assertThat(captor.getValue().getEmotion()).isEqualTo(MessageEmotion.HAPPY);
        assertThat(plan.getStatus()).isEqualTo(ProactivePlanStatus.SENT);
        assertThat(plan.getSentMessageId()).isEqualTo(501L);
        // 푸시는 저장한 메시지로 커밋 뒤 발송을 예약한다 (280). 설정·토큰 확인은 ProactivePushService가 한다
        verify(pushService).sendAfterCommit(member, character, captor.getValue());
        verify(lock).unlock(eq(CONVERSATION_ID), anyString());
    }

    @Test
    void 요청에는_페르소나_닉네임_단락과_IDLE_트리거가_담긴다() {
        when(aiClient.generate(any())).thenReturn(new ProactiveResponse(ProactiveResponse.SKIP, null, "없음", null));

        service.send(plan);

        ArgumentCaptor<ProactiveRequest> captor = ArgumentCaptor.forClass(ProactiveRequest.class);
        verify(aiClient).generate(captor.capture());
        ProactiveRequest request = captor.getValue();
        assertThat(request.userId()).isEqualTo(1L);
        assertThat(request.characterId()).isEqualTo(2L);
        assertThat(request.persona().profile()).contains("세계관", "프로필", "[대화 상대]\n닉네임: 복숭아");
        assertThat(request.trigger().type()).isEqualTo("IDLE");
        assertThat(request.history()).isEmpty();
    }

    @Test
    void 일정_기반_계획이면_요청에_SCHEDULE_트리거와_일정_ID_버전이_담긴다() {
        ProactivePlan schedulePlan = schedulePlan();
        when(aiClient.generate(any())).thenReturn(new ProactiveResponse(ProactiveResponse.MESSAGE,
                new ProactiveResponse.Message("오늘 면접이지? 화이팅!", "happy"), null, null));

        Outcome outcome = service.send(schedulePlan);

        ArgumentCaptor<ProactiveRequest> captor = ArgumentCaptor.forClass(ProactiveRequest.class);
        verify(aiClient).generate(captor.capture());
        assertThat(captor.getValue().trigger()).isEqualTo(ProactiveRequest.Trigger.schedule(100L, 7L));
        assertThat(outcome).isEqualTo(Outcome.SENT);
        assertThat(schedulePlan.getStatus()).isEqualTo(ProactivePlanStatus.SENT);
    }

    @Test
    void 일정_기반_계획도_SKIP이면_SKIPPED로_닫는다() {
        // 일정이 바뀌었거나 취소됐으면(stale), 기억 처리 중이면(hold) FastAPI가 SKIP으로 답한다
        ProactivePlan schedulePlan = schedulePlan();
        when(aiClient.generate(any())).thenReturn(
                new ProactiveResponse(ProactiveResponse.SKIP, null, "그 일정은 정정·취소됐습니다", null));

        Outcome outcome = service.send(schedulePlan);

        assertThat(outcome).isEqualTo(Outcome.SKIPPED);
        assertThat(schedulePlan.getStatus()).isEqualTo(ProactivePlanStatus.SKIPPED);
        verify(messageRepository, never()).save(any());
        verify(lock).unlock(eq(CONVERSATION_ID), anyString());
    }

    private ProactivePlan schedulePlan() {
        ProactivePlan schedulePlan = ProactivePlan.forSchedule(
                CONVERSATION_ID, OffsetDateTime.now().minusMinutes(1), 100L, 7L);
        ReflectionTestUtils.setField(schedulePlan, "id", PLAN_ID);
        return schedulePlan;
    }

    @Test
    void SKIP이면_저장하지_않고_SKIPPED로_바꾼다() {
        when(aiClient.generate(any())).thenReturn(new ProactiveResponse(ProactiveResponse.SKIP, null, "할 말 없음", null));

        Outcome outcome = service.send(plan);

        assertThat(outcome).isEqualTo(Outcome.SKIPPED);
        assertThat(plan.getStatus()).isEqualTo(ProactivePlanStatus.SKIPPED);
        verify(messageRepository, never()).save(any());
        verify(pushService, never()).sendAfterCommit(any(), any(), any());
        verify(lock).unlock(eq(CONVERSATION_ID), anyString());
    }

    @Test
    void 출력_차단이면_SKIP과_같이_SKIPPED로_바꾼다() {
        when(aiClient.generate(any())).thenReturn(new ProactiveResponse(ProactiveResponse.BLOCKED, null, null,
                new ProactiveResponse.Blocked("OUTPUT", "SEXUAL_CONTENT", "차단")));

        Outcome outcome = service.send(plan);

        assertThat(outcome).isEqualTo(Outcome.SKIPPED);
        verify(messageRepository, never()).save(any());
    }

    @Test
    void FastAPI_호출이_실패하면_취소하고_잠금을_푼다() {
        when(aiClient.generate(any())).thenThrow(new ProactiveAiException("실패", true, null));

        Outcome outcome = service.send(plan);

        assertThat(outcome).isEqualTo(Outcome.CANCELED);
        assertThat(plan.getStatus()).isEqualTo(ProactivePlanStatus.CANCELED);
        verify(messageRepository, never()).save(any());
        verify(pushService, never()).sendAfterCommit(any(), any(), any());
        verify(lock).unlock(eq(CONVERSATION_ID), anyString());
    }
}
