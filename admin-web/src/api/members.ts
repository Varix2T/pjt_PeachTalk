import { api } from './client'

// 관리자 회원 API (S15P31C109-340). 메인 API의 /api/admin/members

export type MemberStatus = 'ACTIVE' | 'SUSPENDED' | 'WITHDRAWN'

export type MemberSummary = {
  id: number
  email: string
  nickname: string
  role: string
  status: MemberStatus
  createdAt: string
  withdrawnAt: string | null
}

export type MemberDetail = MemberSummary & {
  birthday: string
  statusMessage: string | null
  planCode: string
  pushEnabled: boolean
  proactiveEnabled: boolean
  updatedAt: string
  withdrawalReason: string | null
}

// 목록 응답. page는 0부터 센다
export type MemberPage = {
  items: MemberSummary[]
  page: number
  size: number
  totalElements: number
}

export type MemberSearch = {
  keyword?: string
  status?: MemberStatus
  page: number
  size: number
}

export function listMembers(search: MemberSearch): Promise<MemberPage> {
  const params = new URLSearchParams({ page: String(search.page), size: String(search.size) })
  if (search.keyword?.trim()) {
    params.set('keyword', search.keyword.trim())
  }
  if (search.status) {
    params.set('status', search.status)
  }
  return api<MemberPage>(`/admin/members?${params}`)
}

export function getMember(id: number): Promise<MemberDetail> {
  return api<MemberDetail>(`/admin/members/${id}`)
}

// 이용 제한(SUSPENDED) 또는 해제(ACTIVE). 탈퇴 회원과 관리자 계정은 서버가 409로 거절한다
export function changeMemberStatus(id: number, status: 'ACTIVE' | 'SUSPENDED'): Promise<MemberDetail> {
  return api<MemberDetail>(`/admin/members/${id}/status`, {
    method: 'PATCH',
    body: JSON.stringify({ status }),
  })
}
