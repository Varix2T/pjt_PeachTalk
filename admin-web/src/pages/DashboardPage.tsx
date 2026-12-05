import { Alert, Button, Card, Col, Row, Segmented, Spin, Statistic, Table, Tag, Typography } from 'antd'
import type { TableColumnsType } from 'antd'
import type { ReactNode } from 'react'
import { useCallback, useEffect, useState } from 'react'
import { ApiError } from '../api/client'
import { getDashboard } from '../api/dashboard'
import type { Dashboard } from '../api/dashboard'
import { formatDateTime } from '../format'
import { HorizontalBars } from './HorizontalBars'

type CharacterUsage = Dashboard['characters'][number]

// 숨긴 캐릭터(404)도 지난 이용 숫자는 그대로 보여 주고 이름 옆에 "숨김"을 붙인다
const characterLabel = (c: CharacterUsage) => (c.hidden ? `${c.name} (숨김)` : c.name)

const characterColumns: TableColumnsType<CharacterUsage> = [
  {
    title: '캐릭터',
    render: (_, c) => (
      <>
        {c.name}
        {c.hidden && <Tag style={{ marginLeft: 8 }}>숨김</Tag>}
      </>
    ),
  },
  { title: '대화방 수', dataIndex: 'conversations', width: 160, render: (n: number) => n.toLocaleString() },
  { title: '최근 7일 메시지', dataIndex: 'messagesLast7Days', width: 180, render: (n: number) => n.toLocaleString() },
]

// 숫자 한 칸. 카드 하나에 네 칸이 한 줄로 들어간다. 한 화면에 다 보이도록 숫자 크기를 카드 높이에 맞춰 정했다 (363)
// note: 숫자 아래에 붙이는 짧은 보충 설명 (선택)
function Stat({ title, value, suffix, note }: { title: string; value: number | string; suffix?: string; note?: string }) {
  return (
    <Col span={6}>
      <Statistic title={title} value={value} suffix={suffix} styles={{ content: { fontSize: 25 } }} />
      {note && <Typography.Text type="secondary">{note}</Typography.Text>}
    </Col>
  )
}

// 지표 묶음 카드. 넓은 화면에서는 두 개씩 나란히 놓인다
function StatCard({ title, children }: { title: string; children: ReactNode }) {
  return (
    <Col xs={24} lg={12}>
      <Card title={title} size="small">
        <Row gutter={12}>{children}</Row>
      </Card>
    </Col>
  )
}

// 서비스 이용 현황 (S15P31C109-343). 화면을 열거나 "새로 고침"을 누를 때마다 서버가 다시 센다
export function DashboardPage() {
  const [dashboard, setDashboard] = useState<Dashboard | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<string | null>(null)
  // 캐릭터별 이용은 그래프가 기본이고, 같은 숫자를 표로도 볼 수 있다
  const [characterView, setCharacterView] = useState<'그래프' | '표'>('그래프')

  const load = useCallback(() => {
    getDashboard()
      .then((loaded) => {
        setDashboard(loaded)
        setError(null)
      })
      .catch((e: unknown) => setError(e instanceof ApiError ? e.message : '현황을 불러오지 못했습니다.'))
      .finally(() => setLoading(false))
  }, [])

  useEffect(load, [load])

  const reload = () => {
    setLoading(true)
    load()
  }

  if (!dashboard) {
    return error ? <Alert type="error" showIcon title={error} /> : <Spin />
  }

  const { members, subscriptions, chat, characters, proactive, voice } = dashboard
  // 답장 비율은 0~1로 온다. 보낸 선제발화가 없으면 null이라 "-"로 보여 준다
  const replyRate = proactive.replyRate === null ? '-' : Math.round(proactive.replyRate * 100)

  return (
    <>
      <div className="page-head">
        <Typography.Title level={4}>대시보드</Typography.Title>
        <Typography.Text type="secondary">{formatDateTime(dashboard.generatedAt)} 기준 · 한국 시간</Typography.Text>
        <Button size="small" onClick={reload} loading={loading}>
          새로 고침
        </Button>
      </div>

      {error && <Alert type="error" showIcon title={error} />}

      {/* 캐릭터별 이용이 맨 위 (363). 캐릭터가 아주 많아져 화면을 넘으면 이 카드 안에서만 내려 본다 */}
      <Card
        title="캐릭터별 이용"
        size="small"
        style={{ minHeight: 0, display: 'flex', flexDirection: 'column' }}
        styles={{ body: { minHeight: 0, overflowX: 'hidden', overflowY: 'auto' } }}
        extra={<Segmented size="small" options={['그래프', '표']} value={characterView} onChange={setCharacterView} />}
      >
        {characterView === '표' ? (
          <Table rowKey="characterId" size="small" columns={characterColumns} dataSource={characters} pagination={false} />
        ) : (
          // 대화방 수와 메시지 수는 크기가 달라 한 그래프에 겹치지 않고 둘로 나눠 그린다. 두 그래프의 캐릭터 순서는 같다
          <Row gutter={[32, 12]}>
            <Col xs={24} lg={12}>
              <HorizontalBars
                title="대화방 수"
                unit="개"
                rows={characters.map((c) => ({ key: c.characterId, label: characterLabel(c), value: c.conversations }))}
              />
            </Col>
            <Col xs={24} lg={12}>
              <HorizontalBars
                title="최근 7일 메시지"
                unit="개"
                rows={characters.map((c) => ({ key: c.characterId, label: characterLabel(c), value: c.messagesLast7Days }))}
              />
            </Col>
          </Row>
        )}
      </Card>

      {/* flex: none → 지표 카드는 줄어들지 않는다. 높이가 모자라면 위의 캐릭터 카드가 줄어든다 */}
      <Row gutter={[10, 10]} style={{ flex: 'none' }}>
        <StatCard title="회원">
          <Stat title="전체 (탈퇴 제외)" value={members.total} suffix="명" />
          <Stat title="오늘 가입" value={members.joinedToday} suffix="명" />
          <Stat title="이용 제한" value={members.suspended} suffix="명" />
          <Stat title="탈퇴" value={members.withdrawn} suffix="명" />
        </StatCard>
        <StatCard title="오늘 대화">
          <Stat title="회원 메시지" value={chat.userMessagesToday} suffix="개" />
          <Stat title="캐릭터 답변" value={chat.assistantMessagesToday} suffix="개" />
          <Stat title="대화한 회원" value={chat.activeMembersToday} suffix="명" />
          <Stat title="차단된 메시지" value={chat.blockedMessagesToday} suffix="개" />
        </StatCard>
        <StatCard title="구독·매출">
          {subscriptions.plans.map((plan) => (
            <Stat key={plan.planCode} title={`${plan.planName} 이용`} value={plan.members} suffix="명" />
          ))}
          {/* 플랜 3개 + 매출로 한 줄(4칸)이 차서 환불은 칸을 따로 두지 않고 매출 아래에 적는다 (387) */}
          <Stat
            title="이번 달 매출"
            value={subscriptions.revenueThisMonth}
            suffix="원"
            note={`환불 ${subscriptions.refundedThisMonth.toLocaleString()}원 차감`}
          />
        </StatCard>
        <StatCard title="선제발화 (최근 7일) · 음성">
          <Stat title="보낸 선제발화" value={proactive.sentLast7Days} suffix="건" />
          <Stat title="답장 받은 비율" value={replyRate} suffix={proactive.replyRate === null ? undefined : '%'} />
          <Stat title="건너뜀 / 취소" value={`${proactive.skippedLast7Days} / ${proactive.canceledLast7Days}`} suffix="건" />
          <Stat title="오늘 음성 듣기" value={voice.ttsToday} suffix="회" />
        </StatCard>
      </Row>
    </>
  )
}
