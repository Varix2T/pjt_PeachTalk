import type { MySubscription, PaymentHistoryItem, PaymentHistoryPage, PaymentOrder, PlanTier, RefundStatus, SavedCard, StartSubscription, SubscriptionPlan, TerminatePreview, TerminateResult, TodayUsage } from '../types/subscription';
import { ApiError, apiRequest } from './apiClient';
import { id, invalidResponse, record, string } from './apiValidation';

// 결제 내역 한 번에 불러오는 개수 (서버 기본 20, 최대 50)
export const PAYMENT_HISTORY_PAGE_SIZE = 20;

// 구독 시작은 서버가 토스에 빌링키 발급·결제를 차례로 요청한다 (토스 읽기 대기 각 60초).
// 앱이 먼저 시간 초과로 끊어도 결제는 서버에서 계속될 수 있으므로 "결제 확인 중"으로 안내한다
export const START_SUBSCRIPTION_TIMEOUT_MS = 60000;

// 즉시 해지도 서버가 토스에 부분 취소를 요청한다 (토스 읽기 대기 60초). 구독 시작과 같은 이유로 길게 기다린다
export const TERMINATE_TIMEOUT_MS = 60000;

// 구독 시작(주문 생성 포함) 실패를 화면 처리 방식별로 나눈다 (S15P31C109-289)
// - cardRejected: 카드 거절. 다른 카드로 새 주문부터 다시
// - pending: 결과를 알 수 없음(토스 장애·시간 초과·연결 끊김). 서버가 나중에 결과를 반영하므로(233) 바로 재결제하지 않는다
// - alreadySubscribed: 이미 유료 구독 중. 구독 정보를 다시 불러온다
// - restart: 주문 만료(30분)·주문 없음·결제 정보 불일치. 처음부터 다시
// - other: 그 밖의 오류. 서버 메시지를 보여 준다
export type SubscribeErrorKind = 'cardRejected' | 'pending' | 'alreadySubscribed' | 'restart' | 'other';

export function describeSubscribeError(error: unknown): { kind: SubscribeErrorKind; message: string } {
  const code = error instanceof ApiError ? error.code : '';
  const status = error instanceof ApiError ? error.status : undefined;
  if (code === 'PAYMENT_FAILED') {
    return { kind: 'cardRejected', message: '카드 결제가 승인되지 않았어요. 다른 카드로 다시 시도해 주세요.' };
  }
  if (code === 'PG_UNAVAILABLE' || code === 'REQUEST_TIMEOUT' || code === 'NETWORK_ERROR') {
    return { kind: 'pending', message: '결제 결과를 확인하고 있어요. 결제가 승인됐다면 잠시 후 구독에 자동으로 반영돼요. 다시 결제하지 말고 나중에 구독 화면에서 확인해 주세요.' };
  }
  if (code === 'ALREADY_SUBSCRIBED') {
    // 다른 플랜으로 바꾸려면 즉시 해지(결제 내역 화면의 '지금 해지', S15P31C109-388)부터 해야 한다
    return { kind: 'alreadySubscribed', message: '이미 유료 플랜을 이용 중이에요. 결제 내역에서 해지 후 다시 결제해 주세요.' };
  }
  if (code === 'ORDER_NOT_FOUND' || (status === 400 && code === 'VALIDATION_FAILED')) {
    return { kind: 'restart', message: '결제 정보가 만료되었어요. 처음부터 다시 시도해 주세요.' };
  }
  return { kind: 'other', message: error instanceof Error && error.message ? error.message : '결제 처리에 실패했어요.' };
}

// 저장 카드 삭제 실패 안내 (S15P31C109-293). 사용 중·이미 없음은 목록이 바뀐 것이므로 다시 불러온다
export function describeCardDeleteError(error: unknown): { message: string; shouldReload: boolean } {
  const code = error instanceof ApiError ? error.code : '';
  if (code === 'CARD_IN_USE') {
    return { message: '자동 결제에 사용 중인 카드는 삭제할 수 없어요.', shouldReload: true };
  }
  if (code === 'CARD_NOT_FOUND') {
    return { message: '이미 삭제된 카드예요.', shouldReload: true };
  }
  return { message: error instanceof Error && error.message ? error.message : '카드를 삭제하지 못했어요.', shouldReload: false };
}

const planCode = (value: unknown): PlanTier => ['FREE', 'PRO', 'MAX'].includes(string(value)) ? value as PlanTier : invalidResponse();
const date = (value: unknown) => value === null ? null : string(value);

function parseSubscription(value: unknown): MySubscription {
  const data = record(value);
  if (data.status !== null && !['ACTIVE', 'CANCEL_SCHEDULED'].includes(string(data.status))) return invalidResponse();
  if (typeof data.autoRenew !== 'boolean') return invalidResponse();
  // renewalPending은 299에서 추가됐다. 그 전 서버는 보내지 않으므로 없으면 false로 본다
  if (data.renewalPending !== undefined && typeof data.renewalPending !== 'boolean') return invalidResponse();
  const card = data.card === null ? null : record(data.card);
  return { planCode: planCode(data.planCode), status: data.status as MySubscription['status'],
    startedAt: date(data.startedAt), expiresAt: date(data.expiresAt), autoRenew: data.autoRenew,
    nextBillingAt: date(data.nextBillingAt), card: card ? {
      cardId: id(card.cardId), company: string(card.company), maskedNumber: string(card.maskedNumber),
    } : null, renewalPending: data.renewalPending === true };
}

// 구독 해지 실패 안내 (S15P31C109-290). 409 두 가지는 서버 상태가 화면과 달라진 것이므로 구독 정보를 다시 불러온다
export function describeCancelError(error: unknown): { message: string; shouldReload: boolean } {
  const code = error instanceof ApiError ? error.code : '';
  if (code === 'NO_PAID_SUBSCRIPTION') return { message: '해지할 유료 구독이 없어요.', shouldReload: true };
  if (code === 'ALREADY_CANCELED') return { message: '이미 해지 예약된 구독이에요.', shouldReload: true };
  return { message: error instanceof Error && error.message ? error.message : '구독을 해지하지 못했어요.', shouldReload: false };
}

// 즉시 해지·환불 미리보기 실패 안내 (S15P31C109-388)
// - shouldReload: 서버 상태가 화면과 달라졌을 수 있다. 구독 정보를 다시 불러온다
//   시간 초과·연결 끊김은 서버에서 해지가 끝났을 수 있으므로 다시 해지하지 말고 다시 불러와 확인한다
export function describeTerminateError(error: unknown): { message: string; shouldReload: boolean } {
  const code = error instanceof ApiError ? error.code : '';
  if (code === 'NO_PAID_SUBSCRIPTION') return { message: '해지할 유료 구독이 없어요.', shouldReload: true };
  if (code === 'RENEWAL_PAYMENT_IN_PROGRESS') {
    return { message: '자동 갱신 결제를 확인하고 있어요. 잠시 후 다시 시도해 주세요.', shouldReload: true };
  }
  if (code === 'REQUEST_TIMEOUT' || code === 'NETWORK_ERROR') {
    return { message: '해지 결과를 확인하지 못했어요. 다시 해지하지 말고 잠시 후 내 구독을 확인해 주세요.', shouldReload: true };
  }
  return { message: error instanceof Error && error.message ? error.message : '구독을 해지하지 못했어요.', shouldReload: false };
}

const refundStatus = (value: unknown): RefundStatus =>
  ['REQUESTED', 'DONE', 'FAILED'].includes(string(value)) ? value as RefundStatus : invalidResponse();
const count = (value: unknown): number =>
  typeof value === 'number' && Number.isSafeInteger(value) && value >= 0 ? value : invalidResponse();

function parseTerminatePreview(value: unknown): TerminatePreview {
  const data = record(value);
  const preview = { planCode: planCode(data.planCode), paidAmount: count(data.paidAmount),
    periodStartedAt: string(data.periodStartedAt), periodEndsAt: string(data.periodEndsAt),
    remainingDays: count(data.remainingDays), totalDays: count(data.totalDays), refundAmount: count(data.refundAmount) };
  if (preview.remainingDays > preview.totalDays || preview.refundAmount > preview.paidAmount) return invalidResponse();
  return preview;
}

function parseTerminateResult(value: unknown): TerminateResult {
  const data = record(value);
  const refund = data.refund === null ? null : record(data.refund);
  return { subscription: parseSubscription(data.subscription), refund: refund ? {
    refundId: id(refund.refundId), amount: count(refund.amount), status: refundStatus(refund.status),
  } : null };
}

// 서버 시각(+09:00)의 날짜 부분을 그대로 쓴다. 기기 시간대로 바꾸지 않는다 (예: 2026-11-06T00:00:00+09:00 → 2026.11.06)
export function formatServerDate(value: string | null): string {
  const match = value ? /^(\d{4})-(\d{2})-(\d{2})/.exec(value) : null;
  return match ? `${match[1]}.${match[2]}.${match[3]}` : '-';
}

// 서버 시각(+09:00)의 날짜·시각을 그대로 쓴다 (예: 2026-11-06T14:30:12+09:00 → 2026.11.06 14:30)
export function formatServerDateTime(value: string | null): string {
  const match = value ? /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})/.exec(value) : null;
  return match ? `${match[1]}.${match[2]}.${match[3]} ${match[4]}:${match[5]}` : '-';
}

const nullableString = (value: unknown) => value === null ? null : string(value);

function parsePaymentHistoryItem(value: unknown): PaymentHistoryItem {
  const item = record(value);
  if (typeof item.amount !== 'number' || !Number.isSafeInteger(item.amount) || item.amount < 0) return invalidResponse();
  if (item.type !== 'FIRST' && item.type !== 'RENEWAL') return invalidResponse();
  const card = item.card === null ? null : record(item.card);
  return { paymentId: id(item.paymentId), orderName: string(item.orderName), planCode: planCode(item.planCode),
    amount: item.amount, type: item.type, approvedAt: string(item.approvedAt),
    card: card ? { company: nullableString(card.company), maskedNumber: nullableString(card.maskedNumber) } : null,
    // refundStatus는 385에서 추가됐다. 그 전 서버는 보내지 않으므로 없으면 환불 없음(null)으로 본다
    refundStatus: item.refundStatus === undefined || item.refundStatus === null ? null : refundStatus(item.refundStatus) };
}

export const subscriptionService = {
  async getPlans(): Promise<SubscriptionPlan[]> {
    const data = record(await apiRequest('/plans'));
    if (!Array.isArray(data.plans)) return invalidResponse();
    return data.plans.map((value) => {
      const plan = record(value);
      const limits = record(plan.limits);
      if (typeof plan.monthlyPrice !== 'number' || !Number.isSafeInteger(plan.monthlyPrice) || plan.monthlyPrice < 0) return invalidResponse();
      const benefits = Object.entries(limits).flatMap(([key, value]) => {
        if (typeof value !== 'number' || !Number.isSafeInteger(value) || value < 0) return invalidResponse();
        // 한도 키는 서버 PlanService 기준 (chatDaily·ttsDaily). 모르는 키는 표시하지 않는다
        const label = key === 'chatDaily' ? '월 채팅' : key === 'ttsDaily' ? '월 음성' : null;
        return label ? [label + ' ' + value + '회'] : [];
      });
      return { id: planCode(plan.planCode), name: string(plan.name), priceText: plan.monthlyPrice.toLocaleString('ko-KR') + '원',
        benefits };
    });
  },
  async getMySubscription(): Promise<MySubscription> {
    return parseSubscription(await apiRequest('/subscriptions/me'));
  },
  async createOrder(code: PlanTier): Promise<PaymentOrder> {
    const data = record(await apiRequest('/payments/orders', { method: 'POST', json: { planCode: code } }));
    if (typeof data.amount !== 'number' || !Number.isSafeInteger(data.amount) || data.amount < 0) return invalidResponse();
    return { orderId: string(data.orderId), orderName: string(data.orderName), planCode: planCode(data.planCode),
      amount: data.amount, customerKey: string(data.customerKey) };
  },
  async startSubscription(input: StartSubscription): Promise<MySubscription> {
    return parseSubscription(await apiRequest('/subscriptions', { method: 'POST', json: input, timeoutMs: START_SUBSCRIPTION_TIMEOUT_MS }));
  },
  // 저장 카드로 구독 시작: 주문 생성 → 구독 시작(cardId)
  async subscribeWithSavedCard(code: PlanTier, cardId: string): Promise<MySubscription> {
    const order = await this.createOrder(code);
    return this.startSubscription({ orderId: order.orderId, cardId: id(cardId) });
  },
  // 새 카드로 구독 시작: 주문(createOrder)의 customerKey로 토스 카드 등록창을 연 뒤, 돌려받은 authKey로 호출한다
  // authKey는 한 번만 쓸 수 있으므로 실패해도 같은 값으로 다시 부르지 않는다 (다시 시도는 새 주문부터)
  async subscribeWithNewCard(order: PaymentOrder, authKey: string): Promise<MySubscription> {
    if (!authKey.trim()) return invalidResponse();
    return this.startSubscription({ orderId: order.orderId, customerKey: order.customerKey, authKey });
  },
  async cancelSubscription(): Promise<MySubscription> {
    return parseSubscription(await apiRequest('/subscriptions/me/cancel', { method: 'POST' }));
  },
  // 즉시 해지 환불 미리보기 (S15P31C109-388, 서버 SUB-7). 아무것도 바꾸지 않는다
  async getTerminatePreview(): Promise<TerminatePreview> {
    return parseTerminatePreview(await apiRequest('/subscriptions/me/terminate/preview'));
  },
  // 즉시 해지 (S15P31C109-388, 서버 SUB-6). 계약을 바로 끝내고 남은 기간을 환불한다
  // 실패해도 자동으로 다시 보내지 않는다 (POST는 자동 재시도하지 않는다. 결과는 describeTerminateError로 안내)
  async terminateSubscription(): Promise<TerminateResult> {
    return parseTerminateResult(await apiRequest('/subscriptions/me/terminate', { method: 'POST', timeoutMs: TERMINATE_TIMEOUT_MS }));
  },
  async getCards(): Promise<SavedCard[]> {
    const data = record(await apiRequest('/cards'));
    if (!Array.isArray(data.cards)) return invalidResponse();
    return data.cards.map((value) => {
      const card = record(value);
      if (typeof card.inUse !== 'boolean') return invalidResponse();
      return { cardId: id(card.cardId), company: string(card.company), maskedNumber: string(card.maskedNumber), inUse: card.inUse };
    });
  },
  async deleteCard(cardId: string): Promise<void> {
    await apiRequest('/cards/' + id(cardId), { method: 'DELETE' });
  },
  // 오늘 사용량 (S15P31C109-292). usages 중 CHAT만 쓴다. 다른 종류(TTS 등)는 나중에 추가돼도 무시한다
  async getTodayUsage(): Promise<TodayUsage> {
    const data = record(await apiRequest('/subscriptions/me/usage'));
    if (!Array.isArray(data.usages)) return invalidResponse();
    const count = (value: unknown) => typeof value === 'number' && Number.isSafeInteger(value) && value >= 0 ? value : invalidResponse();
    const chat = data.usages.map(record).find((usage) => usage.usageType === 'CHAT');
    return { planCode: planCode(data.planCode), resetsAt: string(data.resetsAt),
      chat: chat ? { limit: count(chat.limit), used: count(chat.used), remaining: count(chat.remaining) } : null };
  },
  // 내 결제 내역 (S15P31C109-291). 승인된 결제만 승인 시각 최신순, page는 0부터. 전체 개수 대신 hasNext로 다음 페이지를 안다
  async getPaymentHistory(page = 0): Promise<PaymentHistoryPage> {
    if (!Number.isSafeInteger(page) || page < 0) return invalidResponse();
    const data = record(await apiRequest(`/payments?page=${page}&size=${PAYMENT_HISTORY_PAGE_SIZE}`));
    if (!Array.isArray(data.items) || typeof data.hasNext !== 'boolean') return invalidResponse();
    return { items: data.items.map(parsePaymentHistoryItem), page, hasNext: data.hasNext };
  },
};
