import { LogoutOutlined } from '@ant-design/icons'
import { Button, Layout, Menu, Typography } from 'antd'
import { Outlet, useLocation, useNavigate } from 'react-router-dom'
import { useAuth } from '../auth/useAuth'
import { MENU } from './menu'

const { Sider, Content } = Layout

// 로그인 뒤 모든 화면의 공통 틀: 왼쪽 메뉴(맨 아래에 관리자 이름·로그아웃) + 가운데 화면(Outlet)
// 화면 전체가 브라우저 창 높이(100vh)에 딱 맞고 페이지 스크롤이 없다 (S15P31C109-363).
// 각 화면은 가운데 영역(admin-content, 세로로 쌓는 flex 상자) 안에서 남는 높이에 맞춰 내용을 배치한다
export function AdminLayout() {
  const { member, logout } = useAuth()
  const location = useLocation()
  const navigate = useNavigate()

  // 하위 경로(/members/3)에서도 해당 메뉴가 선택돼 보이게 앞부분으로 찾는다
  const selected = MENU.find((entry) => location.pathname.startsWith(entry.path))

  return (
    <Layout style={{ height: '100vh', overflow: 'hidden' }}>
      <Sider breakpoint="lg" collapsedWidth={0} width={220}>
        {/* Sider 안쪽을 세로로 쌓아 메뉴가 남는 높이를 차지하고, 계정 영역이 맨 아래에 붙게 한다 */}
        <div style={{ height: '100%', display: 'flex', flexDirection: 'column' }}>
          <div style={{ padding: '18px 24px' }}>
            <Typography.Text strong style={{ color: '#fff', fontSize: 19 }}>
              피치톡 관리자
            </Typography.Text>
          </div>
          <Menu
            theme="dark"
            mode="inline"
            style={{ flex: 1, minHeight: 0 }}
            selectedKeys={selected ? [selected.path] : []}
            items={MENU.map((entry) => ({ key: entry.path, icon: entry.icon, label: entry.label }))}
            onClick={({ key }) => navigate(key)}
          />
          <div className="admin-account">
            <Typography.Text ellipsis style={{ color: 'rgba(255, 255, 255, 0.85)', flex: 1, minWidth: 0 }}>
              {member?.nickname}
            </Typography.Text>
            <Button size="small" icon={<LogoutOutlined />} onClick={() => void logout()}>
              로그아웃
            </Button>
          </div>
        </div>
      </Sider>
      <Content className="admin-content">
        <Outlet />
      </Content>
    </Layout>
  )
}
