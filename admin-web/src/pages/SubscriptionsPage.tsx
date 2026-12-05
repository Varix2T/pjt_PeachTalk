import { Alert, Segmented, Select, Table, Tag, Typography } from 'antd'
import type { TableColumnsType } from 'antd'
import type { ReactNode } from 'react'
import { useCallback, useState } from 'react'
import { Link } from 'react-router-dom'
import { listPayments, listSubscriptions } from '../api/subscriptions'
import type {
  PaymentRecord,
  PaymentStatus,
  RefundStatus,
  SubscriptionContract,
  SubscriptionEndType,
  SubscriptionStatus,
} from '../api/subscriptions'
import { formatDateTime } from '../format'
import { REFUND_STATUS_OPTIONS, REFUND_STATUS_VIEW, refundAmountText, refundFailureText } from './paymentRefund'
import { useFitPageSize } from './useFitPageSize'
import { usePagedList } from './usePagedList'

const SUBSCRIPTION_STATUS: Record<SubscriptionStatus, { label: string; color: string }> = {
  ACTIVE: { label: '자동 갱신 중', color: 'green' },
  CANCEL_SCHEDULED: { label: '해지 예약', color: 'orange' },
  ENDED: { label: '종료', color: 'default' },
}

// 끝난 이유. 종류가 늘면 타입 오류로 알 수 있게 SubscriptionEndType 전부를 채운다
const END_TYPE_LABEL: Record<SubscriptionEndType, string> = {
  EXPIRED: '해지 후 기간 만료',
  PAYMENT_FAILED: '갱신 결제 실패',
  WITHDRAWN: '회원 탈퇴',
  TERMINATED: '즉시 해지', // 남은 기간을 환불하고 바로 끝냄 (387). 환불 결과는 결제 목록에서 본다
}

const PAYMENT_STATUS: Record<PaymentStatus, { label: string; color: string }> = {
  READY: { label: '결제 전', color: 'default' },
  APPROVED: { label: '승인', color: 'green' },
  FAILED: { label: '실패', color: 'red' },
  CANCELED: { label: '취소', color: 'orange' },
}

function toOptions<S extends string>(view: Record<S, { label: string }>) {
  return (Object.keys(view) as S[]).map((status) => ({ value: status, label: view[status].label }))
}

function memberLink(row: { memberId: number; memberEmail: string; memberNickname: string }) {
  return (
    <Link to={`/members/${row.memberId}`}>
      {row.memberEmail} <Typography.Text type="secondary">{row.memberNickname}</Typography.Text>
    </Link>
  )
}

const subscriptionColumns: TableColumnsType<SubscriptionContract> = [
  { title: '회원', render: (_, contract) => memberLink(contract) },
  { title: '플랜', dataIndex: 'planCode', width: 90 },
  {
    title: '상태',
    width: 180,
    render: (_, contract) => (
      <>
        <Tag color={SUBSCRIPTION_STATUS[contract.status].color}>{SUBSCRIPTION_STATUS[contract.status].label}</Tag>
        {contract.endType && (
          <Typography.Text type="secondary">{END_TYPE_LABEL[contract.endType] ?? contract.endType}</Typography.Text>
        )}
      </>
    ),
  },
  { title: '회차', dataIndex: 'currentPeriodNo', width: 70 },
  { title: '구독 시작', dataIndex: 'startedAt', width: 170, render: formatDateTime },
  {
    title: '다음 결제 / 이용 종료',
    width: 190,
    // 자동 갱신 중이면 다음 결제 시각, 해지 예약이면 이용이 끝나는 시각, 종료면 실제로 끝난 시각
    render: (_, contract) => formatDateTime(contract.status === 'ENDED' ? contract.endedAt : contract.currentPeriodEnd),
  },
]

const paymentColumns: TableColumnsType<PaymentRecord> = [
  { title: 'ID', dataIndex: 'id', width: 80 },
  { title: '회원', render: (_, payment) => memberLink(payment) },
  { title: '플랜', dataIndex: 'planCode', width: 80 },
  {
    title: '금액',
    width: 120,
    // 결제 금액은 원래 금액 그대로, 환불이 있으면 그 아래에 환불 금액 (부분 취소라 결제 금액은 바뀌지 않는다)
    render: (_, payment) => (
      <>
        <div>{payment.amount.toLocaleString()}원</div>
        {payment.refund && (
          <Typography.Text type={payment.refund.status === 'FAILED' ? 'danger' : 'secondary'}>
            {refundAmountText(payment.refund)}
          </Typography.Text>
        )}
      </>
    ),
  },
  {
    title: '상태',
    width: 300,
    render: (_, payment) => {
      const refund = payment.refund
      const failure = refund && refundFailureText(refund)
      return (
        <>
          {/* 환불이 있으면 결제 태그(승인) 대신 환불 태그만 보여 준다. 환불은 승인된 결제에만 생긴다 */}
          {refund ? (
            <Tag color={REFUND_STATUS_VIEW[refund.status].color}>{REFUND_STATUS_VIEW[refund.status].label}</Tag>
          ) : (
            <Tag color={PAYMENT_STATUS[payment.status].color}>{PAYMENT_STATUS[payment.status].label}</Tag>
          )}
          {payment.failureMessage && <Typography.Text type="secondary">{payment.failureMessage}</Typography.Text>}
          {/* 환불 실패는 자동으로 다시 하지 않으므로 관리자가 직접 처리할 대상이다 */}
          {failure && (
            <div>
              <Typography.Text type="danger">{failure}</Typography.Text>
            </div>
          )}
        </>
      )
    },
  },
  { title: '구분', dataIndex: 'periodNo', width: 110, render: (no: number) => (no === 1 ? '첫 결제' : `갱신 ${no}회차`) },
  { title: '주문 생성', dataIndex: 'createdAt', width: 170, render: formatDateTime },
  { title: '승인', dataIndex: 'approvedAt', width: 170, render: formatDateTime },
]

// 제목 줄(제목 · 구독/결제 전환 · 상태 필터 · 건수)과 창 높이에 맞는 표. switcher는 구독/결제 전환 버튼
function SubscriptionTable({ switcher }: { switcher: ReactNode }) {
  const [boxRef, pageSize] = useFitPageSize()
  const list = usePagedList(listSubscriptions, pageSize, '구독 목록을 불러오지 못했습니다.')
  return (
    <>
      <div className="page-head">
        {switcher}
        <Select
          placeholder="이용 중 (자동 갱신 중 + 해지 예약)"
          allowClear
          style={{ width: 260 }}
          options={toOptions(SUBSCRIPTION_STATUS)}
          onChange={list.changeStatus}
        />
        <Typography.Text type="secondary">{list.total.toLocaleString()}건</Typography.Text>
      </div>
      {list.error && <Alert type="error" showIcon title={list.error} />}
      <div ref={boxRef} className="fill fit-table">
        <Table
          rowKey="id"
          size="small"
          tableLayout="fixed"
          columns={subscriptionColumns}
          dataSource={list.items}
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

function PaymentTable({ switcher }: { switcher: ReactNode }) {
  const [boxRef, pageSize] = useFitPageSize()
  // 환불 상태 필터 (387). 목록 공통 처리(usePagedList)는 상태 하나만 다루므로 불러오는 함수에 얹는다
  // 함수가 바뀌면 목록을 다시 받아 온다
  const [refundStatus, setRefundStatus] = useState<RefundStatus | undefined>()
  const load = useCallback(
    (query: { status?: PaymentStatus; page: number; size: number }) => listPayments({ ...query, refundStatus }),
    [refundStatus],
  )
  const list = usePagedList(load, pageSize, '결제 목록을 불러오지 못했습니다.')
  const changeRefundStatus = (next: RefundStatus | undefined) => {
    setRefundStatus(next)
    list.changePage(0) // 조건이 바뀌면 1쪽으로
  }
  return (
    <>
      <div className="page-head">
        {switcher}
        <Select
          placeholder="상태 전체"
          allowClear
          style={{ width: 160 }}
          options={toOptions(PAYMENT_STATUS)}
          onChange={list.changeStatus}
        />
        <Select
          placeholder="환불 전체"
          allowClear
          style={{ width: 160 }}
          options={REFUND_STATUS_OPTIONS}
          onChange={changeRefundStatus}
        />
        <Typography.Text type="secondary">{list.total.toLocaleString()}건</Typography.Text>
      </div>
      {list.error && <Alert type="error" showIcon title={list.error} />}
      <div ref={boxRef} className="fill fit-table">
        <Table
          rowKey="id"
          size="small"
          tableLayout="fixed"
          columns={paymentColumns}
          dataSource={list.items}
          loading={list.loading}
          pagination={{
            current: list.page + 1,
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

// 구독·결제 현황 (S15P31C109-342). 보기만 한다. 환불·해지·플랜 변경은 없다
// 결제에는 즉시 해지 환불을 함께 보여 준다 (387. 환불 실패는 관리자가 직접 확인할 대상)
// 구독과 결제를 한 줄의 전환 버튼으로 바꿔 본다 (탭보다 높이를 덜 쓴다, 363)
export function SubscriptionsPage() {
  const [view, setView] = useState<'구독' | '결제'>('구독')
  const switcher = (
    <>
      <Typography.Title level={4}>구독·결제</Typography.Title>
      <Segmented options={['구독', '결제']} value={view} onChange={setView} />
    </>
  )
  return view === '구독' ? <SubscriptionTable switcher={switcher} /> : <PaymentTable switcher={switcher} />
}
