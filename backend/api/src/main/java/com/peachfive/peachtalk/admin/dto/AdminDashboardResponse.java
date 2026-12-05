package com.peachfive.peachtalk.admin.dto;

import java.time.OffsetDateTime;
import java.util.List;

// 관리자 대시보드 응답 (GET /api/admin/dashboard, S15P31C109-343)
// 화면을 열 때 DB에서 바로 센 숫자다. 통계 테이블·집계 배치는 없다
// "오늘"·"이번 달"·"최근 7일"은 서비스 시간대(한국 시간) 기준이고, 최근 7일은 오늘을 포함한 7일이다
public record AdminDashboardResponse(
        OffsetDateTime generatedAt,
        Members members,
        Subscriptions subscriptions,
        Chat chat,
        List<CharacterUsage> characters,
        Proactive proactive,
        Voice voice) {

    // total: 탈퇴를 뺀 회원 (active + suspended). joinedToday: 오늘 가입한 회원 (지금 상태와 상관없이)
    public record Members(long total, long active, long suspended, long withdrawn, long joinedToday) {
    }

    // plans: 플랜별 지금 이용 중인 회원 수
    // revenueThisMonth: 이번 달 매출 (원) = 이번 달 승인된 결제 금액 − refundedThisMonth (S15P31C109-387)
    //   환불은 완료된 달에서 빼므로, 지난달 결제를 이번 달에 많이 환불하면 음수가 될 수 있다
    // refundedThisMonth: 이번 달 완료된 즉시 해지 환불 금액 합계 (원). 처리 중·실패한 환불은 넣지 않는다
    public record Subscriptions(List<PlanMembers> plans, long revenueThisMonth, long refundedThisMonth) {
    }

    // 유료 플랜: 살아 있는 자동 갱신 계약 수 (자동 갱신 중 + 해지 예약). 무료 플랜: 탈퇴하지 않은 회원 중 유료가 아닌 사람
    public record PlanMembers(String planCode, String planName, long members) {
    }

    // 오늘 만들어진 메시지. userMessagesToday는 차단된 메시지도 포함한다. activeMembersToday: 오늘 메시지를 보낸 회원 수
    public record Chat(long userMessagesToday, long assistantMessagesToday, long blockedMessagesToday,
                       long activeMembersToday) {
    }

    // hidden: 관리자가 숨긴 캐릭터면 true (404). 숨겨도 지난 이용 숫자는 그대로 보여 주고 화면이 "숨김"으로 표시한다
    public record CharacterUsage(Long characterId, String name, boolean hidden, long conversations,
                                 long messagesLast7Days) {
    }

    // 최근 7일에 보낼 차례였던 선제발화 계획의 결과. replyRate = 답장 받은 수 ÷ 보낸 수 (0~1). 보낸 게 없으면 null
    public record Proactive(long sentLast7Days, long repliedLast7Days, long skippedLast7Days, long canceledLast7Days,
                            Double replyRate) {
    }

    // 오늘 음성 듣기(합성) 횟수. 실패해 돌려준 횟수는 빠진 값이다
    public record Voice(long ttsToday) {
    }
}
