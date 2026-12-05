import type { CharacterImages, CharacterImageType } from '../api/characters'

// 캐릭터 사진 서랍(CharacterImagesDrawer)의 화면 안 편집 규칙 (S15P31C109-360)
// 순서 바꾸기·지우기는 화면에서만 바꿔 두고 "사진 저장" 때 사진 정리 API로 한 번에 보낸다

export const MAX_FILE_BYTES = 5 * 1024 * 1024 // 서버 한도와 같다 (넘으면 413)
const ALLOWED_TYPES = ['image/png', 'image/jpeg']

// index 자리의 사진을 delta만큼(-1 앞으로, +1 뒤로) 옮긴 새 목록. 끝을 넘으면 그대로
// 등록 화면의 아직 올리지 않은 사진(PendingImages)에도 같이 쓴다
export function moveImage<T>(list: T[], index: number, delta: number): T[] {
  const target = index + delta
  if (index < 0 || index >= list.length || target < 0 || target >= list.length) {
    return list
  }
  const next = [...list]
  ;[next[index], next[target]] = [next[target], next[index]]
  return next
}

// 저장된 상태와 화면의 상태가 다른지 (갤러리 순서·구성, 배경 유무)
export function isChanged(saved: CharacterImages, edited: CharacterImages): boolean {
  const savedIds = saved.galleryImages.map((image) => image.id).join(',')
  const editedIds = edited.galleryImages.map((image) => image.id).join(',')
  return savedIds !== editedIds || (saved.backgroundImage?.id ?? null) !== (edited.backgroundImage?.id ?? null)
}

// 등록 화면에서 골라 두고 캐릭터 등록 뒤에 올릴 사진. previewUrl은 화면 미리보기용 blob 주소
export type PendingImage = { key: string; file: File; previewUrl: string }
export type PendingImages = { gallery: PendingImage[]; background: PendingImage | null }

// 등록된 캐릭터에 골라 둔 사진을 차례로 올린다. 갤러리를 고른 순서대로 먼저(1번째가 대표), 배경은 마지막
// 한 장이 실패해도 나머지는 계속 올리고, 올리지 못한 장수를 돌려준다 (캐릭터는 이미 등록돼 되돌리지 않는다)
export async function uploadPendingImages(
  pending: PendingImages,
  upload: (type: CharacterImageType, file: File) => Promise<unknown>,
): Promise<number> {
  const jobs: [CharacterImageType, File][] = pending.gallery.map((image) => ['GALLERY', image.file])
  if (pending.background) {
    jobs.push(['BACKGROUND', pending.background.file])
  }
  let failed = 0
  for (const [type, file] of jobs) {
    try {
      await upload(type, file)
    } catch {
      failed += 1
    }
  }
  return failed
}

// 올리기 전에 화면에서 먼저 거른다. 통과하면 null (최종 판단은 서버가 파일 내용으로 한다)
export function checkFile(file: File): string | null {
  if (!ALLOWED_TYPES.includes(file.type)) {
    return 'jpg·png 파일만 올릴 수 있습니다.'
  }
  if (file.size > MAX_FILE_BYTES) {
    return '5MB 이하 파일만 올릴 수 있습니다.'
  }
  return null
}
