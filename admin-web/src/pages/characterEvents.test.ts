import { describe, expect, it } from 'vitest'
import type { CharacterEvent } from '../api/characterEvents'
import { fromKstInput, isChangeable, linkProblem, previewBody, toCreate, toForm, toKstInput, toUpdate } from './characterEvents'

function event(overrides: Partial<CharacterEvent> = {}): CharacterEvent {
  return {
    id: 1,
    characterId: 3,
    title: '신곡 발매',
    body: '{닉네임}, 신곡 나왔어!',
    linkUrl: 'https://example.com/mv',
    linkLabel: '뮤직비디오 보기',
    sendAt: '2026-11-20T09:00:00Z', // 한국 시간 18:00
    status: 'SCHEDULED',
    delivery: { total: 0, sent: 0, pending: 0, failed: 0 },
    createdAt: '2026-11-17T00:00:00Z',
    updatedAt: '2026-11-17T00:00:00Z',
    ...overrides,
  }
}

describe('한국 시간 입력값', () => {
  it('서버 시각을 한국 시간으로 바꾼다', () => {
    expect(toKstInput('2026-11-20T09:00:00Z')).toBe('2026-11-20T18:00')
    expect(toKstInput('2026-11-20T18:00:00+09:00')).toBe('2026-11-20T18:00')
    expect(toKstInput('2026-11-20T20:30:00Z')).toBe('2026-11-21T05:30') // 날짜가 넘어간다
    expect(toKstInput('잘못된 값')).toBe('')
  })

  it('입력값에 한국 시간대를 붙여 보낸다', () => {
    expect(fromKstInput('2026-11-20T18:00')).toBe('2026-11-20T18:00:00+09:00')
    expect(fromKstInput('')).toBeNull()
    expect(fromKstInput('2026-11-20')).toBeNull()
  })
})

describe('linkProblem', () => {
  it('둘 다 비우거나 https 주소와 문구가 함께 있으면 통과', () => {
    expect(linkProblem('', '')).toBeNull()
    expect(linkProblem('  ', ' ')).toBeNull()
    expect(linkProblem('https://example.com', '보기')).toBeNull()
  })

  it('한쪽만 있거나 https가 아니면 막는다', () => {
    expect(linkProblem('https://example.com', '')).toContain('함께')
    expect(linkProblem('', '보기')).toContain('함께')
    expect(linkProblem('http://example.com', '보기')).toContain('https://')
  })
})

describe('요청 만들기', () => {
  it('등록은 링크 공백을 지우고 시각에 시간대를 붙인다', () => {
    expect(
      toCreate({ title: '제목', body: '내용', linkUrl: ' https://a.com ', linkLabel: ' 열기 ', sendAt: '2026-11-20T18:00' }),
    ).toEqual({ title: '제목', body: '내용', linkUrl: 'https://a.com', linkLabel: '열기', sendAt: '2026-11-20T18:00:00+09:00' })
  })

  it('수정은 바뀐 값만 보낸다', () => {
    const saved = event()
    expect(toUpdate(saved, toForm(saved))).toEqual({})
    expect(toUpdate(saved, { ...toForm(saved), body: '바뀐 내용', sendAt: '2026-11-21T09:00' })).toEqual({
      body: '바뀐 내용',
      sendAt: '2026-11-21T09:00:00+09:00',
    })
  })

  it('링크를 지우면 빈 문자열을 보낸다', () => {
    const saved = event()
    expect(toUpdate(saved, { ...toForm(saved), linkUrl: '', linkLabel: '' })).toEqual({ linkUrl: '', linkLabel: '' })
  })

  it('링크가 없던 이벤트는 폼에서 빈 칸이다', () => {
    expect(toForm(event({ linkUrl: null, linkLabel: null }))).toMatchObject({ linkUrl: '', linkLabel: '' })
  })
})

describe('그 밖의 계산', () => {
  it('미리 보기는 {닉네임}을 모두 바꾼다', () => {
    expect(previewBody('{닉네임}! {닉네임}?', '복숭아')).toBe('복숭아! 복숭아?')
  })

  it('보낼 예정일 때만 고칠 수 있다', () => {
    expect(isChangeable(event())).toBe(true)
    expect(isChangeable(event({ status: 'SENDING' }))).toBe(false)
    expect(isChangeable(event({ status: 'DONE' }))).toBe(false)
    expect(isChangeable(event({ status: 'CANCELED' }))).toBe(false)
  })
})
