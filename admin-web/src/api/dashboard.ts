import { api } from './client'

// 관리자 대시보드 API (S15P31C109-343). 화면을 열 때 서버가 DB에서 바로 센 숫자다
// "오늘"·"이번 달"·"최근 7일"은 한국 시간 기준이고, 최근 7일은 오늘을 포함한 7일이다

export type Dashboard = {
  generatedAt: string // 집계한 시각
  members: {
    total: number // 탈퇴를 뺀 회원 (정상 + 이용 제한)
    active: number
    suspended: number
    withdrawn: number
    joinedToday: number
  }
  subscriptions: {
    plans: { planCode: string; planName: string; members: number }[] // 플랜별 현재 이용 회원 수
    // 이번 달 매출 (원) = 이번 달 승인된 결제 금액 − refundedThisMonth (387)
    // 환불은 완료된 달에서 빼므로, 지난달 결제를 이번 달에 많이 환불하면 음수가 될 수 있다
    revenueThisMonth: number
    refundedThisMonth: number // 이번 달 완료된 즉시 해지 환불 합계 (원). 처리 중·실패는 넣지 않는다
  }
  chat: {
    userMessagesToday: number // 차단된 메시지 포함
    assistantMessagesToday: number
    blockedMessagesToday: number
    activeMembersToday: number // 오늘 메시지를 보낸 회원 수
  }
  // hidden: 관리자가 숨긴 캐릭터 (404). 숨겨도 지난 이용 숫자는 그대로 온다
  characters: { characterId: number; name: string; hidden: boolean; conversations: number; messagesLast7Days: number }[]
  proactive: {
    sentLast7Days: number
    repliedLast7Days: number
    skippedLast7Days: number
    canceledLast7Days: number
    replyRate: number | null // 답장 받은 수 ÷ 보낸 수 (0~1). 보낸 게 없으면 null
  }
  voice: {
    ttsToday: number // 오늘 음성 듣기(합성) 횟수
  }
}

export function getDashboard(): Promise<Dashboard> {
  return api<Dashboard>('/admin/dashboard')
}
