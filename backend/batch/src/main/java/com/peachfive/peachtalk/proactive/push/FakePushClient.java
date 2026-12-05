package com.peachfive.peachtalk.proactive.push;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

// FCM 없이 발송 흐름을 확인할 때 쓰는 가짜 클라이언트. peachtalk.push.client=fake 이거나 값이 없으면 등록된다
// 보내지 않고 로그만 남기며, 모든 토큰이 성공한 것으로 답한다
@Component
@ConditionalOnProperty(name = "peachtalk.push.client", havingValue = "fake", matchIfMissing = true)
public class FakePushClient implements PushClient {

    private static final Logger log = LoggerFactory.getLogger(FakePushClient.class);

    @Override
    public PushSendResult send(List<String> tokens, PushNotification notification) {
        log.info("[가짜 푸시] tokens={}, title={}, body={}, data={}",
                tokens.size(), notification.title(), notification.body(), notification.data());
        return new PushSendResult(tokens.size(), List.of());
    }
}
