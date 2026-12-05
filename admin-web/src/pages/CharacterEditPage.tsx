import {
  DownOutlined,
  EyeInvisibleOutlined,
  EyeOutlined,
  IdcardOutlined,
  NotificationOutlined,
  PictureOutlined,
} from '@ant-design/icons'
import { Alert, App, Button, Dropdown, Form, Spin, Tag, Typography } from 'antd'
import { useEffect, useState } from 'react'
import { Link, useParams } from 'react-router-dom'
import { getCharacter, hideCharacter, unhideCharacter, updateCharacter } from '../api/characters'
import type { CharacterDetail, CharacterImages, CharacterUpdate } from '../api/characters'
import { ApiError } from '../api/client'
import { formatDateTime } from '../format'
import { CharacterFields } from './CharacterFields'
import { CharacterEventsDrawer } from './CharacterEventsDrawer'
import { CharacterImagesDrawer } from './CharacterImagesDrawer'
import { CharacterPhotocardsDrawer } from './CharacterPhotocardsDrawer'

// 폼이 다루는 값. 서버의 null(없음)은 폼에서 빈 문자열로 다루고, 저장할 때 빈 문자열을 보내면 서버가 지운다
type CharacterForm = Required<CharacterUpdate>

function toForm(character: CharacterDetail): CharacterForm {
  return {
    name: character.name,
    nameEn: character.nameEn,
    shortBio: character.shortBio,
    bio: character.bio,
    initialMessage: character.initialMessage,
    channelPreviewText: character.channelPreviewText ?? '',
    themeColor: character.themeColor,
    avatarBgColor: character.avatarBgColor,
    personaProfile: character.personaProfile,
    voiceId: character.voiceId ?? '',
    proactiveMinHours: character.proactiveMinHours,
    proactiveMaxHours: character.proactiveMaxHours,
  }
}

// 캐릭터를 불러온 뒤에 수정 폼을 그린다
// 폼을 따로 뗀 이유: 폼(Form.useForm)은 화면에 그려질 때 만들어야 처음 값(initialValues)이 제대로 들어간다
export function CharacterEditPage() {
  const characterId = Number(useParams().characterId)
  const [character, setCharacter] = useState<CharacterDetail | null>(null)
  const [loadError, setLoadError] = useState<string | null>(null)

  useEffect(() => {
    getCharacter(characterId)
      .then(setCharacter)
      .catch((e: unknown) => setLoadError(e instanceof ApiError ? e.message : '캐릭터를 불러오지 못했습니다.'))
  }, [characterId])

  if (loadError) {
    return <Alert type="error" showIcon title={loadError} action={<Link to="/characters">목록으로</Link>} />
  }
  if (!character) {
    return <Spin />
  }
  return <CharacterEditForm key={character.id} loaded={character} />
}

function CharacterEditForm({ loaded }: { loaded: CharacterDetail }) {
  const { message, modal } = App.useApp()
  const [form] = Form.useForm<CharacterForm>()
  const [character, setCharacter] = useState(loaded)
  const [saveError, setSaveError] = useState<string | null>(null)
  const [saving, setSaving] = useState(false)
  const [imagesOpen, setImagesOpen] = useState(false)
  const [photocardsOpen, setPhotocardsOpen] = useState(false)
  const [eventsOpen, setEventsOpen] = useState(false)

  // 사진 서랍에서 서버에 반영된 사진을 받아 둔다. 대표 사진은 갤러리 1순위 (360)
  const applyImages = (images: CharacterImages) => {
    setCharacter((current) => ({
      ...current,
      ...images,
      profileImageUrl: images.galleryImages[0]?.imageUrl ?? null,
    }))
  }

  const [visibilityChanging, setVisibilityChanging] = useState(false)
  const hidden = character.hiddenAt !== null

  // 숨기기·숨김 해제 (404). 폼 저장과 따로 바로 반영된다. 확인 창을 거친다
  // 숨김은 언제든 풀 수 있어 코드 입력 같은 추가 확인은 두지 않는다
  const changeVisibility = () => {
    modal.confirm({
      title: hidden ? `${character.name}의 숨김을 해제할까요?` : `${character.name}을(를) 숨길까요?`,
      content: hidden
        ? '다시 앱 캐릭터 목록에 나오고, 회원이 기존 대화방에서 대화를 이어 갈 수 있습니다.'
        : '숨기면 앱 캐릭터 목록에서 사라지고 새 대화를 할 수 없습니다. 기존 대화는 회원이 계속 볼 수 있고, 언제든 다시 보이게 할 수 있습니다.',
      okText: hidden ? '숨김 해제' : '숨기기',
      okButtonProps: hidden ? undefined : { danger: true },
      cancelText: '취소',
      onOk: async () => {
        setVisibilityChanging(true)
        setSaveError(null)
        try {
          setCharacter(hidden ? await unhideCharacter(character.id) : await hideCharacter(character.id))
          message.success(hidden ? '숨김을 해제했습니다.' : '숨겼습니다.')
        } catch (e) {
          setSaveError(e instanceof ApiError ? e.message : '바꾸지 못했습니다. 잠시 뒤 다시 시도해 주세요.')
        } finally {
          setVisibilityChanging(false)
        }
      },
    })
  }

  const save = async (values: CharacterForm) => {
    setSaving(true)
    setSaveError(null)
    try {
      const saved = await updateCharacter(character.id, values)
      setCharacter(saved)
      form.setFieldsValue(toForm(saved))
      message.success('저장했습니다.')
    } catch (e) {
      setSaveError(e instanceof ApiError ? e.message : '저장하지 못했습니다. 잠시 뒤 다시 시도해 주세요.')
    } finally {
      setSaving(false)
    }
  }

  return (
    <>
      <div className="page-head">
        <Typography.Title level={4}>{character.name} 수정</Typography.Title>
        {hidden && (
          <Tag color="default" title={`${formatDateTime(character.hiddenAt)}에 숨김`}>
            숨김
          </Tag>
        )}
        <Link to="/characters">목록으로</Link>
        <Typography.Text type="secondary">
          ID {character.id} · 코드 {character.code} · 그룹 {character.groupName} · 페르소나 버전 {character.personaVersion} ·
          마지막 수정 {formatDateTime(character.updatedAt)}
        </Typography.Text>
        {/* 사진·포토카드·이벤트 메시지는 바로 반영되는 별도 API라 폼 저장과 따로 서랍에서 관리한다 (360·381·419)
            서랍이 늘어도 제목 줄이 넘치지 않게 "관리" 메뉴 하나로 묶었다 */}
        <Dropdown
          trigger={['click']}
          menu={{
            items: [
              { key: 'images', icon: <PictureOutlined />, label: '사진 관리', onClick: () => setImagesOpen(true) },
              { key: 'photocards', icon: <IdcardOutlined />, label: '포토카드', onClick: () => setPhotocardsOpen(true) },
              { key: 'events', icon: <NotificationOutlined />, label: '이벤트 메시지', onClick: () => setEventsOpen(true) },
            ],
          }}
        >
          <Button style={{ marginLeft: 'auto' }}>
            관리 <DownOutlined />
          </Button>
        </Dropdown>
        <Button
          danger={!hidden}
          icon={hidden ? <EyeOutlined /> : <EyeInvisibleOutlined />}
          loading={visibilityChanging}
          onClick={changeVisibility}
        >
          {hidden ? '숨김 해제' : '숨기기'}
        </Button>
        {/* 저장 버튼을 제목 줄에 둬서 높이를 줄였다. 폼 밖에 있으므로 form.submit()으로 보낸다 (363) */}
        <Button type="primary" loading={saving} onClick={() => form.submit()}>
          저장
        </Button>
      </div>

      <CharacterImagesDrawer
        characterId={character.id}
        characterName={character.name}
        open={imagesOpen}
        images={{ galleryImages: character.galleryImages, backgroundImage: character.backgroundImage }}
        onClose={() => setImagesOpen(false)}
        onChange={applyImages}
      />

      <CharacterPhotocardsDrawer
        characterId={character.id}
        characterName={character.name}
        open={photocardsOpen}
        onClose={() => setPhotocardsOpen(false)}
      />

      <CharacterEventsDrawer
        characterId={character.id}
        characterName={character.name}
        hidden={hidden}
        open={eventsOpen}
        onClose={() => setEventsOpen(false)}
      />

      {saveError && <Alert type="error" showIcon title={saveError} />}

      {/* 처음 값은 initialValues로 넣고, 저장 뒤에는 save()가 서버가 돌려준 값으로 다시 채운다 */}
      <Form<CharacterForm>
        form={form}
        layout="vertical"
        initialValues={toForm(loaded)}
        onFinish={save}
        requiredMark={false}
        className="fill"
      >
        <CharacterFields mode="edit" />
      </Form>
    </>
  )
}
