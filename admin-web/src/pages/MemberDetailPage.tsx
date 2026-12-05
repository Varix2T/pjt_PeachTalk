import { Alert, App, Button, Card, Col, Descriptions, Popconfirm, Row, Space, Spin, Tag, Typography } from 'antd'
import { useEffect, useState } from 'react'
import { Link, useParams } from 'react-router-dom'
import { ApiError } from '../api/client'
import { changeMemberStatus, getMember } from '../api/members'
import type { MemberDetail } from '../api/members'
import { formatDateTime } from '../format'
import { MemberConversations } from './MemberConversations'
import { MemberStatusTag } from './MemberStatusTag'

export function MemberDetailPage() {
  const memberId = Number(useParams().memberId)
  const { message } = App.useApp()
  const [member, setMember] = useState<MemberDetail | null>(null)
  const [loadError, setLoadError] = useState<string | null>(null)
  const [actionError, setActionError] = useState<string | null>(null)
  const [changing, setChanging] = useState(false)

  useEffect(() => {
    getMember(memberId)
      .then(setMember)
      .catch((e: unknown) => setLoadError(e instanceof ApiError ? e.message : '회원을 불러오지 못했습니다.'))
  }, [memberId])

  const changeStatus = async (status: 'ACTIVE' | 'SUSPENDED') => {
    setChanging(true)
    setActionError(null)
    try {
      setMember(await changeMemberStatus(memberId, status))
      message.success(status === 'SUSPENDED' ? '이용을 제한했습니다.' : '이용 제한을 해제했습니다.')
    } catch (e) {
      setActionError(e instanceof ApiError ? e.message : '처리하지 못했습니다. 잠시 뒤 다시 시도해 주세요.')
    } finally {
      setChanging(false)
    }
  }

  if (loadError) {
    return <Alert type="error" showIcon title={loadError} action={<Link to="/members">목록으로</Link>} />
  }
  if (!member) {
    return <Spin />
  }

  const isAdmin = member.role === 'ADMIN'

  return (
    <>
      <div className="page-head">
        <Typography.Title level={4}>{member.nickname}</Typography.Title>
        <MemberStatusTag status={member.status} />
        {isAdmin && <Tag color="blue">관리자</Tag>}
        <Link to="/members">목록으로</Link>
      </div>

      {actionError && <Alert type="error" showIcon title={actionError} />}

      {/* 위: 회원 정보와 이용 제한을 나란히 (높이 고정). 아래: 대화방 목록이 남는 높이를 채운다 (363) */}
      <Row gutter={[10, 10]} style={{ flex: 'none' }}>
        <Col xs={24} lg={16}>
      <Card title="회원 정보" size="small" style={{ height: '100%' }}>
        <Descriptions column={{ xs: 1, md: 2, xl: 3 }} size="small">
          <Descriptions.Item label="ID">{member.id}</Descriptions.Item>
          <Descriptions.Item label="이메일">{member.email}</Descriptions.Item>
          <Descriptions.Item label="닉네임">{member.nickname}</Descriptions.Item>
          <Descriptions.Item label="생일">{member.birthday}</Descriptions.Item>
          <Descriptions.Item label="상태 메시지">{member.statusMessage ?? '-'}</Descriptions.Item>
          <Descriptions.Item label="현재 플랜">{member.planCode}</Descriptions.Item>
          <Descriptions.Item label="새 메시지 알림">{member.pushEnabled ? '켜짐' : '꺼짐'}</Descriptions.Item>
          <Descriptions.Item label="선제발화 수신">{member.proactiveEnabled ? '켜짐' : '꺼짐'}</Descriptions.Item>
          <Descriptions.Item label="가입">{formatDateTime(member.createdAt)}</Descriptions.Item>
          <Descriptions.Item label="마지막 수정">{formatDateTime(member.updatedAt)}</Descriptions.Item>
          {member.status === 'WITHDRAWN' && (
            <>
              <Descriptions.Item label="탈퇴">{formatDateTime(member.withdrawnAt)}</Descriptions.Item>
              <Descriptions.Item label="탈퇴 사유">{member.withdrawalReason ?? '-'}</Descriptions.Item>
            </>
          )}
        </Descriptions>
      </Card>
        </Col>
        <Col xs={24} lg={8}>
      <Card title="이용 제한" size="small" style={{ height: '100%' }}>
        {member.status === 'WITHDRAWN' ? (
          <Typography.Text type="secondary">탈퇴한 회원은 상태를 바꿀 수 없습니다.</Typography.Text>
        ) : isAdmin ? (
          <Typography.Text type="secondary">
            관리자 계정은 이용 제한할 수 없습니다. 먼저 관리자 권한을 회수해야 합니다.
          </Typography.Text>
        ) : member.status === 'ACTIVE' ? (
          <Space orientation="vertical">
            <Typography.Text>
              이용을 제한하면 이 회원은 로그인할 수 없고, 이미 로그인해 둔 앱에서도 바로 사용이 막힙니다.
            </Typography.Text>
            <Popconfirm
              title="이 회원의 이용을 제한할까요?"
              okText="이용 제한"
              cancelText="취소"
              okButtonProps={{ danger: true }}
              onConfirm={() => changeStatus('SUSPENDED')}
            >
              <Button danger loading={changing}>
                이용 제한
              </Button>
            </Popconfirm>
          </Space>
        ) : (
          <Space orientation="vertical">
            <Typography.Text>이용 제한 중입니다. 해제하면 다시 로그인해 쓸 수 있습니다.</Typography.Text>
            <Popconfirm
              title="이용 제한을 해제할까요?"
              okText="해제"
              cancelText="취소"
              onConfirm={() => changeStatus('ACTIVE')}
            >
              <Button type="primary" loading={changing}>
                이용 제한 해제
              </Button>
            </Popconfirm>
          </Space>
        )}
      </Card>
        </Col>
      </Row>

      <MemberConversations memberId={member.id} />
    </>
  )
}
