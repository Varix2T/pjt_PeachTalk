import { useEffect, useRef, useState } from 'react'

// 표가 들어갈 상자의 높이를 재서, 스크롤 없이 한 쪽에 보여 줄 수 있는 줄 수를 알려 준다 (S15P31C109-363)
// 쓰는 법: const [boxRef, pageSize] = useFitPageSize() → <div ref={boxRef} className="fill fit-table"> 안에 표를 넣는다
// 창 크기를 바꾸면 줄 수도 다시 계산된다. 상자 높이를 재기 전에는 null이다 (그동안은 목록을 받아 오지 않는다)
//
// 아래 높이는 Ant Design 작은 표(size="small", 촘촘한 테마)를 실제 화면에서 잰 값이다. 표 모양을 바꾸면 다시 재야 한다
const HEAD_HEIGHT = 33 // 머리글 줄
const ROW_HEIGHT = 37 // 내용 한 줄. 작은 버튼이 있는 줄 높이이고, 버튼 없는 줄도 index.css에서 같은 높이로 맞춘다
const PAGINATION_HEIGHT = 46 // 쪽 번호 줄 (위아래 여백 포함)
const MIN_ROWS = 3

export function useFitPageSize() {
  const boxRef = useRef<HTMLDivElement>(null)
  const [pageSize, setPageSize] = useState<number | null>(null)

  useEffect(() => {
    const box = boxRef.current
    if (!box) {
      return
    }
    const measure = () => {
      const rows = Math.floor((box.clientHeight - HEAD_HEIGHT - PAGINATION_HEIGHT) / ROW_HEIGHT)
      setPageSize(Math.max(MIN_ROWS, rows))
    }
    measure()
    // ResizeObserver: 요소의 크기가 바뀔 때마다 알려 주는 브라우저 기능 (창 크기 변경, 메뉴 접힘 모두 잡힌다)
    const observer = new ResizeObserver(measure)
    observer.observe(box)
    // 창 크기 변경은 따로도 듣는다 (화면이 가려져 그리기가 멈춘 동안에는 ResizeObserver가 늦게 알려 줄 수 있다)
    window.addEventListener('resize', measure)
    return () => {
      observer.disconnect()
      window.removeEventListener('resize', measure)
    }
  }, [])

  return [boxRef, pageSize] as const
}
