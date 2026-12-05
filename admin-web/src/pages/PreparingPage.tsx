import { Result } from 'antd'

// 아직 만들지 않은 메뉴의 자리 표시. 화면을 만들면 App.tsx에서 이 페이지를 실제 페이지로 바꾼다
export function PreparingPage({ title }: { title: string }) {
  return <Result status="info" title={title} subTitle="준비 중인 화면입니다." />
}
