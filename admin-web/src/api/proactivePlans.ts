import { api } from './client'
import type { PageResult } from './subscriptions'

// 관리자 선제발화 계획·발송 내역 API (S15P31C109-362). 읽기 전용이다

// PLANNED: 보낼 예정, SENT: 보냄, SKIPPED: 건너뜀(안전성 차단 등), CANCELED: 취소(사용자가 대화 중·AI 오류 등)
export type ProactivePlanStatus = 'PLANNED' | 'SENT' | 'SKIPPED' | 'CANCELED'

// IDLE: 대화가 끊긴 뒤 시간이 지나서, SCHEDULE: 사용자가 말한 일정 때문에
export type ProactiveTriggerType = 'IDLE' | 'SCHEDULE'

export type ProactivePlan = {
  id: number
  conversationId: number
  memberId: number
  memberEmail: string
  memberNickname: string
  characterId: number
  characterName: string
  triggerType: ProactiveTriggerType
  status: ProactivePlanStatus
  sendAt: string // 보내기로 계획한 시각
  sentAt: string | null // 실제로 보낸 시각 (SENT일 때만)
  sentMessageId: number | null
  messagePreview: string | null // 보낸 메시지 앞 100자 (SENT일 때만)
  replied: boolean // 보낸 뒤 사용자가 답했는지
  createdAt: string // 계획을 만든 시각
}

// status를 주지 않으면 보낼 예정(PLANNED)인 계획이 온다. 예정은 보낼 시각이 빠른 순, 나머지는 최근 순
export function listProactivePlans(query: {
  status?: ProactivePlanStatus
  page: number
  size: number
}): Promise<PageResult<ProactivePlan>> {
  const params = new URLSearchParams({ page: String(query.page), size: String(query.size) })
  if (query.status) {
    params.set('status', query.status)
  }
  return api(`/admin/proactive-plans?${params.toString()}`)
}
