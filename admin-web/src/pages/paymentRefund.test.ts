import { describe, expect, it } from 'vitest'
import type { PaymentRefund } from '../api/subscriptions'
import { REFUND_STATUS_OPTIONS, refundAmountText, refundFailureText } from './paymentRefund'

function refund(patch: Partial<PaymentRefund>): PaymentRefund {
  return {
    status: 'DONE',
    amount: 3266,
    failureCode: null,
    failureMessage: null,
    requestedAt: '2026-11-13T10:00:00+09:00',
    completedAt: '2026-11-13T10:00:01+09:00',
    ...patch,
  }
}

describe('refundAmountText', () => {
  it('환불 금액을 천 단위로 끊어 보여 준다', () => {
    expect(refundAmountText(refund({ amount: 3266 }))).toBe('환불 3,266원')
  })
})

describe('refundFailureText', () => {
  it('완료·처리 중이면 이유가 없다', () => {
    expect(refundFailureText(refund({ status: 'DONE' }))).toBeNull()
    expect(refundFailureText(refund({ status: 'REQUESTED', completedAt: null }))).toBeNull()
  })

  it('결과를 확인하지 못한 실패는 토스에서 먼저 확인하라고 알린다 (환불됐을 수도 있다)', () => {
    const text = refundFailureText(
      refund({ status: 'FAILED', failureCode: 'REFUND_UNCONFIRMED', failureMessage: '14일 동안 확인하지 못했습니다.' }),
    )
    expect(text).toBe('결과 확인 안 됨 · 토스에서 환불 여부 확인 필요')
  })

  it('토스가 거절한 실패는 토스 메시지를, 없으면 코드를 보여 준다', () => {
    expect(
      refundFailureText(refund({ status: 'FAILED', failureCode: 'NOT_CANCELABLE_AMOUNT', failureMessage: '취소할 수 없는 금액입니다.' })),
    ).toBe('토스 거절: 취소할 수 없는 금액입니다.')
    expect(refundFailureText(refund({ status: 'FAILED', failureCode: 'NOT_CANCELABLE_AMOUNT' }))).toBe(
      '토스 거절: NOT_CANCELABLE_AMOUNT',
    )
    expect(refundFailureText(refund({ status: 'FAILED' }))).toBe('토스 거절')
  })
})

describe('REFUND_STATUS_OPTIONS', () => {
  it('환불 실패만 보기가 맨 앞에 있다', () => {
    expect(REFUND_STATUS_OPTIONS[0]).toEqual({ value: 'FAILED', label: '환불 실패만' })
    expect(REFUND_STATUS_OPTIONS.map((o) => o.value)).toEqual(['FAILED', 'REQUESTED', 'DONE'])
  })
})
