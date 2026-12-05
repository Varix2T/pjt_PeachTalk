import type { MemberStatus } from '../api/members'

// 회원 상태를 화면에 보여 주는 이름과 색. 목록·상세가 같이 쓴다
export const MEMBER_STATUS_VIEW: Record<MemberStatus, { label: string; color: string }> = {
  ACTIVE: { label: '정상', color: 'green' },
  SUSPENDED: { label: '이용 제한', color: 'red' },
  WITHDRAWN: { label: '탈퇴', color: 'default' },
}

// 상태 선택 상자에 넣는 목록
export const MEMBER_STATUS_OPTIONS = (Object.keys(MEMBER_STATUS_VIEW) as MemberStatus[]).map((status) => ({
  value: status,
  label: MEMBER_STATUS_VIEW[status].label,
}))
