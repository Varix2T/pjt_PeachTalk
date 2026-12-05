// 결과를 모르는 결제(502 PG_UNAVAILABLE·시간 초과·연결 끊김)가 있었는지 기억한다 (S15P31C109-289).
// 구독 화면과 결제 수단 선택 화면이 함께 쓴다. 앱이 켜져 있는 동안만 남는다.
// 서버가 40분 뒤부터 10분마다 결과를 반영하므로(233) 50분 동안 안내하고, 유료 플랜이 확인되면 지운다.
export const PENDING_NOTICE_MS = 50 * 60 * 1000;

let pendingPaymentAt: number | null = null;

export const markPaymentPending = (now = Date.now()) => { pendingPaymentAt = now; };
export const clearPaymentPending = () => { pendingPaymentAt = null; };
export const hasPendingPayment = (now = Date.now()) =>
  pendingPaymentAt !== null && now - pendingPaymentAt < PENDING_NOTICE_MS;
