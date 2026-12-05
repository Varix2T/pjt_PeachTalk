import asyncio
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager

from fastapi import FastAPI

from app.core.config import get_settings
from app.core.db import check_connection
from app.core.errors import register_error_handlers
from app.guardrail.router import router as guardrail_router
from app.guardrail.model_client import close_model_client
from app.memory.router import router as memory_router
from app.persona.router import router as persona_router
from app.persona.chat_router import router as chat_router
from app.persona.memory_executor import start_chat_memory_executor, close_chat_memory_executor
from app.persona.proactive_router import router as proactive_router
from app.tts.router import router as tts_router

settings = get_settings()


@asynccontextmanager
async def lifespan(_: FastAPI) -> AsyncIterator[None]:
    """서버 수명 동안 도는 것. 기억 워커(S15P31C109-229)는 MEMORY_WORKER_ENABLED=true일 때만 같은 프로세스에서 돈다."""
    start_chat_memory_executor()
    stop = asyncio.Event()
    worker_task: asyncio.Task[None] | None = None
    if settings.memory_worker_enabled:
        from app.memory.jobs import run_worker_loop

        worker_task = asyncio.create_task(run_worker_loop(stop))
    try:
        yield
    finally:
        try:
            stop.set()
            if worker_task is not None:
                await worker_task
        finally:
            try:
                close_model_client()
            finally:
                await close_chat_memory_executor()


app = FastAPI(title="PeachTalk AI Service", lifespan=lifespan)
register_error_handlers(app)

# 모듈별 라우터 연결. 새 모듈은 여기에 한 줄 추가한다.
app.include_router(memory_router, prefix="/memory", tags=["memory"])
app.include_router(persona_router, prefix="/persona", tags=["persona"])
app.include_router(guardrail_router, prefix="/guardrail", tags=["guardrail"])
app.include_router(chat_router, tags=["chat"])
app.include_router(proactive_router, tags=["chat"])
app.include_router(tts_router, tags=["tts"])


@app.get("/health")
def health() -> dict[str, str]:
    return {"status": "ok", "env": settings.app_env}


@app.get("/health/db")
def health_db() -> dict[str, object]:
    """DB 연결·pgvector·ai 스키마 상태. DB가 없으면 503."""
    return check_connection()
