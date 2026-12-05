import { Alert, Button, Segmented, Table, Tag, Typography } from 'antd'
import type { TableColumnsType } from 'antd'
import { useState } from 'react'
import { Link } from 'react-router-dom'
import { listProactivePlans } from '../api/proactivePlans'
import type { ProactivePlan, ProactivePlanStatus, ProactiveTriggerType } from '../api/proactivePlans'
import { formatDateTime } from '../format'
import { useFitPageSize } from './useFitPageSize'
import { usePagedList } from './usePagedList'

const STATUS_OPTIONS: { value: ProactivePlanStatus; label: string }[] = [
  { value: 'PLANNED', label: '예정' },
  { value: 'SENT', label: '보냄' },
  { value: 'SKIPPED', label: '건너뜀' },
  { value: 'CANCELED', label: '취소' },
]

// 목록 위에 보여 주는 상태별 설명. 건너뜀·취소의 건별 이유는 저장하지 않아서 가능한 경우만 알려 준다
const STATUS_HELP: Record<ProactivePlanStatus, string> = {
  PLANNED: '앞으로 보낼 선제발화입니다. 보낼 시각이 빠른 순서입니다. 일정 때문에 보내는 것은 보낼 시각 2시간 전부터 나타납니다.',
  SENT: '이미 보낸 선제발화입니다. 최근 것이 먼저 나옵니다.',
  SKIPPED: 'AI가 보낼 메시지를 주지 않았거나 메시지가 안전성 검사에 걸려 보내지 않은 계획입니다.',
  CANCELED: '사용자가 대화 중이었거나 AI 서버 오류·시간 초과로 보내지 못한 계획입니다. 일정 때문에 보내려고 접은 계획도 포함됩니다.',
}

const TRIGGER: Record<ProactiveTriggerType, { label: string; color: string }> = {
  IDLE: { label: '대화 끊김', color: 'blue' },
  SCHEDULE: { label: '일정', color: 'purple' },
}

const memberColumn: TableColumnsType<ProactivePlan>[number] = {
  title: '회원',
  render: (_, plan) => (
    <Link to={`/members/${plan.memberId}`}>
      {plan.memberEmail} <Typography.Text type="secondary">{plan.memberNickname}</Typography.Text>
    </Link>
  ),
}

const characterColumn: TableColumnsType<ProactivePlan>[number] = {
  title: '캐릭터',
  dataIndex: 'characterName',
  width: 120,
}

const triggerColumn: TableColumnsType<ProactivePlan>[number] = {
  title: '이유',
  width: 110,
  render: (_, plan) => <Tag color={TRIGGER[plan.triggerType].color}>{TRIGGER[plan.triggerType].label}</Tag>,
}

const conversationColumn: TableColumnsType<ProactivePlan>[number] = {
  title: '',
  width: 110,
  render: (_, plan) => (
    <Link to={`/conversations/${plan.conversationId}`}>
      <Button size="small">대화 보기</Button>
    </Link>
  ),
}

// 상태마다 보여 줄 칸이 다르다: 예정은 보낼 시각, 보냄은 실제 보낸 시각·메시지·답장
const COLUMNS: Record<ProactivePlanStatus, TableColumnsType<ProactivePlan>> = {
  PLANNED: [
    { title: '보낼 시각', dataIndex: 'sendAt', width: 170, render: formatDateTime },
    memberColumn,
    characterColumn,
    triggerColumn,
    { title: '계획 생성', dataIndex: 'createdAt', width: 170, render: formatDateTime },
    conversationColumn,
  ],
  SENT: [
    { title: '보낸 시각', dataIndex: 'sentAt', width: 170, render: formatDateTime },
    memberColumn,
    characterColumn,
    triggerColumn,
    { title: '보낸 메시지', dataIndex: 'messagePreview', ellipsis: true },
    {
      title: '답장',
      dataIndex: 'replied',
      width: 90,
      render: (replied: boolean) => (replied ? <Tag color="green">받음</Tag> : <Tag>없음</Tag>),
    },
    conversationColumn,
  ],
  SKIPPED: [
    { title: '보낼 차례였던 시각', dataIndex: 'sendAt', width: 170, render: formatDateTime },
    memberColumn,
    characterColumn,
    triggerColumn,
    conversationColumn,
  ],
  CANCELED: [
    { title: '보낼 차례였던 시각', dataIndex: 'sendAt', width: 170, render: formatDateTime },
    memberColumn,
    characterColumn,
    triggerColumn,
    conversationColumn,
  ],
}

// 선제발화 계획·발송 내역 (S15P31C109-362). 보기만 한다. 계획 취소·즉시 발송은 없다
export function ProactivePlansPage() {
  const [status, setStatus] = useState<ProactivePlanStatus>('PLANNED')
  const [boxRef, pageSize] = useFitPageSize()
  const list = usePagedList(listProactivePlans, pageSize, '선제발화 목록을 불러오지 못했습니다.')

  const changeStatus = (next: ProactivePlanStatus) => {
    setStatus(next)
    list.changeStatus(next)
  }

  return (
    <>
      <div className="page-head">
        <Typography.Title level={4}>선제발화</Typography.Title>
        <Segmented options={STATUS_OPTIONS} value={status} onChange={changeStatus} />
        <Typography.Text type="secondary">
          {list.total.toLocaleString()}건 · {STATUS_HELP[status]}
        </Typography.Text>
      </div>
      {list.error && <Alert type="error" showIcon title={list.error} />}
      <div ref={boxRef} className="fill fit-table">
      <Table
        rowKey="id"
        size="small"
        tableLayout="fixed"
        columns={COLUMNS[status]}
        // 상태를 바꾼 직후에는 이전 상태의 줄이 남아 있으므로, 받아 오는 동안은 비워 둔다
        dataSource={list.loading ? [] : list.items}
        loading={list.loading}
        pagination={{
          current: list.page + 1, // 화면은 1쪽부터, 서버는 0부터
          pageSize: pageSize ?? 1,
          total: list.total,
          showSizeChanger: false,
          onChange: (page) => list.changePage(page - 1),
        }}
      />
      </div>
    </>
  )
}
