package com.peachfive.peachtalk.user.service;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

// [가짜 구현] 회원 탈퇴 알림. FastAPI에 실제로 전달하지 않는다 → 탈퇴 회원의 장기기억은 그대로 남는다
// FastAPI 쪽 API·계약이 아직 없다 (S15P31C109-85 연동 계약, 윤성용)
// 계약이 정해지면 FastApiAiMemberEventClient를 추가하고 AI_MEMBER_EVENT_CLIENT=fastapi로 바꾼다
// 그때 아래 WARN 로그로 이 기간에 탈퇴한 회원을 찾아 한 번 전달해야 한다
//
// peachtalk.ai.member-event-client=fake 이거나 값이 없으면 등록된다
// 채팅용 peachtalk.ai.client와 설정을 따로 둔다: 채팅만 fastapi로 바꿔도 이 가짜는 계속 쓰인다
@Component
@ConditionalOnProperty(name = "peachtalk.ai.member-event-client", havingValue = "fake", matchIfMissing = true)
public class FakeAiMemberEventClient implements AiMemberEventClient {

    private static final Logger log = LoggerFactory.getLogger(FakeAiMemberEventClient.class);

    // 테스트에서 "알림이 갔는지"를 확인하는 기록 (탈퇴 한 건당 하나라 크게 늘지 않는다)
    private final List<WithdrawalNotice> withdrawalNotices = new CopyOnWriteArrayList<>();

    @Override
    public void notifyWithdrawn(Long memberId, OffsetDateTime withdrawnAt) {
        withdrawalNotices.add(new WithdrawalNotice(memberId, withdrawnAt));
        log.warn("[가짜] 회원 탈퇴 알림 memberId={}, withdrawnAt={} — FastAPI 연동 전이라 전달하지 않음 (S15P31C109-85)",
                memberId, withdrawnAt);
    }

    // 테스트용: 지금까지 받은 탈퇴 알림
    public List<WithdrawalNotice> withdrawalNotices() {
        return List.copyOf(withdrawalNotices);
    }

    public boolean wasNotifiedWithdrawn(Long memberId) {
        return withdrawalNotices.stream().anyMatch(notice -> notice.memberId().equals(memberId));
    }

    public record WithdrawalNotice(Long memberId, OffsetDateTime withdrawnAt) {
    }
}
