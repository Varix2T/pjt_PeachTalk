import { Alert, Input, Select, Table, Tag, Typography } from 'antd'
import type { TableColumnsType } from 'antd'
import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { ApiError } from '../api/client'
import { listMembers } from '../api/members'
import type { MemberPage, MemberSearch, MemberSummary } from '../api/members'
import { formatDateTime } from '../format'
import { MEMBER_STATUS_OPTIONS } from './memberStatus'
import { MemberStatusTag } from './MemberStatusTag'
import { useFitPageSize } from './useFitPageSize'

const columns: TableColumnsType<MemberSummary> = [
  { title: 'ID', dataIndex: 'id', width: 90 },
  {
    title: '이메일',
    render: (_, member) => <Link to={`/members/${member.id}`}>{member.email}</Link>,
  },
  { title: '닉네임', dataIndex: 'nickname' },
  {
    title: '역할',
    dataIndex: 'role',
    width: 100,
    render: (role: string) => (role === 'ADMIN' ? <Tag color="blue">관리자</Tag> : '회원'),
  },
  {
    title: '상태',
    dataIndex: 'status',
    width: 110,
    render: (_, member) => <MemberStatusTag status={member.status} />,
  },
  { title: '가입', dataIndex: 'createdAt', width: 170, render: formatDateTime },
]

export function MembersPage() {
  // 한 쪽에 보여 줄 줄 수는 창 높이에 맞춘다 (363). 높이를 재기 전(null)에는 받아 오지 않는다
  const [boxRef, pageSize] = useFitPageSize()
  // 검색 조건. 이 값이 바뀔 때마다 서버에서 그 페이지만 다시 받아 온다 (전체를 받아 화면에서 거르지 않는다)
  const [search, setSearch] = useState<Omit<MemberSearch, 'size'>>({ page: 0 })
  const [result, setResult] = useState<MemberPage | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<string | null>(null)

  // 조건을 바꾸면서 '불러오는 중' 표시도 같이 켠다 (끄는 것은 아래 응답 처리에서)
  const changeSearch = (patch: Partial<Omit<MemberSearch, 'size'>>) => {
    setLoading(true)
    setSearch((prev) => ({ ...prev, ...patch }))
  }

  useEffect(() => {
    // 조건을 빠르게 바꾸면 응답이 뒤섞여 올 수 있다. 이미 다른 조건으로 넘어갔으면 늦게 온 응답은 버린다
    if (pageSize === null) {
      return
    }
    let ignore = false
    listMembers({ ...search, size: pageSize })
      .then((page) => {
        if (!ignore) {
          setResult(page)
          setError(null)
        }
      })
      .catch((e: unknown) => {
        if (!ignore) {
          setError(e instanceof ApiError ? e.message : '회원 목록을 불러오지 못했습니다.')
        }
      })
      .finally(() => {
        if (!ignore) {
          setLoading(false)
        }
      })
    return () => {
      ignore = true
    }
  }, [search, pageSize])

  // 창 크기가 바뀌어 한 쪽 크기가 달라지면 쪽 번호가 범위를 벗어날 수 있다. 그때는 마지막 쪽을 보여 준다
  const lastPage = pageSize === null || !result ? 0 : Math.max(0, Math.ceil(result.totalElements / pageSize) - 1)
  if (result && search.page > lastPage) {
    setSearch((prev) => ({ ...prev, page: lastPage }))
  }

  return (
    <>
      <div className="page-head">
        <Typography.Title level={4}>회원</Typography.Title>
        <Input.Search
          placeholder="이메일 또는 닉네임"
          allowClear
          style={{ width: 280 }}
          onSearch={(keyword) => changeSearch({ keyword, page: 0 })}
        />
        <Select
          placeholder="상태 전체"
          allowClear
          style={{ width: 140 }}
          options={MEMBER_STATUS_OPTIONS}
          onChange={(status) => changeSearch({ status, page: 0 })}
        />
        {result && <Typography.Text type="secondary">{result.totalElements.toLocaleString()}명</Typography.Text>}
      </div>
      {error && <Alert type="error" showIcon title={error} />}
      <div ref={boxRef} className="fill fit-table">
      <Table
        rowKey="id"
        size="small"
        tableLayout="fixed"
        columns={columns}
        dataSource={result?.items ?? []}
        loading={loading}
        pagination={{
          current: search.page + 1, // 화면은 1쪽부터, 서버는 0부터
          pageSize: pageSize ?? 1,
          total: result?.totalElements ?? 0,
          showSizeChanger: false,
          onChange: (page) => changeSearch({ page: page - 1 }),
        }}
      />
      </div>
    </>
  )
}
