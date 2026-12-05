import { Card, Col, Form, Input, InputNumber, Row } from 'antd'
import type { ReactNode } from 'react'
import { COLOR_RULE, required } from './characterForm'

// 캐릭터 등록·수정 화면이 같이 쓰는 입력칸 묶음 (프로필 / 페르소나 / 음성·선제발화)
// 바깥의 <Form> 안에 넣어 쓴다. 칸 이름은 관리자 캐릭터 API의 필드 이름과 같다
// mode에 따라 도움말만 다르다 (수정: 바뀌는 시점 안내, 등록: 처음 값 안내)
//
// 한 화면에 다 보이도록 두 칸으로 나눴다 (363): 왼쪽 프로필, 오른쪽 페르소나(남는 높이를 채움) + 음성·선제발화
// 도움말은 입력칸 아래 글 대신 이름 옆 물음표(tooltip)에 넣어 높이를 줄였다
// firstRow: 프로필 카드 맨 위에 더 넣을 줄 (등록 화면의 소속 그룹·코드)
export function CharacterFields({ mode, firstRow }: { mode: 'create' | 'edit'; firstRow?: ReactNode }) {
  const editing = mode === 'edit'
  return (
    <Row gutter={[10, 10]} className="fill">
      <Col xs={24} lg={14}>
        <Card title="프로필 (앱에 보이는 정보)" size="small">
          {firstRow}
          <Row gutter={12}>
            <Col span={6}>
              <Form.Item label="이름" name="name" rules={[required('이름'), { max: 100 }]}>
                <Input />
              </Form.Item>
            </Col>
            <Col span={6}>
              <Form.Item label="영문 이름" name="nameEn" rules={[required('영문 이름'), { max: 100 }]}>
                <Input />
              </Form.Item>
            </Col>
            <Col span={6}>
              <Form.Item label="대표 색" name="themeColor" rules={[required('대표 색'), COLOR_RULE]}>
                <Input placeholder="#FF8FA3" />
              </Form.Item>
            </Col>
            <Col span={6}>
              <Form.Item label="아바타 배경 색" name="avatarBgColor" rules={[required('아바타 배경 색'), COLOR_RULE]}>
                <Input placeholder="#FFE5EC" />
              </Form.Item>
            </Col>
          </Row>
          <Form.Item label="한 줄 소개" name="shortBio" rules={[required('한 줄 소개'), { max: 200 }]}>
            <Input showCount maxLength={200} />
          </Form.Item>
          <Row gutter={12}>
            <Col span={12}>
              <Form.Item label="상세 소개" name="bio" rules={[required('상세 소개')]}>
                {/* 높이를 고정한다. 글이 길면 입력칸 안에서 내려 본다 */}
                <Input.TextArea rows={4} style={{ resize: 'none' }} />
              </Form.Item>
            </Col>
            <Col span={12}>
              <Form.Item
                label="첫 인사"
                name="initialMessage"
                rules={[required('첫 인사')]}
                tooltip={
                  editing
                    ? '새로 만들어지는 대화방부터 적용됩니다. 이미 있는 대화방의 첫 인사는 바뀌지 않습니다.'
                    : '회원이 이 캐릭터와 대화방을 처음 열 때 캐릭터가 건네는 말입니다.'
                }
              >
                <Input.TextArea rows={4} style={{ resize: 'none' }} />
              </Form.Item>
            </Col>
          </Row>
          <Form.Item
            label="프로필 말풍선 문구"
            name="channelPreviewText"
            rules={[{ max: 100 }]}
            tooltip="비우면 앱 기본 문구가 보입니다. 줄바꿈도 그대로 저장됩니다."
            // 글자 수(11 / 100)가 입력칸 아래에 그려지므로 그 자리만큼 아래 여백을 둔다 (없으면 카드 밖으로 나간다)
            style={{ marginBottom: 20 }}
          >
            {/* 저장된 문구에 줄바꿈이 있다. 한 줄 입력칸(Input)은 줄바꿈을 지워 버리므로 여러 줄 입력칸을 쓴다 */}
            <Input.TextArea showCount maxLength={100} rows={2} style={{ resize: 'none' }} />
          </Form.Item>
        </Card>
      </Col>

      <Col xs={24} lg={10}>
        <Card title="페르소나 (AI 대화에 쓰는 설정, 앱에는 보이지 않음)" size="small" style={{ marginBottom: 10 }}>
          <Form.Item
            label="페르소나"
            name="personaProfile"
            rules={[required('페르소나')]}
            tooltip={
              editing
                ? '내용을 바꿔 저장하면 페르소나 버전이 1 오르고, 다음 대화부터 적용됩니다.'
                : '캐릭터의 성격·말투·설정을 적습니다. AI 대화 때 소속 그룹의 배경 설정 뒤에 이어 붙습니다.'
            }
            style={{ marginBottom: 0 }}
          >
            {/* 높이는 창 높이에 맞춘다 (index.css의 persona-input). 글이 길면 입력칸 안에서 내려 본다 */}
            <Input.TextArea className="persona-input" />
          </Form.Item>
        </Card>

        <Card title="음성·선제발화" size="small">
          <Row gutter={12}>
            <Col span={10}>
              <Form.Item
                label="음성 ID"
                name="voiceId"
                rules={[{ max: 50 }]}
                tooltip="AI 서버에 등록된 목소리 이름입니다. 비우면 이 캐릭터는 음성 듣기를 지원하지 않습니다."
                style={{ marginBottom: 0 }}
              >
                <Input />
              </Form.Item>
            </Col>
            <Col span={7}>
              <Form.Item
                label="선제발화 최소(시간)"
                name="proactiveMinHours"
                rules={[{ required: true, message: '최소 간격을 입력해 주세요.' }]}
                tooltip={`마지막 대화 뒤 최소~최대 사이의 시간이 지나면 캐릭터가 먼저 말을 겁니다.${editing ? ' 다음 예약부터 적용됩니다.' : ''}`}
                style={{ marginBottom: 0 }}
              >
                <InputNumber min={1} precision={0} style={{ width: '100%' }} />
              </Form.Item>
            </Col>
            <Col span={7}>
              <Form.Item
                label="선제발화 최대(시간)"
                name="proactiveMaxHours"
                dependencies={['proactiveMinHours']}
                style={{ marginBottom: 0 }}
                rules={[
                  { required: true, message: '최대 간격을 입력해 주세요.' },
                  ({ getFieldValue }) => ({
                    validator: (_, max: number | null) =>
                      max == null || max >= getFieldValue('proactiveMinHours')
                        ? Promise.resolve()
                        : Promise.reject(new Error('최대 간격은 최소 간격보다 작을 수 없습니다.')),
                  }),
                ]}
              >
                <InputNumber min={1} precision={0} style={{ width: '100%' }} />
              </Form.Item>
            </Col>
          </Row>
        </Card>
      </Col>
    </Row>
  )
}
