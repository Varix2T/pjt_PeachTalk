import { Alert, Card, Empty, Pagination, Space, Spin, Tag, Typography } from 'antd'
import { useEffect, useRef, useState } from 'react'
import { Link, useParams } from 'react-router-dom'
import { ApiError } from '../api/client'
import { listConversationMessages } from '../api/conversations'
import type { ConversationMessage, ConversationMessagePage } from '../api/conversations'
import { formatDateTime } from '../format'

const PAGE_SIZE = 50

// 대화방 하나의 메시지를 읽기 전용으로 보여 준다 (S15P31C109-341). 수정·삭제는 없다
// 화면 전체는 스크롤하지 않고, 대화 상자 안에서만 스크롤해 메시지를 내려 본다 (363)
// 서버는 최신 메시지부터 준다. 1쪽이 가장 최근 50개이고, 한 쪽 안에서는 위에서 아래로 시간 순서가 되게 뒤집어 그린다
export function ConversationPage() {
  const conversationId = Number(useParams().conversationId)
  const [page, setPage] = useState(0)
  const [result, setResult] = useState<ConversationMessagePage | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<string | null>(null)
  const scrollBox = useRef<HTMLDivElement>(null)

  const changePage = (next: number) => {
    setLoading(true)
    setPage(next)
  }

  useEffect(() => {
    let ignore = false
    listConversationMessages(conversationId, page, PAGE_SIZE)
      .then((loaded) => {
        if (!ignore) {
          setResult(loaded)
          setError(null)
          // 쪽을 바꾸면 그 쪽의 첫 메시지(가장 오래된 것)부터 보이게 맨 위로 올린다
          scrollBox.current?.scrollTo({ top: 0 })
        }
      })
      .catch((e: unknown) => {
        if (!ignore) {
          setError(e instanceof ApiError ? e.message : '메시지를 불러오지 못했습니다.')
        }
      })
      .finally(() => {
        if (!ignore) {
          setLoading(false)
        }
      })
    return () => {
      ignore = true
    }
  }, [conversationId, page])

  if (error && !result) {
    return <Alert type="error" showIcon title={error} action={<Link to="/members">회원 목록으로</Link>} />
  }
  if (!result) {
    return <Spin />
  }

  const { conversation, items, totalElements } = result
  const pagination = (
    <Pagination
      current={page + 1} // 화면은 1쪽부터, 서버는 0부터
      pageSize={PAGE_SIZE}
      total={totalElements}
      size="small"
      showSizeChanger={false}
      onChange={(next) => changePage(next - 1)}
      showTotal={(total) => `메시지 ${total.toLocaleString()}개 · 1쪽이 가장 최근`}
    />
  )

  return (
    <>
      <div className="page-head">
        <Typography.Title level={4}>
          {conversation.memberNickname} × {conversation.characterName}
        </Typography.Title>
        <Link to={`/members/${conversation.memberId}`}>회원 상세로</Link>
        {totalElements > 0 && <div style={{ marginLeft: 'auto' }}>{pagination}</div>}
      </div>

      {error && <Alert type="error" showIcon title={error} />}

      {/* 카드가 남는 높이를 다 차지하고, 그 안의 메시지 영역만 스크롤된다 */}
      <Card className="fill fill-card" size="small">
        {totalElements === 0 ? (
          <Empty description="아직 메시지가 없습니다." />
        ) : (
          <div
            ref={scrollBox}
            style={{
              flex: 1,
              minHeight: 0,
              overflowY: 'auto',
              display: 'flex',
              flexDirection: 'column',
              gap: 10,
              padding: '4px 8px',
              opacity: loading ? 0.5 : 1, // 다른 쪽을 받아 오는 동안 흐리게
            }}
          >
            {[...items].reverse().map((message) => (
              <MessageBubble key={message.id} message={message} characterName={conversation.characterName} />
            ))}
          </div>
        )}
      </Card>
    </>
  )
}


// 회원 메시지는 오른쪽, 캐릭터 답변은 왼쪽에 그린다 (채팅 화면과 같은 방향)
function MessageBubble({ message, characterName }: { message: ConversationMessage; characterName: string }) {
  const fromMember = message.role === 'USER'
  const blocked = message.status === 'BLOCKED'
  return (
    <div style={{ alignSelf: fromMember ? 'flex-end' : 'flex-start', maxWidth: '70%' }}>
      <Space size={4} style={{ marginBottom: 4 }} wrap>
        <Typography.Text type="secondary" style={{ fontSize: 12 }}>
          {fromMember ? '회원' : characterName} · {formatDateTime(message.createdAt)}
        </Typography.Text>
        {blocked && <Tag color="red">차단됨</Tag>}
        {message.proactive && <Tag color="purple">선제발화</Tag>}
        {/* 관리자가 등록한 이벤트 메시지로 보낸 것 (418). 앱에서는 "이벤트 공지"로 보인다 */}
        {message.event && (
          <Tag color="magenta" title={`이벤트 #${message.event.id}`}>
            이벤트 공지 · {message.event.title}
          </Tag>
        )}
        {message.emotion && <Tag>{message.emotion}</Tag>}
      </Space>
      <div
        style={{
          padding: '8px 12px',
          borderRadius: 8,
          whiteSpace: 'pre-wrap', // 메시지 안의 줄바꿈을 그대로 보여 준다
          wordBreak: 'break-word',
          background: blocked ? '#fff1f0' : fromMember ? '#e6f4ff' : '#f5f5f5',
          border: blocked ? '1px solid #ffa39e' : '1px solid transparent',
        }}
      >
        {message.text}
      </div>
    </div>
  )
}
