import { LinkOutlined, PlusOutlined } from '@ant-design/icons'
import { Alert, App, Button, Card, Drawer, Empty, Form, Input, Modal, Popconfirm, Space, Spin, Tag, Typography } from 'antd'
import { useEffect, useState } from 'react'
import {
  cancelCharacterEvent,
  createCharacterEvent,
  listCharacterEvents,
  updateCharacterEvent,
} from '../api/characterEvents'
import type { CharacterEvent } from '../api/characterEvents'
import { ApiError } from '../api/client'
import { formatDateTime } from '../format'
import type { CharacterEventForm } from './characterEvents'
import {
  emptyForm,
  fromKstInput,
  isChangeable,
  linkProblem,
  NICKNAME_PLACEHOLDER,
  previewBody,
  STATUS_LABELS,
  toCreate,
  toForm,
  toUpdate,
} from './characterEvents'

// 캐릭터 수정 화면의 이벤트 메시지 서랍 (S15P31C109-419, API 418)
// - 정한 시각에 이 캐릭터와 대화방이 있는 회원 모두에게 관리자가 쓴 문구를 캐릭터 메시지로 보낸다(푸시 포함)
// - 앱에서는 "이벤트 공지" 표시가 붙고, 링크가 있으면 버튼이 생긴다
// - 보낼 예정일 때만 고치거나 취소할 수 있다. 삭제는 없다
// 서랍은 열 때마다 새로 그리고(destroyOnHidden) 서버에서 다시 읽는다

const PREVIEW_NICKNAME = '복숭아'

type Props = {
  characterId: number
  characterName: string
  hidden: boolean // 숨긴 캐릭터는 등록·수정할 수 없다 (서버도 409로 막는다)
  open: boolean
  onClose: () => void
}

export function CharacterEventsDrawer({ characterId, characterName, hidden, open, onClose }: Props) {
  return (
    <Drawer title={`${characterName} 이벤트 메시지`} open={open} onClose={onClose} size={720} destroyOnHidden>
      <EventsPanel characterId={characterId} characterName={characterName} hidden={hidden} />
    </Drawer>
  )
}

// 편집 창 상태: 닫힘 · 새로 등록 · 기존 이벤트 수정
type Editing = null | { mode: 'create' } | { mode: 'edit'; event: CharacterEvent }

function EventsPanel({ characterId, characterName, hidden }: Omit<Props, 'open' | 'onClose'>) {
  const { message } = App.useApp()
  const [events, setEvents] = useState<CharacterEvent[] | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const [editing, setEditing] = useState<Editing>(null)

  const reload = async () => setEvents(await listCharacterEvents(characterId))

  useEffect(() => {
    let cancelled = false
    listCharacterEvents(characterId)
      .then((loaded) => {
        if (!cancelled) {
          setEvents(loaded)
        }
      })
      .catch((e) => {
        if (!cancelled) {
          setError(e instanceof ApiError ? e.message : '이벤트 메시지를 불러오지 못했습니다.')
        }
      })
    return () => {
      cancelled = true
    }
  }, [characterId])

  const cancel = async (event: CharacterEvent) => {
    setBusy(true)
    setError(null)
    try {
      await cancelCharacterEvent(event.id)
      await reload()
      message.success('이벤트를 취소했습니다.')
    } catch (e) {
      setError(e instanceof ApiError ? e.message : '취소하지 못했습니다. 잠시 뒤 다시 시도해 주세요.')
      await reload().catch(() => undefined) // 그 사이 보내기 시작했을 수 있어 상태를 다시 읽는다
    } finally {
      setBusy(false)
    }
  }

  if (!events) {
    return error ? <Alert type="error" showIcon title={error} /> : <Spin />
  }

  return (
    <Space orientation="vertical" size={16} style={{ width: '100%' }}>
      <Typography.Text type="secondary">
        정한 시각(한국 시간)에 {characterName}와(과) 대화방이 있는 회원 모두에게 아래 문구를 {characterName}의 메시지로
        보내고 푸시 알림을 보냅니다. 앱에서는 "이벤트 공지" 표시가 붙습니다. 본문의 {NICKNAME_PLACEHOLDER}은 회원 닉네임으로
        바뀝니다.
      </Typography.Text>

      {error && <Alert type="error" showIcon title={error} closable={{ onClose: () => setError(null) }} />}
      {hidden && <Alert type="warning" showIcon title="숨긴 캐릭터는 이벤트 메시지를 등록하거나 고칠 수 없습니다." />}

      <div className="page-head" style={{ marginBottom: 0 }}>
        <Typography.Title level={5} style={{ margin: 0 }}>
          이벤트 {events.length}건
        </Typography.Title>
        <Button
          type="primary"
          icon={<PlusOutlined />}
          onClick={() => setEditing({ mode: 'create' })}
          disabled={hidden || busy}
          style={{ marginLeft: 'auto' }}
        >
          이벤트 등록
        </Button>
      </div>

      {events.length === 0 ? (
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="등록한 이벤트 메시지가 없습니다" />
      ) : (
        events.map((event) => (
          <EventCard
            key={event.id}
            event={event}
            editLocked={hidden || busy}
            cancelLocked={busy}
            onEdit={() => setEditing({ mode: 'edit', event })}
            onCancel={() => cancel(event)}
          />
        ))
      )}

      {editing && (
        <EventFormModal
          characterId={characterId}
          editing={editing}
          onClose={() => setEditing(null)}
          onSaved={async (done) => {
            setEditing(null)
            await reload().catch(() => undefined)
            message.success(done)
          }}
        />
      )}
    </Space>
  )
}

function EventCard({
  event,
  editLocked,
  cancelLocked,
  onEdit,
  onCancel,
}: {
  event: CharacterEvent
  editLocked: boolean // 숨긴 캐릭터는 고칠 수 없다
  cancelLocked: boolean // 취소는 숨긴 캐릭터도 할 수 있다 (숨기기 전에 잡아 둔 이벤트를 멈출 수 있게)
  onEdit: () => void
  onCancel: () => void
}) {
  const status = STATUS_LABELS[event.status]
  const { total, sent, pending, failed } = event.delivery
  return (
    <Card size="small">
      <div className="page-head" style={{ marginBottom: 8 }}>
        <Tag color={status.color}>{status.text}</Tag>
        <Typography.Text strong>{event.title}</Typography.Text>
        <Typography.Text type="secondary">{formatDateTime(event.sendAt)}</Typography.Text>
        {isChangeable(event) && (
          <Space style={{ marginLeft: 'auto' }}>
            <Button size="small" onClick={onEdit} disabled={editLocked}>
              수정
            </Button>
            <Popconfirm
              title="이 이벤트를 취소할까요?"
              description="취소하면 보내지 않습니다. 다시 살릴 수 없습니다."
              okText="이벤트 취소"
              okButtonProps={{ danger: true }}
              cancelText="닫기"
              onConfirm={onCancel}
            >
              <Button size="small" danger disabled={cancelLocked}>
                취소
              </Button>
            </Popconfirm>
          </Space>
        )}
      </div>
      <Typography.Paragraph style={{ whiteSpace: 'pre-wrap', marginBottom: 6 }}>{event.body}</Typography.Paragraph>
      {event.linkUrl && (
        <Typography.Text type="secondary" style={{ display: 'block' }}>
          <LinkOutlined /> {event.linkLabel} ·{' '}
          <Typography.Link href={event.linkUrl} target="_blank" rel="noreferrer">
            {event.linkUrl}
          </Typography.Link>
        </Typography.Text>
      )}
      {total > 0 && (
        <Typography.Text type="secondary" style={{ display: 'block', marginTop: 4 }}>
          받을 회원 {total}명 · 보냄 {sent} · 남음 {pending}
          {failed > 0 && <Typography.Text type="danger"> · 실패 {failed}</Typography.Text>}
        </Typography.Text>
      )}
    </Card>
  )
}

function EventFormModal({
  characterId,
  editing,
  onClose,
  onSaved,
}: {
  characterId: number
  editing: Exclude<Editing, null>
  onClose: () => void
  onSaved: (done: string) => Promise<void>
}) {
  const [form] = Form.useForm<CharacterEventForm>()
  const [saving, setSaving] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const body = Form.useWatch('body', form) ?? ''
  const isEdit = editing.mode === 'edit'

  const save = async (values: CharacterEventForm) => {
    const problem = linkProblem(values.linkUrl, values.linkLabel)
    if (problem) {
      setError(problem)
      return
    }
    setSaving(true)
    setError(null)
    try {
      if (editing.mode === 'edit') {
        const update = toUpdate(editing.event, values)
        if (Object.keys(update).length > 0) {
          await updateCharacterEvent(editing.event.id, update)
        }
        await onSaved('이벤트를 수정했습니다.')
      } else {
        await createCharacterEvent(characterId, toCreate(values))
        await onSaved('이벤트를 등록했습니다.')
      }
    } catch (e) {
      setError(e instanceof ApiError ? e.message : '저장하지 못했습니다. 잠시 뒤 다시 시도해 주세요.')
    } finally {
      setSaving(false)
    }
  }

  return (
    <Modal
      open
      title={isEdit ? '이벤트 메시지 수정' : '이벤트 메시지 등록'}
      okText={isEdit ? '수정' : '등록'}
      cancelText="닫기"
      onOk={() => form.submit()}
      onCancel={onClose}
      confirmLoading={saving}
      width={600}
      destroyOnHidden
    >
      <Form<CharacterEventForm>
        form={form}
        layout="vertical"
        requiredMark={false}
        initialValues={editing.mode === 'edit' ? toForm(editing.event) : emptyForm()}
        onFinish={save}
      >
        {error && <Alert type="error" showIcon title={error} style={{ marginBottom: 12 }} />}
        <Form.Item
          name="title"
          label="제목 (관리용, 앱에는 보이지 않음)"
          rules={[{ required: true, whitespace: true, message: '제목을 입력해 주세요.' }]}
        >
          <Input maxLength={100} showCount placeholder="예: 3집 타이틀곡 발매" />
        </Form.Item>
        <Form.Item
          name="body"
          label="보낼 내용"
          extra={`${NICKNAME_PLACEHOLDER}을 넣으면 회원 닉네임으로 바뀝니다.`}
          rules={[{ required: true, whitespace: true, message: '보낼 내용을 입력해 주세요.' }]}
        >
          <Input.TextArea maxLength={1000} showCount autoSize={{ minRows: 3, maxRows: 8 }} />
        </Form.Item>
        {body.trim() && (
          <Alert
            type="info"
            title={`앱에서 보일 모습 (닉네임이 "${PREVIEW_NICKNAME}"일 때)`}
            description={<span style={{ whiteSpace: 'pre-wrap' }}>{previewBody(body, PREVIEW_NICKNAME)}</span>}
            style={{ marginBottom: 16 }}
          />
        )}
        <div style={{ display: 'flex', gap: 12 }}>
          <Form.Item name="linkUrl" label="링크 주소 (선택, https://)" style={{ flex: 2 }}>
            <Input maxLength={500} placeholder="https://" />
          </Form.Item>
          <Form.Item name="linkLabel" label="버튼 문구" style={{ flex: 1 }}>
            <Input maxLength={20} placeholder="예: 뮤직비디오 보기" />
          </Form.Item>
        </div>
        <Form.Item
          name="sendAt"
          label="보낼 시각 (한국 시간)"
          extra="배치 서버가 매분 확인해 이 시각이 지나면 보내기 시작합니다."
          rules={[
            {
              validator: (_, value: string) => {
                const iso = value ? fromKstInput(value) : null
                if (!iso) {
                  return Promise.reject(new Error('보낼 시각을 입력해 주세요.'))
                }
                if (new Date(iso).getTime() <= Date.now()) {
                  return Promise.reject(new Error('보낼 시각은 지금 이후로 입력해 주세요.'))
                }
                return Promise.resolve()
              },
            },
          ]}
        >
          <Input type="datetime-local" style={{ width: 240 }} />
        </Form.Item>
      </Form>
    </Modal>
  )
}
