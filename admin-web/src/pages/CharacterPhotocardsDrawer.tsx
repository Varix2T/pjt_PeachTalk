import { DeleteOutlined, PlusOutlined } from '@ant-design/icons'
import { Alert, App, Button, Drawer, Empty, InputNumber, Popconfirm, Select, Space, Spin, Tooltip, Typography } from 'antd'
import { useEffect, useRef, useState } from 'react'
import { ApiError } from '../api/client'
import {
  changePhotocardGrade,
  deletePhotocard,
  getCharacterPhotocards,
  registerPhotocard,
  savePhotocardRates,
} from '../api/photocards'
import type { CharacterPhotocards, GradeRate } from '../api/photocards'
import { AuthImage } from './AuthImage'
import { checkFile } from './characterImages'

// 캐릭터 수정 화면의 포토카드 관리 서랍 (S15P31C109-381)
// - 등급 확률: 등급마다 등장 확률(%)을 넣고 "확률 저장". 합이 100이어야 저장된다
// - 포토카드: 등급을 고르고 사진을 올리면 바로 등록된다. 등급 변경·삭제도 바로 반영된다
// 회원이 이 캐릭터와 대화를 50번 할 때마다 여기 등록한 카드 중 한 장을 받는다 (379)
// 서랍은 열 때마다 새로 그리고(destroyOnHidden) 서버에서 다시 읽는다

const CARD_WIDTH = 120
const CARD_HEIGHT = 160

type Props = {
  characterId: number
  characterName: string
  open: boolean
  onClose: () => void
}

// 소수 계산 오차를 피하려고 0.01% 단위 정수로 바꿔 더한다 (0.1 + 0.2 문제)
function sumPercent(values: (number | null)[]): number {
  return values.reduce<number>((sum, value) => sum + Math.round((value ?? 0) * 100), 0) / 100
}

export function CharacterPhotocardsDrawer({ characterId, characterName, open, onClose }: Props) {
  return (
    <Drawer title={`${characterName} 포토카드`} open={open} onClose={onClose} size={720} destroyOnHidden>
      <PhotocardsPanel characterId={characterId} />
    </Drawer>
  )
}

function PhotocardsPanel({ characterId }: { characterId: number }) {
  const { message } = App.useApp()
  const [data, setData] = useState<CharacterPhotocards | null>(null)
  const [rates, setRates] = useState<Record<string, number | null>>({}) // 화면에서 고치는 중인 확률
  const [newGrade, setNewGrade] = useState<string | null>(null) // 새 카드를 올릴 등급
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const fileInput = useRef<HTMLInputElement>(null)

  // 서버에서 받은 값으로 화면을 맞춘다
  const apply = (next: CharacterPhotocards) => {
    setData(next)
    setRates(Object.fromEntries(next.gradeRates.map((rate) => [rate.gradeCode, rate.ratePercent])))
    setNewGrade((current) => current ?? next.gradeRates.at(-1)?.gradeCode ?? null) // 처음에는 가장 낮은 등급
  }

  useEffect(() => {
    let cancelled = false
    getCharacterPhotocards(characterId)
      .then((next) => {
        if (!cancelled) {
          apply(next)
        }
      })
      .catch((e) => {
        if (!cancelled) {
          setError(e instanceof ApiError ? e.message : '포토카드를 불러오지 못했습니다.')
        }
      })
    return () => {
      cancelled = true
    }
  }, [characterId])

  // 서버를 바꾸는 일을 하나씩 실행하고, 끝나면 목록을 다시 읽는다
  const run = async (work: () => Promise<unknown>, done: string) => {
    setBusy(true)
    setError(null)
    try {
      await work()
      apply(await getCharacterPhotocards(characterId))
      message.success(done)
    } catch (e) {
      setError(e instanceof ApiError ? e.message : '처리하지 못했습니다. 잠시 뒤 다시 시도해 주세요.')
    } finally {
      setBusy(false)
    }
  }

  const upload = (file: File) => {
    const problem = checkFile(file)
    if (problem) {
      setError(problem)
      return
    }
    if (newGrade) {
      void run(() => registerPhotocard(characterId, newGrade, file), '포토카드를 등록했습니다.')
    }
  }

  if (!data) {
    return error ? <Alert type="error" showIcon title={error} /> : <Spin />
  }

  const total = sumPercent(data.gradeRates.map((rate) => rates[rate.gradeCode] ?? null))
  const allFilled = data.gradeRates.every((rate) => rates[rate.gradeCode] != null)
  const ratesChanged = data.gradeRates.some((rate) => rates[rate.gradeCode] !== rate.ratePercent)
  const ratesUnset = data.gradeRates.every((rate) => rate.ratePercent == null)
  const gradeOptions = data.gradeRates.map((rate) => ({ value: rate.gradeCode, label: rate.gradeName }))

  const saveRates = () =>
    run(
      () =>
        savePhotocardRates(
          characterId,
          data.gradeRates.map((rate) => ({ gradeCode: rate.gradeCode, ratePercent: rates[rate.gradeCode] ?? 0 })),
        ),
      '등급 확률을 저장했습니다.',
    )

  return (
    <Space orientation="vertical" size={20} style={{ width: '100%' }}>
      <input
        ref={fileInput}
        type="file"
        accept="image/png,image/jpeg"
        hidden
        onChange={(event) => {
          const file = event.target.files?.[0]
          event.target.value = '' // 같은 파일을 다시 골라도 onChange가 오도록 비운다
          if (file) {
            upload(file)
          }
        }}
      />

      <Typography.Text type="secondary">
        회원이 이 캐릭터와 대화를 50번 할 때마다 포토카드 한 장을 받습니다. 먼저 등급 확률로 등급을 정하고, 그 등급의 카드 중
        아직 없는 카드를 하나 줍니다.
      </Typography.Text>

      {error && <Alert type="error" showIcon title={error} closable={{ onClose: () => setError(null) }} />}
      {ratesUnset && (
        <Alert type="warning" showIcon title="등급 확률을 정하지 않아 이 캐릭터는 포토카드가 지급되지 않습니다." />
      )}

      <section>
        <div className="page-head" style={{ marginBottom: 10 }}>
          <Typography.Title level={5} style={{ margin: 0 }}>
            등급 확률
          </Typography.Title>
          <Typography.Text type={total === 100 ? 'secondary' : 'danger'}>합계 {total}% (100%여야 저장됩니다)</Typography.Text>
          <Button
            type="primary"
            onClick={saveRates}
            disabled={busy || !allFilled || total !== 100 || !ratesChanged}
            style={{ marginLeft: 'auto' }}
          >
            확률 저장
          </Button>
        </div>
        <Space size={16} wrap>
          {data.gradeRates.map((rate: GradeRate) => (
            <Space key={rate.gradeCode} size={6}>
              <Typography.Text>{rate.gradeName}</Typography.Text>
              <InputNumber
                aria-label={`${rate.gradeName} 확률`}
                min={0}
                max={100}
                step={1}
                precision={2}
                value={rates[rate.gradeCode]}
                onChange={(value) => setRates((current) => ({ ...current, [rate.gradeCode]: value }))}
                disabled={busy}
                style={{ width: 96 }}
                suffix="%"
              />
              <Typography.Text type="secondary">카드 {rate.cardCount}장</Typography.Text>
            </Space>
          ))}
        </Space>
      </section>

      <section>
        <div className="page-head" style={{ marginBottom: 10 }}>
          <Typography.Title level={5} style={{ margin: 0 }}>
            포토카드 {data.photocards.length}장
          </Typography.Title>
          <Typography.Text type="secondary">jpg·png, 5MB 이하</Typography.Text>
          <Space style={{ marginLeft: 'auto' }}>
            <Select
              aria-label="새 카드의 등급"
              value={newGrade}
              onChange={setNewGrade}
              options={gradeOptions}
              disabled={busy}
              style={{ width: 96 }}
            />
            <Button icon={<PlusOutlined />} onClick={() => fileInput.current?.click()} loading={busy} disabled={!newGrade}>
              카드 추가
            </Button>
          </Space>
        </div>
        {data.photocards.length === 0 ? (
          <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="등록한 포토카드가 없습니다" />
        ) : (
          <div style={{ display: 'flex', flexWrap: 'wrap', gap: 12 }}>
            {data.photocards.map((card) => (
              <div key={card.id} style={{ width: CARD_WIDTH }}>
                <AuthImage url={card.imageUrl} alt={`${card.gradeName} 포토카드 ${card.id}`} width={CARD_WIDTH} height={CARD_HEIGHT} />
                <Space size={4} style={{ marginTop: 6 }}>
                  <Select
                    size="small"
                    aria-label={`포토카드 ${card.id} 등급`}
                    value={card.gradeCode}
                    options={gradeOptions}
                    disabled={busy}
                    onChange={(gradeCode) => run(() => changePhotocardGrade(card.id, gradeCode), '등급을 바꿨습니다.')}
                    style={{ width: 80 }}
                  />
                  {card.ownerCount > 0 ? (
                    <Tooltip title={`회원 ${card.ownerCount}명이 얻은 카드는 지울 수 없습니다`}>
                      <Button size="small" danger icon={<DeleteOutlined />} aria-label={`포토카드 ${card.id} 지우기`} disabled />
                    </Tooltip>
                  ) : (
                    <Popconfirm
                      title="이 포토카드를 지울까요?"
                      okText="지우기"
                      cancelText="취소"
                      onConfirm={() => run(() => deletePhotocard(card.id), '포토카드를 지웠습니다.')}
                    >
                      <Button size="small" danger icon={<DeleteOutlined />} aria-label={`포토카드 ${card.id} 지우기`} disabled={busy} />
                    </Popconfirm>
                  )}
                </Space>
                <Typography.Text type="secondary" style={{ display: 'block', fontSize: 12 }}>
                  얻은 회원 {card.ownerCount}명
                </Typography.Text>
              </div>
            ))}
          </div>
        )}
      </section>
    </Space>
  )
}
