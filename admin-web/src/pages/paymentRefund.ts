import type { PaymentRefund, RefundStatus } from '../api/subscriptions'

// 결제 목록의 즉시 해지 환불 표시 (S15P31C109-387)

// 환불 상태를 화면에 보여 주는 이름과 색. 실패는 관리자가 직접 확인할 대상이라 빨간색
// 결제 상태 색(승인 초록·취소 주황)과 겹치지 않게 완료는 보라, 처리 중은 노랑
export const REFUND_STATUS_VIEW: Record<RefundStatus, { label: string; color: string }> = {
  DONE: { label: '환불 완료', color: 'purple' },
  REQUESTED: { label: '환불 처리 중', color: 'gold' },
  FAILED: { label: '환불 실패', color: 'red' },
}

// 환불 상태 선택 상자에 넣는 목록. 실패를 맨 앞에 둔다 (가장 자주 찾는 것)
export const REFUND_STATUS_OPTIONS = (['FAILED', 'REQUESTED', 'DONE'] as RefundStatus[]).map((status) => ({
  value: status,
  label: `${REFUND_STATUS_VIEW[status].label}만`,
}))

// 서버가 14일 동안 토스 결과를 확인하지 못해 재시도를 멈춘 경우 (RefundRecoveryService.UNCONFIRMED_CODE)
export const REFUND_UNCONFIRMED = 'REFUND_UNCONFIRMED'

// 환불 금액 표시. 결제 금액 아래에 붙인다
export function refundAmountText(refund: PaymentRefund): string {
  return `환불 ${refund.amount.toLocaleString()}원`
}

// 실패한 환불의 이유. 실패가 아니면 null
// REFUND_UNCONFIRMED는 토스가 거절한 게 아니라 결과를 모르는 것이다: 실제로는 환불됐을 수도 있어 토스에서 먼저 확인해야 한다
export function refundFailureText(refund: PaymentRefund): string | null {
  if (refund.status !== 'FAILED') {
    return null
  }
  if (refund.failureCode === REFUND_UNCONFIRMED) {
    return '결과 확인 안 됨 · 토스에서 환불 여부 확인 필요'
  }
  const reason = refund.failureMessage ?? refund.failureCode
  return reason ? `토스 거절: ${reason}` : '토스 거절'
}
