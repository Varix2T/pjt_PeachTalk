package com.peachfive.peachtalk.proactive.push;

import com.peachfive.peachtalk.character.entity.Character;
import com.peachfive.peachtalk.chat.entity.Message;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.entity.PushToken;
import com.peachfive.peachtalk.user.repository.PushTokenRepository;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 선제발화 메시지를 저장한 뒤 회원의 기기로 푸시를 보낸다 (S15P31C109-280, 설계: backend/docs/proactive-message.md 10절).
 *
 * 왜 커밋 뒤에 보내나: 앱은 알림을 누르면 메인 API로 그 대화의 메시지를 조회한다. 트랜잭션 안에서 보내면
 * 알림이 먼저 도착해 아직 커밋되지 않은 메시지를 조회할 수 있고, 커밋이 실패하면 없는 메시지의 알림이 남는다.
 * 그래서 TransactionSynchronization.afterCommit에 등록한다 (발송 잡은 Tasklet이라 계획 1건 = 트랜잭션 1개).
 *
 * 보내지 않는 경우: 회원이 "새 메시지 수신 알림"을 껐거나(push_enabled=false) 등록된 토큰이 없을 때.
 * 실패 정책: 푸시 실패는 WARN 로그만 남기고 계획은 SENT 그대로 둔다 (메시지는 이미 저장됐고 앱이 열리면 보인다).
 * FCM이 등록 해제됐다고 답한 토큰은 새 트랜잭션으로 지운다 (PushTokenCleanupService).
 */
@Service
public class ProactivePushService {

    private static final Logger log = LoggerFactory.getLogger(ProactivePushService.class);
    // 알림 본문은 메시지 앞부분만. 한두 줄이면 충분하고 전체는 앱에서 본다
    static final int BODY_MAX_LENGTH = 100;

    private final PushTokenRepository pushTokenRepository;
    private final PushClient pushClient;
    private final PushTokenCleanupService cleanupService;

    public ProactivePushService(PushTokenRepository pushTokenRepository, PushClient pushClient,
                                PushTokenCleanupService cleanupService) {
        this.pushTokenRepository = pushTokenRepository;
        this.pushClient = pushClient;
        this.cleanupService = cleanupService;
    }

    // 트랜잭션 안에서 부른다. 토큰·설정은 지금 읽고, 실제 발송은 커밋 뒤에 한다
    public void sendAfterCommit(Member member, Character character, Message saved) {
        if (!member.isPushEnabled()) {
            log.info("푸시 생략(수신 알림 끔): member={}, message={}", member.getId(), saved.getId());
            return;
        }
        List<String> tokens = pushTokenRepository.findAllByMemberId(member.getId()).stream()
                .map(PushToken::getToken)
                .toList();
        if (tokens.isEmpty()) {
            log.info("푸시 생략(등록된 기기 없음): member={}, message={}", member.getId(), saved.getId());
            return;
        }
        PushNotification notification = new PushNotification(character.getName(), summarize(saved.getText()),
                Map.of("conversationId", String.valueOf(saved.getConversationId()),
                        "characterId", String.valueOf(character.getId()),
                        "messageId", String.valueOf(saved.getId())));

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                send(member.getId(), tokens, notification);
            }
        });
    }

    private void send(Long memberId, List<String> tokens, PushNotification notification) {
        PushSendResult result;
        try {
            result = pushClient.send(tokens, notification);
        } catch (RuntimeException e) {
            // 계획은 이미 SENT로 커밋됐다. 푸시만 못 간 것이므로 되돌리지 않는다
            log.warn("푸시 발송 실패 member={}, message={}: {}", memberId, notification.data().get("messageId"), e.toString());
            return;
        }
        log.info("푸시 발송: member={}, message={}, success={}/{}, unregistered={}", memberId,
                notification.data().get("messageId"), result.successCount(), tokens.size(),
                result.unregisteredTokens().size());
        if (!result.unregisteredTokens().isEmpty()) {
            try {
                cleanupService.deleteAll(result.unregisteredTokens());
            } catch (RuntimeException e) {
                log.warn("죽은 기기 토큰 삭제 실패 member={}: {}", memberId, e.toString());
            }
        }
    }

    // 본문 앞부분만. 줄바꿈은 공백으로 (알림 한 줄 표시)
    static String summarize(String text) {
        String oneLine = text.replace('\n', ' ').strip();
        return oneLine.length() <= BODY_MAX_LENGTH ? oneLine : oneLine.substring(0, BODY_MAX_LENGTH) + "…";
    }
}
