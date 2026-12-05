import { ArrowLeftOutlined, ArrowRightOutlined, DeleteOutlined, PlusOutlined, UploadOutlined } from '@ant-design/icons'
import { Alert, App, Button, Drawer, Empty, Space, Tag, Tooltip, Typography } from 'antd'
import { useRef, useState } from 'react'
import { arrangeCharacterImages, uploadCharacterImage } from '../api/characters'
import type { CharacterImage, CharacterImages, CharacterImageType } from '../api/characters'
import { ApiError } from '../api/client'
import { AuthImage } from './AuthImage'
import { checkFile, isChanged, moveImage } from './characterImages'

// 캐릭터 수정 화면의 사진 관리 서랍 (S15P31C109-360)
// - 사진 올리기: 고르면 바로 서버에 올라가 앱에도 바로 보인다 (갤러리는 맨 뒤에 추가, 배경은 교체)
// - 순서 바꾸기·지우기: 화면에서만 바꿔 두고 "사진 저장"을 누르면 사진 정리 API로 한 번에 반영한다
// 수정 화면은 창 높이에 맞춰 스크롤 없이 배치돼 있어(363) 사진 영역은 제목 줄의 버튼으로 여는 서랍에 둔다
// 서랍은 열 때마다 새로 그린다(destroyOnHidden). 처음 상태는 캐릭터 상세 응답의 사진이다

const THUMB = 120
const BACKGROUND_WIDTH = 120
const BACKGROUND_HEIGHT = 213 // 앱 프로필 화면처럼 세로로 긴 비율(9:16)

type Props = {
  characterId: number
  characterName: string
  open: boolean
  images: CharacterImages
  onClose: () => void
  onChange: (images: CharacterImages) => void // 서버에 반영된 사진이 바뀔 때마다 (수정 화면이 들고 있는 값을 맞춘다)
}

export function CharacterImagesDrawer({ characterId, characterName, open, images, onClose, onChange }: Props) {
  const { message, modal } = App.useApp()
  const [saved, setSaved] = useState<CharacterImages>(images) // 서버에 반영된 상태
  const [edited, setEdited] = useState<CharacterImages>(images) // 화면에서 고치는 중인 상태
  const [uploading, setUploading] = useState<CharacterImageType | null>(null)
  const [saving, setSaving] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const fileInput = useRef<HTMLInputElement>(null)
  const pendingType = useRef<CharacterImageType>('GALLERY')

  const changed = isChanged(saved, edited)
  const busy = uploading !== null || saving

  const applySaved = (next: CharacterImages) => {
    setSaved(next)
    onChange(next)
  }

  const pickFile = (type: CharacterImageType) => {
    pendingType.current = type
    fileInput.current?.click()
  }

  const upload = async (file: File) => {
    const type = pendingType.current
    const problem = checkFile(file)
    if (problem) {
      setError(problem)
      return
    }
    setUploading(type)
    setError(null)
    try {
      const image = await uploadCharacterImage(characterId, type, file)
      if (type === 'GALLERY') {
        applySaved({ ...saved, galleryImages: [...saved.galleryImages, image] })
        setEdited((current) => ({ ...current, galleryImages: [...current.galleryImages, image] }))
      } else {
        applySaved({ ...saved, backgroundImage: image })
        setEdited((current) => ({ ...current, backgroundImage: image }))
      }
      message.success(type === 'GALLERY' ? '갤러리에 사진을 추가했습니다.' : '배경 사진을 바꿨습니다.')
    } catch (e) {
      setError(e instanceof ApiError ? e.message : '사진을 올리지 못했습니다. 잠시 뒤 다시 시도해 주세요.')
    } finally {
      setUploading(null)
    }
  }

  const save = async () => {
    setSaving(true)
    setError(null)
    try {
      const result = await arrangeCharacterImages(
        characterId,
        edited.galleryImages.map((image) => image.id),
        edited.backgroundImage?.id ?? null,
      )
      applySaved(result)
      setEdited(result)
      message.success('사진을 저장했습니다.')
    } catch (e) {
      // 400은 대개 다른 화면에서 사진이 바뀐 경우다
      setError(e instanceof ApiError ? e.message : '저장하지 못했습니다. 잠시 뒤 다시 시도해 주세요.')
    } finally {
      setSaving(false)
    }
  }

  const close = () => {
    if (!changed) {
      onClose()
      return
    }
    modal.confirm({
      title: '저장하지 않은 사진 변경이 있습니다',
      content: '순서 바꾸기·지우기가 반영되지 않습니다. 닫을까요?',
      okText: '닫기',
      cancelText: '계속 고치기',
      onOk: onClose,
    })
  }

  const setGallery = (galleryImages: CharacterImage[]) => setEdited((current) => ({ ...current, galleryImages }))

  return (
    <Drawer
      title={`${characterName} 사진`}
      open={open}
      onClose={close}
      size={720}
      destroyOnHidden
      footer={
        <Space style={{ width: '100%', justifyContent: 'flex-end' }}>
          <Button onClick={() => setEdited(saved)} disabled={!changed || busy}>
            되돌리기
          </Button>
          <Button type="primary" onClick={save} loading={saving} disabled={!changed || uploading !== null}>
            사진 저장
          </Button>
        </Space>
      }
    >
      <input
        ref={fileInput}
        type="file"
        accept="image/png,image/jpeg"
        hidden
        onChange={(event) => {
          const file = event.target.files?.[0]
          event.target.value = '' // 같은 파일을 다시 골라도 onChange가 오도록 비운다
          if (file) {
            void upload(file)
          }
        }}
      />

      <Space orientation="vertical" size={20} style={{ width: '100%' }}>
        <Typography.Text type="secondary">
          사진을 올리면 바로 앱에 반영됩니다. 순서 바꾸기·지우기는 &quot;사진 저장&quot;을 눌러야 반영됩니다. jpg·png,
          5MB 이하.
        </Typography.Text>

        {error && <Alert type="error" showIcon title={error} closable={{ onClose: () => setError(null) }} />}

        <section>
          <div className="page-head" style={{ marginBottom: 10 }}>
            <Typography.Title level={5} style={{ margin: 0 }}>
              갤러리 {edited.galleryImages.length}장
            </Typography.Title>
            <Typography.Text type="secondary">맨 앞 사진이 앱 대표(아바타) 사진입니다</Typography.Text>
            <Button
              icon={<PlusOutlined />}
              onClick={() => pickFile('GALLERY')}
              loading={uploading === 'GALLERY'}
              disabled={busy}
              style={{ marginLeft: 'auto' }}
            >
              사진 추가
            </Button>
          </div>
          {edited.galleryImages.length === 0 ? (
            <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="갤러리 사진이 없습니다" />
          ) : (
            <div style={{ display: 'flex', flexWrap: 'wrap', gap: 12 }}>
              {edited.galleryImages.map((image, index) => (
                <div key={image.id} style={{ width: THUMB }}>
                  <div style={{ position: 'relative' }}>
                    <AuthImage url={image.imageUrl} alt={`갤러리 ${index + 1}번`} width={THUMB} height={THUMB} />
                    <Tag color={index === 0 ? 'magenta' : 'default'} style={{ position: 'absolute', top: 6, left: 6 }}>
                      {index === 0 ? '대표' : index + 1}
                    </Tag>
                  </div>
                  <Space size={4} style={{ marginTop: 6, width: '100%', justifyContent: 'center' }}>
                    <Tooltip title="앞으로">
                      <Button
                        size="small"
                        icon={<ArrowLeftOutlined />}
                        aria-label={`${index + 1}번 사진 앞으로`}
                        disabled={index === 0 || busy}
                        onClick={() => setGallery(moveImage(edited.galleryImages, index, -1))}
                      />
                    </Tooltip>
                    <Tooltip title="뒤로">
                      <Button
                        size="small"
                        icon={<ArrowRightOutlined />}
                        aria-label={`${index + 1}번 사진 뒤로`}
                        disabled={index === edited.galleryImages.length - 1 || busy}
                        onClick={() => setGallery(moveImage(edited.galleryImages, index, 1))}
                      />
                    </Tooltip>
                    <Tooltip title="지우기">
                      <Button
                        size="small"
                        danger
                        icon={<DeleteOutlined />}
                        aria-label={`${index + 1}번 사진 지우기`}
                        disabled={busy}
                        onClick={() => setGallery(edited.galleryImages.filter((item) => item.id !== image.id))}
                      />
                    </Tooltip>
                  </Space>
                </div>
              ))}
            </div>
          )}
        </section>

        <section>
          <div className="page-head" style={{ marginBottom: 10 }}>
            <Typography.Title level={5} style={{ margin: 0 }}>
              배경
            </Typography.Title>
            <Typography.Text type="secondary">앱 캐릭터 프로필 화면의 배경 사진입니다</Typography.Text>
          </div>
          <Space align="end" size={12}>
            {edited.backgroundImage ? (
              <AuthImage
                url={edited.backgroundImage.imageUrl}
                alt="배경 사진"
                width={BACKGROUND_WIDTH}
                height={BACKGROUND_HEIGHT}
              />
            ) : (
              <div
                style={{
                  width: BACKGROUND_WIDTH,
                  height: BACKGROUND_HEIGHT,
                  borderRadius: 6,
                  border: '1px dashed #d9d9d9',
                  display: 'flex',
                  alignItems: 'center',
                  justifyContent: 'center',
                }}
              >
                <Typography.Text type="secondary">배경 없음</Typography.Text>
              </div>
            )}
            <Space orientation="vertical">
              <Button
                icon={<UploadOutlined />}
                onClick={() => pickFile('BACKGROUND')}
                loading={uploading === 'BACKGROUND'}
                disabled={busy}
              >
                {edited.backgroundImage ? '배경 바꾸기' : '배경 지정'}
              </Button>
              <Button
                danger
                icon={<DeleteOutlined />}
                disabled={!edited.backgroundImage || busy}
                onClick={() => setEdited((current) => ({ ...current, backgroundImage: null }))}
              >
                배경 지우기
              </Button>
            </Space>
          </Space>
        </section>
      </Space>
    </Drawer>
  )
}
