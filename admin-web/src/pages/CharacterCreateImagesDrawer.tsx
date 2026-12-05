import { ArrowLeftOutlined, ArrowRightOutlined, DeleteOutlined, PlusOutlined, UploadOutlined } from '@ant-design/icons'
import { Alert, Button, Drawer, Empty, Space, Tag, Tooltip, Typography } from 'antd'
import { useRef, useState } from 'react'
import { checkFile, moveImage } from './characterImages'
import type { PendingImage, PendingImages } from './characterImages'

// 캐릭터 등록 화면의 사진 서랍
// 등록 전에는 캐릭터 ID가 없어 사진 API(POST /admin/characters/{id}/images)를 부를 수 없으므로
// 여기서는 파일을 골라 두기만 하고, "등록"을 누르면 캐릭터를 만든 뒤 등록 화면이 차례로 올린다
// 골라 둔 상태는 등록 화면이 들고 있어 서랍을 닫았다 열어도 남는다

const THUMB = 120
const BACKGROUND_WIDTH = 120
const BACKGROUND_HEIGHT = 213 // 앱 프로필 화면처럼 세로로 긴 비율(9:16)

type Props = {
  open: boolean
  images: PendingImages
  onClose: () => void
  onChange: (images: PendingImages) => void
}

let keySeq = 0

function toPending(file: File): PendingImage {
  keySeq += 1
  return { key: `pending-${keySeq}`, file, previewUrl: URL.createObjectURL(file) }
}

function Preview({ image, alt, width, height }: { image: PendingImage; alt: string; width: number; height: number }) {
  return (
    <img
      src={image.previewUrl}
      alt={alt}
      style={{ width, height, objectFit: 'cover', borderRadius: 6, display: 'block' }}
    />
  )
}

export function CharacterCreateImagesDrawer({ open, images, onClose, onChange }: Props) {
  const [error, setError] = useState<string | null>(null)
  const galleryInput = useRef<HTMLInputElement>(null)
  const backgroundInput = useRef<HTMLInputElement>(null)

  const addGallery = (files: File[]) => {
    const problem = files.map(checkFile).find((message) => message !== null)
    if (problem) {
      setError(problem)
      return
    }
    setError(null)
    onChange({ ...images, gallery: [...images.gallery, ...files.map(toPending)] })
  }

  const setBackground = (file: File) => {
    const problem = checkFile(file)
    if (problem) {
      setError(problem)
      return
    }
    setError(null)
    if (images.background) {
      URL.revokeObjectURL(images.background.previewUrl)
    }
    onChange({ ...images, background: toPending(file) })
  }

  const removeGallery = (target: PendingImage) => {
    URL.revokeObjectURL(target.previewUrl)
    onChange({ ...images, gallery: images.gallery.filter((image) => image.key !== target.key) })
  }

  const removeBackground = () => {
    if (images.background) {
      URL.revokeObjectURL(images.background.previewUrl)
    }
    onChange({ ...images, background: null })
  }

  return (
    <Drawer
      title="사진 (등록할 때 함께 올라갑니다)"
      open={open}
      onClose={onClose}
      size={720}
      footer={
        <Space style={{ width: '100%', justifyContent: 'flex-end' }}>
          <Button type="primary" onClick={onClose}>
            확인
          </Button>
        </Space>
      }
    >
      <input
        ref={galleryInput}
        type="file"
        accept="image/png,image/jpeg"
        multiple
        hidden
        onChange={(event) => {
          const files = Array.from(event.target.files ?? [])
          event.target.value = '' // 같은 파일을 다시 골라도 onChange가 오도록 비운다
          if (files.length > 0) {
            addGallery(files)
          }
        }}
      />
      <input
        ref={backgroundInput}
        type="file"
        accept="image/png,image/jpeg"
        hidden
        onChange={(event) => {
          const file = event.target.files?.[0]
          event.target.value = ''
          if (file) {
            setBackground(file)
          }
        }}
      />

      <Space orientation="vertical" size={20} style={{ width: '100%' }}>
        <Typography.Text type="secondary">
          여기서 고른 사진은 아직 올라가지 않았습니다. 캐릭터 &quot;등록&quot;을 누르면 등록 직후 차례로 올라갑니다. jpg·png,
          5MB 이하. 사진 없이 등록하고 수정 화면의 &quot;사진 관리&quot;에서 나중에 올려도 됩니다.
        </Typography.Text>

        {error && <Alert type="error" showIcon title={error} closable={{ onClose: () => setError(null) }} />}

        <section>
          <div className="page-head" style={{ marginBottom: 10 }}>
            <Typography.Title level={5} style={{ margin: 0 }}>
              갤러리 {images.gallery.length}장
            </Typography.Title>
            <Typography.Text type="secondary">맨 앞 사진이 앱 대표(아바타) 사진입니다</Typography.Text>
            <Button
              icon={<PlusOutlined />}
              onClick={() => galleryInput.current?.click()}
              style={{ marginLeft: 'auto' }}
            >
              사진 추가
            </Button>
          </div>
          {images.gallery.length === 0 ? (
            <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="고른 갤러리 사진이 없습니다" />
          ) : (
            <div style={{ display: 'flex', flexWrap: 'wrap', gap: 12 }}>
              {images.gallery.map((image, index) => (
                <div key={image.key} style={{ width: THUMB }}>
                  <div style={{ position: 'relative' }}>
                    <Preview image={image} alt={`갤러리 ${index + 1}번`} width={THUMB} height={THUMB} />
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
                        disabled={index === 0}
                        onClick={() => onChange({ ...images, gallery: moveImage(images.gallery, index, -1) })}
                      />
                    </Tooltip>
                    <Tooltip title="뒤로">
                      <Button
                        size="small"
                        icon={<ArrowRightOutlined />}
                        aria-label={`${index + 1}번 사진 뒤로`}
                        disabled={index === images.gallery.length - 1}
                        onClick={() => onChange({ ...images, gallery: moveImage(images.gallery, index, 1) })}
                      />
                    </Tooltip>
                    <Tooltip title="빼기">
                      <Button
                        size="small"
                        danger
                        icon={<DeleteOutlined />}
                        aria-label={`${index + 1}번 사진 빼기`}
                        onClick={() => removeGallery(image)}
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
            {images.background ? (
              <Preview image={images.background} alt="배경 사진" width={BACKGROUND_WIDTH} height={BACKGROUND_HEIGHT} />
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
              <Button icon={<UploadOutlined />} onClick={() => backgroundInput.current?.click()}>
                {images.background ? '배경 바꾸기' : '배경 지정'}
              </Button>
              <Button danger icon={<DeleteOutlined />} disabled={!images.background} onClick={removeBackground}>
                배경 빼기
              </Button>
            </Space>
          </Space>
        </section>
      </Space>
    </Drawer>
  )
}
