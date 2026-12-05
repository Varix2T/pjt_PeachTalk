import { api } from './client'

// 관리자 포토카드 API (S15P31C109-381)
// 포토카드는 회원이 한 캐릭터와 대화를 50번 할 때마다 서버가 한 장 뽑아 준다 (379)
// 여기서 등록한 카드와 등급 확률이 그 뽑기에 쓰인다

export type Photocard = {
  id: number
  characterId: number
  gradeCode: string
  gradeName: string
  imageUrl: string // 이미지 조회 API 주소. AuthImage로 보여 준다
  ownerCount: number // 이 카드를 얻은 회원 수. 1명이라도 있으면 지울 수 없다
  createdAt: string
}

// 등급 하나와 이 캐릭터의 확률. 높은 등급이 먼저 온다
export type GradeRate = {
  gradeCode: string
  gradeName: string
  ratePercent: number | null // 아직 정하지 않았으면 null
  cardCount: number
}

export type CharacterPhotocards = {
  photocards: Photocard[]
  gradeRates: GradeRate[]
}

export function getCharacterPhotocards(characterId: number): Promise<CharacterPhotocards> {
  return api<CharacterPhotocards>(`/admin/characters/${characterId}/photocards`)
}

// 포토카드 한 장 등록. 바로 뽑기 대상이 된다
export function registerPhotocard(characterId: number, gradeCode: string, file: File): Promise<Photocard> {
  const body = new FormData()
  body.append('gradeCode', gradeCode)
  body.append('image', file)
  return api<Photocard>(`/admin/characters/${characterId}/photocards`, { method: 'POST', body })
}

export function changePhotocardGrade(photocardId: number, gradeCode: string): Promise<Photocard> {
  return api<Photocard>(`/admin/photocards/${photocardId}`, {
    method: 'PATCH',
    body: JSON.stringify({ gradeCode }),
  })
}

// 얻은 회원이 있는 카드는 409 PHOTOCARD_ALREADY_OWNED
export function deletePhotocard(photocardId: number): Promise<void> {
  return api<void>(`/admin/photocards/${photocardId}`, { method: 'DELETE' })
}

// 모든 등급을 한 번씩 보내고 합이 100이어야 한다
export function savePhotocardRates(
  characterId: number,
  rates: { gradeCode: string; ratePercent: number }[],
): Promise<CharacterPhotocards> {
  return api<CharacterPhotocards>(`/admin/characters/${characterId}/photocard-rates`, {
    method: 'PUT',
    body: JSON.stringify({ rates }),
  })
}
