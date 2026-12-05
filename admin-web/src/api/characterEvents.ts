import { api } from './client'

// 관리자 캐릭터 이벤트 메시지 API (S15P31C109-418·419)
// 관리자가 쓴 문구를 정한 시각에 그 캐릭터와 대화방이 있는 회원 모두에게 캐릭터 메시지로 보낸다
// 보내는 것은 배치 서버다(매분 확인). 본문의 {닉네임}은 보낼 때 회원 닉네임으로 바뀐다

// SCHEDULED: 보낼 예정 · SENDING: 보내는 중 · DONE: 끝 · CANCELED: 취소
export type CharacterEventStatus = 'SCHEDULED' | 'SENDING' | 'DONE' | 'CANCELED'

export type CharacterEvent = {
  id: number
  characterId: number
  title: string // 관리용 제목. 앱에는 보이지 않는다
  body: string
  linkUrl: string | null
  linkLabel: string | null
  sendAt: string // 시간대 포함 ISO 8601
  status: CharacterEventStatus
  // 받을 회원 수와 상태별 수. 보내기 시작하기 전에는 모두 0
  delivery: { total: number; sent: number; pending: number; failed: number }
  createdAt: string
  updatedAt: string
}

// 등록 요청. 링크는 주소·버튼 문구를 둘 다 보내거나 둘 다 비운다(빈 문자열 = 없음). 주소는 https://만
export type CharacterEventCreate = {
  title: string
  body: string
  linkUrl: string
  linkLabel: string
  sendAt: string
}

// 수정 요청. 보낸 값만 바뀐다. 링크를 빈 문자열로 보내면 지운다
export type CharacterEventUpdate = Partial<CharacterEventCreate>

// 보낼 시각 최신순
export function listCharacterEvents(characterId: number): Promise<CharacterEvent[]> {
  return api<CharacterEvent[]>(`/admin/characters/${characterId}/events`)
}

// 숨긴 캐릭터면 409 CHARACTER_HIDDEN
export function createCharacterEvent(characterId: number, body: CharacterEventCreate): Promise<CharacterEvent> {
  return api<CharacterEvent>(`/admin/characters/${characterId}/events`, { method: 'POST', body: JSON.stringify(body) })
}

// 보낼 예정(SCHEDULED)이 아니면 409 CHARACTER_EVENT_NOT_CHANGEABLE
export function updateCharacterEvent(eventId: number, body: CharacterEventUpdate): Promise<CharacterEvent> {
  return api<CharacterEvent>(`/admin/events/${eventId}`, { method: 'PATCH', body: JSON.stringify(body) })
}

// 보낼 예정(SCHEDULED)일 때만. 삭제는 없다 (보낸 메시지가 이벤트를 가리킨다)
export function cancelCharacterEvent(eventId: number): Promise<CharacterEvent> {
  return api<CharacterEvent>(`/admin/events/${eventId}/cancel`, { method: 'POST' })
}
