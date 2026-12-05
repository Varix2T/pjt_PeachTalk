import { api } from './client'

// 관리자 대화 조회 API (S15P31C109-341). 읽기 전용이다

// 회원의 대화방 한 개 (회원 × 캐릭터마다 하나)
export type ConversationSummary = {
  id: number
  characterId: number
  characterName: string
  messageCount: number
  lastMessageAt: string | null // 메시지가 없으면 null
  createdAt: string
}

export type ConversationMessage = {
  id: number
  role: 'USER' | 'ASSISTANT'
  text: string
  status: 'NORMAL' | 'BLOCKED' // BLOCKED: 안전성 검사에 걸려 앱에는 보이지 않는 메시지
  emotion: string | null // 캐릭터 답변의 표정 (HAPPY 등). 사용자 메시지는 null
  proactive: boolean // 캐릭터가 먼저 건 말(선제발화)인지
  event: { id: number; title: string } | null // 관리자가 등록한 이벤트 메시지로 보낸 것이면 그 이벤트 (418)
  createdAt: string
}

// 메시지 목록 응답. items는 최신 메시지가 먼저다. page는 0부터 세고 0쪽이 가장 최근이다
export type ConversationMessagePage = {
  conversation: {
    id: number
    memberId: number
    memberNickname: string
    characterId: number
    characterName: string
  }
  items: ConversationMessage[]
  page: number
  size: number
  totalElements: number
}

export function listMemberConversations(memberId: number): Promise<ConversationSummary[]> {
  return api<ConversationSummary[]>(`/admin/members/${memberId}/conversations`)
}

export function listConversationMessages(
  conversationId: number,
  page: number,
  size: number,
): Promise<ConversationMessagePage> {
  return api<ConversationMessagePage>(`/admin/conversations/${conversationId}/messages?page=${page}&size=${size}`)
}
