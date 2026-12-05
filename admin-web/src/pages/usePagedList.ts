import { useEffect, useState } from 'react'
import { ApiError } from '../api/client'
import type { PageResult } from '../api/subscriptions'

// 서버에서 한 쪽씩 받아 오는 목록의 공통 처리: 조건(상태)·쪽 번호를 바꾸면 그 쪽만 다시 받아 온다
// 조건을 빠르게 바꾸면 응답이 뒤섞여 올 수 있어, 이미 다른 조건으로 넘어갔으면 늦게 온 응답은 버린다
// size: 한 쪽 크기. 창 높이에 맞춰 정해지므로(useFitPageSize) 아직 모르면 null이고, 그동안은 받아 오지 않는다
export function usePagedList<T, S extends string>(
  load: (query: { status?: S; page: number; size: number }) => Promise<PageResult<T>>,
  size: number | null,
  errorMessage: string,
) {
  const [query, setQuery] = useState<{ status?: S; page: number }>({ page: 0 })
  const [result, setResult] = useState<PageResult<T> | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    if (size === null) {
      return
    }
    let ignore = false
    load({ ...query, size })
      .then((loaded) => {
        if (!ignore) {
          setResult(loaded)
          setError(null)
        }
      })
      .catch((e: unknown) => {
        if (!ignore) {
          setError(e instanceof ApiError ? e.message : errorMessage)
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
  }, [load, query, size, errorMessage])

  // 조건을 바꾸면서 '불러오는 중' 표시도 같이 켠다
  const change = (patch: Partial<{ status?: S; page: number }>) => {
    setLoading(true)
    setQuery((prev) => ({ ...prev, ...patch }))
  }

  // 창 크기가 바뀌어 한 쪽 크기가 달라지면 쪽 번호가 전체 범위를 벗어날 수 있다. 그때는 마지막 쪽을 보여 준다
  const total = result?.totalElements ?? 0
  const lastPage = size === null ? 0 : Math.max(0, Math.ceil(total / size) - 1)
  if (result && query.page > lastPage) {
    setQuery((prev) => ({ ...prev, page: lastPage }))
  }

  return {
    items: result?.items ?? [],
    total,
    page: query.page,
    loading,
    error,
    // 상태를 바꾸면 1쪽으로 돌아간다
    changeStatus: (status: S | undefined) => change({ status, page: 0 }),
    changePage: (page: number) => change({ page }),
  }
}
