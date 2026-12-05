import { describe, expect, it } from 'vitest'
import type { CharacterImage } from '../api/characters'
import { checkFile, isChanged, MAX_FILE_BYTES, moveImage, uploadPendingImages } from './characterImages'
import type { PendingImage } from './characterImages'

function gallery(id: number): CharacterImage {
  return { id, type: 'GALLERY', imageUrl: `/api/images/characters/1/gallery/${id}.png`, sortOrder: id }
}

const background: CharacterImage = { id: 9, type: 'BACKGROUND', imageUrl: '/api/images/b.png', sortOrder: 0 }

describe('moveImage', () => {
  it('앞뒤 사진과 자리를 바꾼다', () => {
    const list = [gallery(1), gallery(2), gallery(3)]
    expect(moveImage(list, 1, -1).map((i) => i.id)).toEqual([2, 1, 3])
    expect(moveImage(list, 1, 1).map((i) => i.id)).toEqual([1, 3, 2])
    expect(list.map((i) => i.id)).toEqual([1, 2, 3]) // 원래 목록은 그대로
  })

  it('끝을 넘으면 그대로 둔다', () => {
    const list = [gallery(1), gallery(2)]
    expect(moveImage(list, 0, -1)).toBe(list)
    expect(moveImage(list, 1, 1)).toBe(list)
  })
})

describe('isChanged', () => {
  const saved = { galleryImages: [gallery(1), gallery(2)], backgroundImage: background }

  it('순서·구성·배경이 같으면 바뀌지 않은 것', () => {
    expect(isChanged(saved, { galleryImages: [gallery(1), gallery(2)], backgroundImage: background })).toBe(false)
  })

  it('순서를 바꾸거나 지우거나 배경을 지우면 바뀐 것', () => {
    expect(isChanged(saved, { galleryImages: [gallery(2), gallery(1)], backgroundImage: background })).toBe(true)
    expect(isChanged(saved, { galleryImages: [gallery(1)], backgroundImage: background })).toBe(true)
    expect(isChanged(saved, { galleryImages: [gallery(1), gallery(2)], backgroundImage: null })).toBe(true)
  })
})

describe('uploadPendingImages', () => {
  const pending = (name: string): PendingImage => ({
    key: name,
    file: new File([new Uint8Array(1)], name, { type: 'image/png' }),
    previewUrl: `blob:${name}`,
  })

  it('갤러리를 고른 순서대로 올리고 배경은 마지막에 올린다', async () => {
    const calls: string[] = []
    const failed = await uploadPendingImages(
      { gallery: [pending('a'), pending('b')], background: pending('bg') },
      async (type, file) => {
        calls.push(`${type}:${file.name}`)
      },
    )
    expect(failed).toBe(0)
    expect(calls).toEqual(['GALLERY:a', 'GALLERY:b', 'BACKGROUND:bg'])
  })

  it('한 장이 실패해도 나머지를 올리고 실패한 장수를 돌려준다', async () => {
    const calls: string[] = []
    const failed = await uploadPendingImages({ gallery: [pending('a'), pending('b')], background: null }, async (_, file) => {
      calls.push(file.name)
      if (file.name === 'a') {
        throw new Error('fail')
      }
    })
    expect(failed).toBe(1)
    expect(calls).toEqual(['a', 'b'])
  })

  it('고른 사진이 없으면 아무것도 올리지 않는다', async () => {
    let called = false
    expect(await uploadPendingImages({ gallery: [], background: null }, async () => { called = true })).toBe(0)
    expect(called).toBe(false)
  })
})

describe('checkFile', () => {
  const file = (type: string, size: number) => new File([new Uint8Array(size)], 'photo', { type })

  it('jpg·png 5MB 이하만 통과', () => {
    expect(checkFile(file('image/png', 10))).toBeNull()
    expect(checkFile(file('image/jpeg', MAX_FILE_BYTES))).toBeNull()
    expect(checkFile(file('image/gif', 10))).toBe('jpg·png 파일만 올릴 수 있습니다.')
    expect(checkFile(file('image/png', MAX_FILE_BYTES + 1))).toBe('5MB 이하 파일만 올릴 수 있습니다.')
  })
})
