import { PictureOutlined } from '@ant-design/icons'
import { Spin } from 'antd'
import { useEffect, useState } from 'react'
import { apiImage } from '../api/client'

// 비공개 이미지(GET /api/images/{키})를 보여 주는 칸 (S15P31C109-360)
// <img src>로는 토큰을 붙일 수 없어서, 토큰을 붙여 파일로 받은 뒤 브라우저 안의 임시 주소(blob:)로 보여 준다
// 주소가 바뀌거나 화면에서 사라지면 임시 주소를 풀어 메모리를 돌려준다

// 받은 결과를 어떤 주소의 것인지와 함께 둔다. 주소가 바뀌면 예전 결과는 쓰지 않는다(그동안은 불러오는 중)
type Loaded = { url: string; objectUrl: string | null }

export function AuthImage({ url, alt, width, height }: { url: string; alt: string; width: number; height: number }) {
  const [loaded, setLoaded] = useState<Loaded | null>(null)

  useEffect(() => {
    let created: string | null = null
    let cancelled = false
    apiImage(url)
      .then((blob) => {
        if (cancelled) {
          return
        }
        created = URL.createObjectURL(blob)
        setLoaded({ url, objectUrl: created })
      })
      .catch(() => {
        if (!cancelled) {
          setLoaded({ url, objectUrl: null }) // 실패
        }
      })
    return () => {
      cancelled = true
      if (created) {
        URL.revokeObjectURL(created)
      }
    }
  }, [url])

  const current = loaded?.url === url ? loaded : null
  const box = {
    width,
    height,
    borderRadius: 6,
    background: '#f5f5f5',
    display: 'flex',
    alignItems: 'center',
    justifyContent: 'center',
    overflow: 'hidden',
  } as const

  if (!current) {
    return (
      <div style={box}>
        <Spin size="small" />
      </div>
    )
  }
  if (!current.objectUrl) {
    return (
      <div style={box} title="사진을 불러오지 못했습니다">
        <PictureOutlined style={{ fontSize: 24, color: '#bfbfbf' }} />
      </div>
    )
  }
  return <img src={current.objectUrl} alt={alt} style={{ ...box, objectFit: 'cover' }} />
}
