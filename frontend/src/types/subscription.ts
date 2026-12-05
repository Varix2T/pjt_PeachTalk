export type PlanTier = 'FREE' | 'PRO' | 'MAX';

export interface SubscriptionPlan {
  id: PlanTier;
  name: string;
  badge?: string;
  priceText: string;
  benefits: string[];
  isCurrent?: boolean;
}

// 즉시 해지 환불 상태 (서버 payment_refunds.status, S15P31C109-385)
// REQUESTED: 처리 중(서버가 토스 결과를 확인하는 중), DONE: 환불 완료, FAILED: 환불 실패(관리자 확인)
export type RefundStatus = 'REQUESTED' | 'DONE' | 'FAILED';

// GET /payments의 결제 한 건 (S15P31C109-291, 서버 PAY-2). 승인된 결제만 온다
export interface PaymentHistoryItem {
  paymentId: string;
  orderName: string;           // 예: 피치톡 Pro 1개월
  planCode: PlanTier;
  amount: number;              // 원
  type: 'FIRST' | 'RENEWAL';   // 첫 결제 / 자동 갱신 결제
  approvedAt: string;          // 승인 시각 (+09:00)
  // 결제할 때 쓴 카드. 카드를 지워도 남는다. 카드 정보가 없으면 null, 한쪽 값만 없을 수도 있다
  card: { company: string | null; maskedNumber: string | null } | null;
  // 이 결제의 즉시 해지 환불 상태 (S15P31C109-385·388). 환불이 없으면 null. 금액은 오지 않는다
  refundStatus: RefundStatus | null;
}

// 즉시 해지 환불 미리보기 (GET /subscriptions/me/terminate/preview, 서버 SUB-7)
// 계산만 한 값이다. 자정이 지나면 달라질 수 있고, 실제 환불액은 해지 응답(TerminateResult)이 기준이다
export interface TerminatePreview {
  planCode: PlanTier;
  paidAmount: number;          // 이번 이용 기간에 결제한 금액 (원)
  periodStartedAt: string;     // 이용 기간 시작 (+09:00)
  periodEndsAt: string;        // 원래 이용 기간 끝 (+09:00)
  remainingDays: number;       // 환불되는 남은 일수 (오늘은 쓴 날로 친다)
  totalDays: number;
  refundAmount: number;        // 0이면 환불 없음
}

// 즉시 해지 결과 (POST /subscriptions/me/terminate, 서버 SUB-6)
// subscription: 해지 뒤 내 구독 (바로 FREE). refund: 환불이 없으면(0원) null
export interface TerminateResult {
  subscription: MySubscription;
  refund: { refundId: string; amount: number; status: RefundStatus } | null;
}

export interface PaymentHistoryPage {
  items: PaymentHistoryItem[];
  page: number;
  hasNext: boolean;
}

export interface SavedCard {
  cardId: string;
  company: string;
  maskedNumber: string;
  inUse: boolean;
}
export interface MySubscription {
  planCode: PlanTier;
  status: 'ACTIVE' | 'CANCEL_SCHEDULED' | null;
  startedAt: string | null;
  expiresAt: string | null;
  autoRenew: boolean;
  nextBillingAt: string | null;
  card: Omit<SavedCard, 'inUse'> | null;
  // 갱신 대기 중 (S15P31C109-299). 기간이 끝났는데 갱신 결제가 아직 반영되지 않았다. 이때 expiresAt은 방금 끝난 기간의 끝
  renewalPending: boolean;
}
// 오늘 사용량 (GET /subscriptions/me/usage, 서버 SUB-3·S15P31C109-222)
// chat: 하루 채팅 한도. 지금 플랜에 채팅 한도가 없으면(기능 미제공) null → 0회로 본다
export interface TodayUsage {
  planCode: PlanTier;
  resetsAt: string;            // 다음 날 0시 (+09:00). 이 시각부터 사용량이 0에서 다시 시작
  chat: { limit: number; used: number; remaining: number } | null;
}
export interface PaymentOrder {
  orderId: string;
  orderName: string;
  planCode: PlanTier;
  amount: number;
  customerKey: string;
}
export type StartSubscription = { orderId: string } & (
  { cardId: string; customerKey?: never; authKey?: never }
  | { customerKey: string; authKey: string; cardId?: never }
);
