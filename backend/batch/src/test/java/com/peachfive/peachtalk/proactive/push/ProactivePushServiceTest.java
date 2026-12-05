package com.peachfive.peachtalk.proactive.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.peachfive.peachtalk.character.entity.Character;
import com.peachfive.peachtalk.chat.entity.Message;
import com.peachfive.peachtalk.chat.entity.MessageRole;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.entity.PushPlatform;
import com.peachfive.peachtalk.user.entity.PushToken;
import com.peachfive.peachtalk.user.repository.PushTokenRepository;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 커밋 뒤 푸시 (설계 10절). DB·FCM은 가짜(Mockito)라 Spring 없이 돈다.
 * 트랜잭션은 TransactionSynchronizationManager를 직접 열어 흉내 내고, 등록된 afterCommit을 손으로 불러 "커밋"한다.
 */
class ProactivePushServiceTest {

    private final PushTokenRepository tokenRepository = mock(PushTokenRepository.class);
    private final PushClient pushClient = mock(PushClient.class);
    private final PushTokenCleanupService cleanupService = mock(PushTokenCleanupService.class);
    private final ProactivePushService service = new ProactivePushService(tokenRepository, pushClient, cleanupService);

    private Member member;
    private Character character;
    private Message saved;

    @BeforeEach
    void setUp() {
        TransactionSynchronizationManager.initSynchronization();

        member = mock(Member.class);
        when(member.getId()).thenReturn(1L);
        when(member.isPushEnabled()).thenReturn(true);
        character = mock(Character.class);
        when(character.getId()).thenReturn(2L);
        when(character.getName()).thenReturn("아야");
        saved = new Message(42L, MessageRole.ASSISTANT, "잘 지내?\n보고 싶었어");
        ReflectionTestUtils.setField(saved, "id", 501L);

        when(tokenRepository.findAllByMemberId(1L)).thenReturn(List.of(
                new PushToken(1L, "tok-phone", PushPlatform.ANDROID),
                new PushToken(1L, "tok-tablet", PushPlatform.IOS)));
        when(pushClient.send(anyList(), any())).thenReturn(new PushSendResult(2, List.of()));
    }

    @AfterEach
    void tearDown() {
        TransactionSynchronizationManager.clearSynchronization();
    }

    // 실제 트랜잭션 매니저가 하는 일: 커밋 뒤 등록된 동기화의 afterCommit을 부른다
    private static void commit() {
        for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
            sync.afterCommit();
        }
    }

    private static int registeredCount() {
        return TransactionSynchronizationManager.getSynchronizations().size();
    }

    @Test
    void 커밋_전에는_보내지_않고_커밋_뒤에_모든_기기로_보낸다() {
        service.sendAfterCommit(member, character, saved);

        verify(pushClient, never()).send(anyList(), any());
        assertThat(registeredCount()).isEqualTo(1);

        commit();

        ArgumentCaptor<List<String>> tokens = ArgumentCaptor.captor();
        ArgumentCaptor<PushNotification> notification = ArgumentCaptor.forClass(PushNotification.class);
        verify(pushClient).send(tokens.capture(), notification.capture());
        assertThat(tokens.getValue()).containsExactly("tok-phone", "tok-tablet");
        assertThat(notification.getValue().title()).isEqualTo("아야");
        assertThat(notification.getValue().body()).isEqualTo("잘 지내? 보고 싶었어");
        assertThat(notification.getValue().data())
                .containsEntry("conversationId", "42")
                .containsEntry("characterId", "2")
                .containsEntry("messageId", "501");
        verify(cleanupService, never()).deleteAll(anyList());
    }

    @Test
    void 수신_알림을_끈_회원에게는_보내지_않는다() {
        when(member.isPushEnabled()).thenReturn(false);

        service.sendAfterCommit(member, character, saved);
        commit();

        assertThat(registeredCount()).isZero();
        verify(tokenRepository, never()).findAllByMemberId(any());
        verify(pushClient, never()).send(anyList(), any());
    }

    @Test
    void 등록된_기기가_없으면_보내지_않는다() {
        when(tokenRepository.findAllByMemberId(1L)).thenReturn(List.of());

        service.sendAfterCommit(member, character, saved);
        commit();

        assertThat(registeredCount()).isZero();
        verify(pushClient, never()).send(anyList(), any());
    }

    @Test
    void 발송이_실패해도_예외를_올리지_않는다() {
        when(pushClient.send(anyList(), any())).thenThrow(new IllegalStateException("FCM 인증 실패"));

        service.sendAfterCommit(member, character, saved);
        commit();   // 예외가 여기서 올라오면 테스트 실패

        verify(cleanupService, never()).deleteAll(anyList());
    }

    @Test
    void 등록_해제된_토큰은_지운다() {
        when(pushClient.send(anyList(), any())).thenReturn(new PushSendResult(1, List.of("tok-tablet")));

        service.sendAfterCommit(member, character, saved);
        commit();

        verify(cleanupService).deleteAll(List.of("tok-tablet"));
    }

    @Test
    void 긴_본문은_앞부분만_담는다() {
        String longText = "가".repeat(150);

        assertThat(ProactivePushService.summarize(longText)).hasSize(ProactivePushService.BODY_MAX_LENGTH + 1)
                .endsWith("…");
        assertThat(ProactivePushService.summarize("짧은 글")).isEqualTo("짧은 글");
    }
}
