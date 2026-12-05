package com.peachfive.peachtalk.proactive.push;

import com.peachfive.peachtalk.user.repository.PushTokenRepository;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * FCM이 등록 해제됐다고 답한 토큰을 지운다. 푸시는 발송 잡 트랜잭션이 커밋된 뒤(afterCommit)에 보내는데,
 * afterCommit 안에서 쓴 DB 변경은 더 이상 커밋되지 않는다 (Spring TransactionSynchronization 규칙).
 * 그래서 새 트랜잭션(REQUIRES_NEW)으로 따로 지운다. 별도 빈인 이유: 같은 클래스 안에서 부르면 @Transactional이 적용되지 않는다.
 */
@Service
public class PushTokenCleanupService {

    private final PushTokenRepository pushTokenRepository;

    public PushTokenCleanupService(PushTokenRepository pushTokenRepository) {
        this.pushTokenRepository = pushTokenRepository;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void deleteAll(List<String> tokens) {
        if (!tokens.isEmpty()) {
            pushTokenRepository.deleteAllByTokenIn(tokens);
        }
    }
}
