import { Tooltip, Typography } from 'antd'

// 가로 막대 그래프 한 개 (S15P31C109-343). 항목마다 이름 · 막대 · 값을 한 줄로 그린다
// 그래프 라이브러리를 쓰지 않는다. 막대 길이는 가장 큰 값을 100%로 두고 CSS 너비로 정한다
// 규칙: 막대는 한 가지 색(값이 크다고 색을 바꾸지 않는다), 왼쪽 기준선에서 자라고, 값은 막대 끝 바깥에 글자색으로 쓴다
export type BarRow = {
  key: string | number
  label: string
  value: number
}

const BAR_COLOR = '#2a78d6' // 흰 배경에서 대비 3:1 이상 (dataviz 검사 통과)
const VALUE_SPACE = 90 // 막대 끝에 값을 적을 자리 (가장 긴 막대도 값이 잘리지 않게 비워 둔다)

export function HorizontalBars({ title, unit, rows }: { title: string; unit: string; rows: BarRow[] }) {
  const max = Math.max(...rows.map((row) => row.value), 0)

  return (
    <div>
      <Typography.Text strong>{title}</Typography.Text>
      <div style={{ marginTop: 8, display: 'grid', gap: 8 }}>
        {rows.map((row) => {
          // 값이 모두 0이면 막대를 그리지 않는다 (0으로 나누지 않게)
          const ratio = max === 0 ? 0 : row.value / max
          const text = `${row.value.toLocaleString()}${unit}`
          return (
            // 줄 전체가 마우스·키보드 초점 대상이다 (막대가 짧거나 0이어도 값을 확인할 수 있게)
            <Tooltip key={row.key} title={`${row.label} · ${title} ${text}`} trigger={['hover', 'focus']}>
              <div className="hbar-row" tabIndex={0} style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
                <Typography.Text ellipsis style={{ width: 110, flex: 'none' }}>
                  {row.label}
                </Typography.Text>
                {/* 왼쪽 세로선이 기준선(0)이다 */}
                <div style={{ flex: 1, minWidth: 0, display: 'flex', alignItems: 'center', borderLeft: '1px solid #c3c2b7' }}>
                  <div
                    className="hbar-bar"
                    style={{
                      width: `calc((100% - ${VALUE_SPACE}px) * ${ratio})`,
                      height: 20,
                      background: BAR_COLOR,
                      borderRadius: '0 4px 4px 0', // 기준선 쪽은 각지게, 값 쪽 끝만 둥글게
                    }}
                  />
                  <Typography.Text style={{ marginLeft: 8, whiteSpace: 'nowrap', fontVariantNumeric: 'tabular-nums' }}>
                    {text}
                  </Typography.Text>
                </div>
              </div>
            </Tooltip>
          )
        })}
      </div>
    </div>
  )
}
