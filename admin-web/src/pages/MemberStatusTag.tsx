import { Tag } from 'antd'
import type { MemberStatus } from '../api/members'
import { MEMBER_STATUS_VIEW } from './memberStatus'

// 회원 상태를 색 있는 꼬리표로 보여 준다 (정상·이용 제한·탈퇴)
export function MemberStatusTag({ status }: { status: MemberStatus }) {
  const view = MEMBER_STATUS_VIEW[status]
  return <Tag color={view.color}>{view.label}</Tag>
}
