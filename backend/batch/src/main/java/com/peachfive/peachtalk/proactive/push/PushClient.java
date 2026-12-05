package com.peachfive.peachtalk.proactive.push;

import java.util.List;

/**
 * 푸시 발송 클라이언트 (S15P31C109-280). 구현체는 설정 peachtalk.push.client 값으로 하나만 등록된다
 * (fake: FakePushClient, fcm: FcmPushClient). ProactiveAiClient와 같은 방식.
 * 토큰 단위 실패(등록 해제 등)는 결과에 담고, 전체 실패(인증·네트워크)는 RuntimeException으로 던진다.
 */
public interface PushClient {

    PushSendResult send(List<String> tokens, PushNotification notification);
}
