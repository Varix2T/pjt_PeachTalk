import { PictureOutlined } from '@ant-design/icons'
import { Alert, App, Button, Col, Form, Input, Modal, Row, Select, Space, Tooltip, Typography } from 'antd'
import { useEffect, useRef, useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { createCharacter, createCharacterGroup, listCharacterGroups, uploadCharacterImage } from '../api/characters'
import type { CharacterCreate, CharacterGroup, CharacterGroupCreate } from '../api/characters'
import { ApiError } from '../api/client'
import { CharacterCreateImagesDrawer } from './CharacterCreateImagesDrawer'
import { CharacterFields } from './CharacterFields'
import { CODE_RULE, required } from './characterForm'
import { uploadPendingImages } from './characterImages'
import type { PendingImages } from './characterImages'

const NO_IMAGES: PendingImages = { gallery: [], background: null }

// 처음 값. 선제발화 간격은 서버 기본값(2~6시간)과 같다. 비워 둘 수 있는 칸은 빈 문자열로 둔다
const INITIAL_VALUES: Partial<CharacterCreate> = {
  channelPreviewText: '',
  voiceId: '',
  proactiveMinHours: 2,
  proactiveMaxHours: 6,
}

// 캐릭터 신규 등록 (S15P31C109-357)
// 수정 화면과 입력칸(CharacterFields)을 같이 쓰고, 등록할 때만 정하는 소속 그룹·코드를 위에 둔다
export function CharacterCreatePage() {
  const { message } = App.useApp()
  const navigate = useNavigate()
  const [form] = Form.useForm<CharacterCreate>()
  const [groups, setGroups] = useState<CharacterGroup[]>([])
  const [groupsLoading, setGroupsLoading] = useState(true)
  const [groupsError, setGroupsError] = useState<string | null>(null)
  const [groupModalOpen, setGroupModalOpen] = useState(false)
  const [saveError, setSaveError] = useState<string | null>(null)
  const [saving, setSaving] = useState(false)
  const [images, setImages] = useState<PendingImages>(NO_IMAGES)
  const [imagesOpen, setImagesOpen] = useState(false)
  const imagesRef = useRef(images)
  useEffect(() => {
    imagesRef.current = images
  }, [images])

  // 화면을 떠날 때 미리보기용 blob 주소를 정리한다
  useEffect(
    () => () => {
      const { gallery, background } = imagesRef.current
      ;[...gallery, ...(background ? [background] : [])].forEach((image) => URL.revokeObjectURL(image.previewUrl))
    },
    [],
  )

  useEffect(() => {
    listCharacterGroups()
      .then(setGroups)
      .catch((e: unknown) => setGroupsError(e instanceof ApiError ? e.message : '그룹 목록을 불러오지 못했습니다.'))
      .finally(() => setGroupsLoading(false))
  }, [])

  // 새 그룹을 만들면 목록에 넣고 바로 그 그룹을 고른 상태로 만든다
  const onGroupCreated = (group: CharacterGroup) => {
    setGroups((current) => [...current, group])
    form.setFieldValue('groupId', group.id)
    setGroupModalOpen(false)
    message.success(`그룹 "${group.name}"을(를) 만들었습니다.`)
  }

  const save = async (values: CharacterCreate) => {
    setSaving(true)
    setSaveError(null)
    let createdId: number
    try {
      createdId = (await createCharacter(values)).id
    } catch (e) {
      setSaveError(e instanceof ApiError ? e.message : '등록하지 못했습니다. 잠시 뒤 다시 시도해 주세요.')
      setSaving(false)
      return
    }
    // 사진은 캐릭터 ID가 생긴 뒤에야 올릴 수 있다. 실패해도 캐릭터는 이미 등록됐으므로 수정 화면으로 넘어가 다시 올리게 한다
    const failed = await uploadPendingImages(images, (type, file) => uploadCharacterImage(createdId, type, file))
    if (failed === 0) {
      message.success('등록했습니다.')
    } else {
      message.warning(
        `캐릭터는 등록했지만 사진 ${failed}장을 올리지 못했습니다. "사진 관리"에서 다시 올려 주세요.`,
        8,
      )
    }
    navigate(`/characters/${createdId}`)
  }

  const imageCount = images.gallery.length + (images.background ? 1 : 0)

  return (
    <>
      <div className="page-head">
        <Typography.Title level={4}>캐릭터 등록</Typography.Title>
        <Link to="/characters">목록으로</Link>
        <Tooltip title="등록한 캐릭터는 수정 화면에서 숨길 수 있습니다(삭제는 없음). 내용은 등록한 뒤에도 고칠 수 있지만 소속 그룹과 코드는 바꿀 수 없습니다. 사진은 등록한 뒤 수정 화면의 사진 관리에서도 바꿀 수 있습니다.">
          <Typography.Text type="secondary">등록하면 바로 앱 캐릭터 목록에 나오고 회원이 대화를 시작할 수 있습니다.</Typography.Text>
        </Tooltip>
        {/* 사진은 골라 두기만 하고 등록 직후 올린다 */}
        <Button
          icon={<PictureOutlined />}
          onClick={() => setImagesOpen(true)}
          disabled={saving}
          style={{ marginLeft: 'auto' }}
        >
          사진{imageCount > 0 ? ` (${imageCount}장)` : ''}
        </Button>
        {/* 저장 버튼을 제목 줄에 둬서 높이를 줄였다. 폼 밖에 있으므로 form.submit()으로 보낸다 (363) */}
        <Button type="primary" loading={saving} onClick={() => form.submit()}>
          등록
        </Button>
      </div>

      <CharacterCreateImagesDrawer
        open={imagesOpen}
        images={images}
        onClose={() => setImagesOpen(false)}
        onChange={setImages}
      />

      {groupsError && <Alert type="error" showIcon title={groupsError} />}
      {saveError && <Alert type="error" showIcon title={saveError} />}

      <Form<CharacterCreate>
        form={form}
        layout="vertical"
        initialValues={INITIAL_VALUES}
        onFinish={save}
        requiredMark={false}
        scrollToFirstError
        className="fill"
      >
        <CharacterFields
          mode="create"
          firstRow={
            // 등록 뒤에는 바꿀 수 없는 값
            <Row gutter={12}>
              <Col span={12}>
                <Form.Item
                  label="소속 그룹 (등록 뒤 변경 불가)"
                  required
                  tooltip="그룹의 배경 설정이 AI 대화 때 이 캐릭터의 페르소나 앞에 붙습니다. 다른 IP의 캐릭터는 그 IP의 그룹을 새로 만들어 넣어 주세요."
                >
                  <Space.Compact style={{ width: '100%' }}>
                    <Form.Item name="groupId" noStyle rules={[{ required: true, message: '소속 그룹을 골라 주세요.' }]}>
                      <Select
                        placeholder="그룹 선택"
                        loading={groupsLoading}
                        options={groups.map((group) => ({ value: group.id, label: `${group.name} (${group.code})` }))}
                      />
                    </Form.Item>
                    <Button onClick={() => setGroupModalOpen(true)}>새 그룹</Button>
                  </Space.Compact>
                </Form.Item>
              </Col>
              <Col span={12}>
                <Form.Item
                  label="코드 (등록 뒤 변경 불가)"
                  name="code"
                  rules={[required('코드'), { max: 50 }, CODE_RULE]}
                  tooltip="캐릭터를 구분하는 영문 이름입니다. 다른 캐릭터와 겹칠 수 없습니다."
                >
                  <Input placeholder="lumi" />
                </Form.Item>
              </Col>
            </Row>
          }
        />
      </Form>

      {/* 열 때마다 새로 그려 입력칸이 비어 있게 한다 */}
      {groupModalOpen && <CharacterGroupModal onCancel={() => setGroupModalOpen(false)} onCreated={onGroupCreated} />}
    </>
  )
}


// 새 그룹 만들기. 그룹만 먼저 만들어지고, 캐릭터 등록 화면으로 돌아와 이어서 입력한다
function CharacterGroupModal({
  onCancel,
  onCreated,
}: {
  onCancel: () => void
  onCreated: (group: CharacterGroup) => void
}) {
  const [form] = Form.useForm<CharacterGroupCreate>()
  const [error, setError] = useState<string | null>(null)
  const [saving, setSaving] = useState(false)

  const save = async (values: CharacterGroupCreate) => {
    setSaving(true)
    setError(null)
    try {
      onCreated(await createCharacterGroup(values))
    } catch (e) {
      setError(e instanceof ApiError ? e.message : '그룹을 만들지 못했습니다. 잠시 뒤 다시 시도해 주세요.')
      setSaving(false)
    }
  }

  return (
    <Modal
      open
      title="새 그룹 만들기"
      okText="그룹 만들기"
      cancelText="취소"
      confirmLoading={saving}
      onOk={() => form.submit()}
      onCancel={onCancel}
      width={640}
    >
      <Typography.Paragraph type="secondary">
        그룹은 만든 뒤 이 화면에서 고치거나 지울 수 없습니다. 솔로 캐릭터도 한 명짜리 그룹으로 만듭니다.
      </Typography.Paragraph>
      {error && <Alert type="error" showIcon title={error} style={{ marginBottom: 16 }} />}
      <Form<CharacterGroupCreate> form={form} layout="vertical" onFinish={save} requiredMark={false}>
        <Row gutter={16}>
          <Col span={12}>
            <Form.Item label="그룹 이름" name="name" rules={[required('그룹 이름'), { max: 100 }]}>
              <Input placeholder="피치걸스" />
            </Form.Item>
          </Col>
          <Col span={12}>
            <Form.Item label="그룹 코드" name="code" rules={[required('그룹 코드'), { max: 50 }, CODE_RULE]}>
              <Input placeholder="peachgirls" />
            </Form.Item>
          </Col>
        </Row>
        <Form.Item
          label="그룹 배경 설정"
          name="context"
          rules={[required('그룹 배경 설정')]}
          extra="그룹의 세계관·멤버 관계처럼 소속 캐릭터가 함께 쓰는 설정입니다. AI 대화 때 캐릭터 페르소나 앞에 붙습니다."
        >
          <Input.TextArea rows={8} />
        </Form.Item>
      </Form>
    </Modal>
  )
}
