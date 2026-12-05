import { api } from './client'

// 관리자 캐릭터 API (S15P31C109-339, 신규 등록·그룹 357, 사진 360, 숨김 404). 메인 API의 /api/admin/characters, /api/admin/character-groups

// 목록용. 긴 페르소나 본문은 들어 있지 않다
export type CharacterSummary = {
  id: number
  code: string
  groupName: string | null
  name: string
  nameEn: string
  shortBio: string
  voiceId: string | null
  personaVersion: number
  proactiveMinHours: number
  proactiveMaxHours: number
  // 숨긴 시각. null이면 공개 (S15P31C109-404)
  hiddenAt: string | null
  updatedAt: string
}

// 목록의 공개 상태 필터 (404). VISIBLE = 공개만(기본), HIDDEN = 숨김만, ALL = 전체
export type CharacterVisibility = 'VISIBLE' | 'HIDDEN' | 'ALL'

export type CharacterDetail = CharacterSummary & {
  groupId: number
  bio: string
  initialMessage: string
  channelPreviewText: string | null
  themeColor: string
  avatarBgColor: string
  // 앱 대표(아바타) 사진 = 갤러리 1순위 사진 주소. 없으면 null (360)
  profileImageUrl: string | null
  galleryImages: CharacterImage[]
  backgroundImage: CharacterImage | null
  personaProfile: string
  createdAt: string
}

// 캐릭터 사진 (S15P31C109-360). imageUrl은 비공개 이미지 조회 API 주소라 apiImage()로 토큰을 붙여 받는다
export type CharacterImageType = 'GALLERY' | 'BACKGROUND'

export type CharacterImage = {
  id: number
  type: CharacterImageType
  imageUrl: string
  sortOrder: number
}

export type CharacterImages = {
  galleryImages: CharacterImage[] // 순서대로. 맨 앞이 앱 대표 사진
  backgroundImage: CharacterImage | null
}

// 수정 요청. 보낸 값만 바뀐다. 음성 ID·말풍선 문구는 빈 문자열을 보내면 지워진다
export type CharacterUpdate = {
  name?: string
  nameEn?: string
  shortBio?: string
  bio?: string
  initialMessage?: string
  channelPreviewText?: string
  themeColor?: string
  avatarBgColor?: string
  personaProfile?: string
  voiceId?: string
  proactiveMinHours?: number
  proactiveMaxHours?: number
}

// 신규 등록 요청. 수정과 달리 소속 그룹과 코드를 함께 보낸다 (둘 다 등록 뒤에는 바꿀 수 없다)
export type CharacterCreate = Required<CharacterUpdate> & {
  groupId: number
  code: string
}

// 캐릭터 그룹. context(그룹 배경)는 AI 대화 때 그 그룹 캐릭터의 페르소나 앞에 붙는다
export type CharacterGroup = {
  id: number
  code: string
  name: string
  context: string
}

export type CharacterGroupCreate = Omit<CharacterGroup, 'id'>

export function listCharacters(visibility: CharacterVisibility = 'VISIBLE'): Promise<CharacterSummary[]> {
  return api<CharacterSummary[]>(`/admin/characters?visibility=${visibility}`)
}

// 숨기기 (404). 데이터는 지우지 않는다. 앱 목록·새 대화·선제발화에서 빠지고, 기존 대화방은 회원이 읽기만 할 수 있다
// 이미 숨겼으면 409 CHARACTER_ALREADY_HIDDEN
export function hideCharacter(id: number): Promise<CharacterDetail> {
  return api<CharacterDetail>(`/admin/characters/${id}/hide`, { method: 'POST' })
}

// 숨김 해제 (404). 다시 앱에 보이고 대화를 이어 갈 수 있다. 숨긴 캐릭터가 아니면 409 CHARACTER_NOT_HIDDEN
export function unhideCharacter(id: number): Promise<CharacterDetail> {
  return api<CharacterDetail>(`/admin/characters/${id}/unhide`, { method: 'POST' })
}

export function getCharacter(id: number): Promise<CharacterDetail> {
  return api<CharacterDetail>(`/admin/characters/${id}`)
}

export function updateCharacter(id: number, body: CharacterUpdate): Promise<CharacterDetail> {
  return api<CharacterDetail>(`/admin/characters/${id}`, {
    method: 'PATCH',
    body: JSON.stringify(body),
  })
}

export function createCharacter(body: CharacterCreate): Promise<CharacterDetail> {
  return api<CharacterDetail>('/admin/characters', {
    method: 'POST',
    body: JSON.stringify(body),
  })
}

// 사진 한 장 올리기. 바로 반영된다 (앱에도 바로 보인다)
// GALLERY는 맨 뒤에 추가, BACKGROUND는 배경 지정·교체(이미 있으면 같은 id로 주소만 바뀜)
export function uploadCharacterImage(characterId: number, type: CharacterImageType, file: File): Promise<CharacterImage> {
  const body = new FormData()
  body.append('type', type)
  body.append('image', file)
  return api<CharacterImage>(`/admin/characters/${characterId}/images`, { method: 'POST', body })
}

// 사진 정리. 보낸 갤러리 순서대로 다시 매기고, 목록에 없는 갤러리 사진과 null로 보낸 배경은 지운다
export function arrangeCharacterImages(
  characterId: number,
  galleryImageIds: number[],
  backgroundImageId: number | null,
): Promise<CharacterImages> {
  return api<CharacterImages>(`/admin/characters/${characterId}/images`, {
    method: 'PUT',
    body: JSON.stringify({ galleryImageIds, backgroundImageId }),
  })
}

export function listCharacterGroups(): Promise<CharacterGroup[]> {
  return api<CharacterGroup[]>('/admin/character-groups')
}

export function createCharacterGroup(body: CharacterGroupCreate): Promise<CharacterGroup> {
  return api<CharacterGroup>('/admin/character-groups', {
    method: 'POST',
    body: JSON.stringify(body),
  })
}
