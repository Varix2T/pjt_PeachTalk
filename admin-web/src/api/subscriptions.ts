import { api } from './client'

// 관리자 구독·결제 현황 API (S15P31C109-342). 읽기 전용이다

// 구독 계약 상태. ACTIVE: 자동 갱신 중, CANCEL_SCHEDULED: 해지함(기간 끝까지 이용), ENDED: 끝남
export type SubscriptionStatus = 'ACTIVE' | 'CANCEL_SCHEDULED' | 'ENDED'

// 유료 구독 계약 한 건 (회원당 살아 있는 계약은 하나)
export type SubscriptionContract = {
  id: number
  memberId: number
  memberEmail: string
  memberNickname: string
  planCode: string
  status: SubscriptionStatus
  currentPeriodNo: number // 지금 몇 번째 결제 기간인지 (1부터)
  currentPeriodEnd: string // 현재 기간 끝 = 다음 결제 시각 (해지 예약이면 이용 종료 시각)
  startedAt: string
  canceledAt: string | null
  endedAt: string | null
  endType: SubscriptionEndType | null // 끝난 이유
}

// 계약이 끝난 이유. TERMINATED: 회원이 즉시 해지함 (남은 기간 환불, S15P31C109-385·387)
export type SubscriptionEndType = 'EXPIRED' | 'PAYMENT_FAILED' | 'WITHDRAWN' | 'TERMINATED'

export type PaymentStatus = 'READY' | 'APPROVED' | 'FAILED' | 'CANCELED'

// 즉시 해지 환불 상태 (S15P31C109-387). REQUESTED: 처리 중, DONE: 완료, FAILED: 실패(자동으로 다시 하지 않음)
export type RefundStatus = 'REQUESTED' | 'DONE' | 'FAILED'

// 결제 한 건의 환불. 부분 취소라 결제 상태는 APPROVED, 결제 금액도 원래 금액 그대로다
export type PaymentRefund = {
  status: RefundStatus
  amount: number // 돌려준(돌려줄) 금액
  failureCode: string | null // 토스 코드, 또는 14일 동안 결과를 확인하지 못했으면 REFUND_UNCONFIRMED
  failureMessage: string | null
  requestedAt: string
  completedAt: string | null // 완료·실패한 시각 (처리 중이면 null)
}

export type PaymentRecord = {
  id: number
  memberId: number
  memberEmail: string
  memberNickname: string
  orderId: string
  provider: string
  planCode: string
  amount: number
  status: PaymentStatus
  periodNo: number // 1이면 첫 결제, 2 이상이면 자동 갱신 결제
  failureCode: string | null
  failureMessage: string | null
  createdAt: string
  approvedAt: string | null
  refund: PaymentRefund | null // 즉시 해지 환불이 없으면 null
}

// 목록 응답 공통 모양. page는 0부터 센다
export type PageResult<T> = {
  items: T[]
  page: number
  size: number
  totalElements: number
}

type ListQuery<S> = { status?: S; page: number; size: number }

function toQuery(query: ListQuery<string>, extra: Record<string, string | undefined> = {}): string {
  const params = new URLSearchParams({ page: String(query.page), size: String(query.size) })
  if (query.status) {
    params.set('status', query.status)
  }
  for (const [key, value] of Object.entries(extra)) {
    if (value) {
      params.set(key, value)
    }
  }
  return params.toString()
}

// status를 주지 않으면 이용 중인 계약(자동 갱신 중 + 해지 예약)만 온다
export function listSubscriptions(query: ListQuery<SubscriptionStatus>): Promise<PageResult<SubscriptionContract>> {
  return api(`/admin/subscriptions?${toQuery(query)}`)
}

// status를 주지 않으면 모든 상태의 결제가 온다
// refundStatus를 주면 환불이 그 상태인 결제만 온다 (387. 예: 환불 실패만 보기)
export function listPayments(
  query: ListQuery<PaymentStatus> & { refundStatus?: RefundStatus },
): Promise<PageResult<PaymentRecord>> {
  return api(`/admin/payments?${toQuery(query, { refundStatus: query.refundStatus })}`)
}
