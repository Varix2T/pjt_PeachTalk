import type { CharacterEvent, CharacterEventCreate, CharacterEventStatus, CharacterEventUpdate } from '../api/characterEvents'

// 캐릭터 이벤트 메시지 서랍의 계산 (S15P31C109-419). 화면과 떼어 두고 테스트한다

export const NICKNAME_PLACEHOLDER = '{닉네임}'

// 폼이 다루는 값. sendAt은 <input type="datetime-local">의 "YYYY-MM-DDTHH:mm"이고 한국 시간으로 읽는다
export type CharacterEventForm = {
  title: string
  body: string
  linkUrl: string
  linkLabel: string
  sendAt: string
}

export const STATUS_LABELS: Record<CharacterEventStatus, { text: string; color: string }> = {
  SCHEDULED: { text: '보낼 예정', color: 'blue' },
  SENDING: { text: '보내는 중', color: 'orange' },
  DONE: { text: '보냄', color: 'green' },
  CANCELED: { text: '취소', color: 'default' },
}

const KST_OFFSET_MS = 9 * 60 * 60 * 1000
const LOCAL_INPUT = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$/

// 서버 시각(ISO 8601) → 한국 시간 입력값. 관리자 PC의 시간대와 관계없이 한국 시간으로 보여 준다
export function toKstInput(iso: string): string {
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) {
    return ''
  }
  return new Date(date.getTime() + KST_OFFSET_MS).toISOString().slice(0, 16)
}

// 한국 시간 입력값 → 서버에 보낼 시간대 포함 ISO 8601. 모양이 다르면 null
export function fromKstInput(value: string): string | null {
  return LOCAL_INPUT.test(value) ? `${value}:00+09:00` : null
}

// 링크 입력 확인. 서버와 같은 규칙: 주소·버튼 문구는 둘 다 넣거나 둘 다 비우고, 주소는 https://로 시작
export function linkProblem(linkUrl: string, linkLabel: string): string | null {
  const url = linkUrl.trim()
  const label = linkLabel.trim()
  if (!url && !label) {
    return null
  }
  if (!url || !label) {
    return '링크 주소와 버튼 문구는 함께 입력해 주세요.'
  }
  if (!url.startsWith('https://')) {
    return '링크 주소는 https://로 시작하는 주소를 입력해 주세요.'
  }
  return null
}

export function emptyForm(): CharacterEventForm {
  return { title: '', body: '', linkUrl: '', linkLabel: '', sendAt: '' }
}

export function toForm(event: CharacterEvent): CharacterEventForm {
  return {
    title: event.title,
    body: event.body,
    linkUrl: event.linkUrl ?? '',
    linkLabel: event.linkLabel ?? '',
    sendAt: toKstInput(event.sendAt),
  }
}

// 등록 요청. 링크 칸은 앞뒤 공백을 지운다
export function toCreate(form: CharacterEventForm): CharacterEventCreate {
  return {
    title: form.title,
    body: form.body,
    linkUrl: form.linkUrl.trim(),
    linkLabel: form.linkLabel.trim(),
    sendAt: fromKstInput(form.sendAt) ?? form.sendAt,
  }
}

// 수정 요청. 바뀐 값만 보낸다 (서버는 보낸 값만 바꾼다)
export function toUpdate(saved: CharacterEvent, form: CharacterEventForm): CharacterEventUpdate {
  const next = toCreate(form)
  const before = toCreate(toForm(saved))
  const update: CharacterEventUpdate = {}
  for (const key of Object.keys(next) as (keyof CharacterEventCreate)[]) {
    if (next[key] !== before[key]) {
      update[key] = next[key]
    }
  }
  return update
}

// 앱에서 보일 모습 미리 보기. {닉네임}을 예시 닉네임으로 바꾼다
export function previewBody(body: string, nickname: string): string {
  return body.split(NICKNAME_PLACEHOLDER).join(nickname)
}

// 보낼 예정일 때만 고치거나 취소할 수 있다
export function isChangeable(event: CharacterEvent): boolean {
  return event.status === 'SCHEDULED'
}
