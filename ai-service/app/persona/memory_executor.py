"""대화 기억 작업을 안전 검사와 분리한다. 세션은 호출 함수가 소유한다."""
import asyncio
from concurrent.futures import ThreadPoolExecutor
import contextvars
from functools import partial
from threading import Lock
from typing import Callable, ParamSpec, TypeVar

_P = ParamSpec('_P')
_R = TypeVar('_R')
_WORKERS = 4
_lock = Lock()
_executor: ThreadPoolExecutor | None = None
_accepting = True


def start_chat_memory_executor() -> None:
    """앱 lifespan 재시작을 허용한다. 실제 스레드는 첫 작업 때 생성한다."""
    global _accepting
    with _lock:
        _accepting = True


async def run_chat_memory(func: Callable[_P, _R], /, *args: _P.args, **kwargs: _P.kwargs) -> _R:
    """to_thread와 같이 ContextVar를 전달하되 별도 최대 4개 작업자를 사용한다.

    await 취소는 실행 중 동기 함수를 중단하지 않는다. DB 세션은 기존처럼
    해당 함수 안에서 생성·사용·종료해야 한다. 대기 중 작업은 취소 가능하다.
    """
    global _executor
    loop = asyncio.get_running_loop()
    work = partial(contextvars.copy_context().run, func, *args, **kwargs)
    with _lock:
        if not _accepting:
            raise RuntimeError('Chat memory executor is shutting down')
        if _executor is None:
            _executor = ThreadPoolExecutor(max_workers=_WORKERS, thread_name_prefix='chat-memory')
        # 종료와 제출이 경합해 이미 닫힌 executor에 제출하지 않도록 보호한다.
        future = loop.run_in_executor(_executor, work)
    return await future


async def close_chat_memory_executor() -> None:
    """미시작 작업은 취소하고 실행 중 작업의 세션 정리가 끝날 때까지 기다린다."""
    global _executor, _accepting
    with _lock:
        _accepting = False
        executor, _executor = _executor, None
    if executor is not None:
        await asyncio.to_thread(executor.shutdown, wait=True, cancel_futures=True)
