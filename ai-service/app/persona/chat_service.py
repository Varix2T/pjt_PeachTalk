"""입력 검사 → 작업 등록 → 기억 조회 → 생성 → 출력 검사. 담당 모듈의 공개 API만 호출한다."""
from datetime import datetime
import asyncio

import httpx
from fastapi import BackgroundTasks
from pydantic import ValidationError
from sqlalchemy.exc import SQLAlchemyError
from sqlalchemy.orm import Session

from app.core.errors import AppError
from app.core.db import get_engine
from app.guardrail.schemas import GuardrailResult, InputInspectionRequest, OutputInspectionRequest
from app.guardrail.service import GuardrailService
from app.memory import jobs, worker
from app.memory.context import get_context
from app.memory.schemas import ContextRequest
from app.persona.anthropic_gms import AnthropicGmsReplyGenerator
from app.persona.chat_prompt import build_chat_messages, build_rewrite_messages
from app.persona.chat_emotion import CHAT_ANSWER_SCHEMA, parse_chat_answer
from app.persona.gms import GmsReplyGenerator
from app.persona.gms_errors import ModelNotConfiguredError
from app.persona.error_logging import log_chat_failure
from app.persona.output_style import clean_persona_text
from app.persona.runtime import get_persona_runtime
from app.persona.memory_executor import run_chat_memory
from app.persona.schemas import AnswerResponse, Blocked, BlockedResponse, ChatRequest


def get_chat_generator() -> GmsReplyGenerator:
    try:
        config = get_persona_runtime()
    except ValidationError:
        raise AppError("PERSONA_NOT_CONFIGURED", "대화 모델 설정을 확인해주세요.", 503) from None
    if config.gms_protocol == "anthropic":
        return AnthropicGmsReplyGenerator(config)
    return GmsReplyGenerator(config, response_schema=CHAT_ANSWER_SCHEMA)


def _inspect(check, text: str, *, output: bool = False) -> GuardrailResult:
    request = OutputInspectionRequest(text=text) if output else InputInspectionRequest(text=text)
    result = check(request)
    if not isinstance(result, GuardrailResult):
        raise AppError("GUARDRAIL_INVALID_RESULT", "검사 결과를 확인하지 못했습니다.", 502)
    return result


def _register_and_lookup(session: Session, body: ChatRequest, embedder, now: datetime):
    # registered는 응답 전에 commit된다. 생성/출력 검사 실패 때도 워커의 stale 회수가 가능하다.
    try:
        job = jobs.register_job(session, worker.extraction_input_from_chat(body.model_dump(mode="json")), request_id=None)
        job_id = job.id
    except SQLAlchemyError:
        session.rollback()
        # 사용자 입력을 기억 작업에 남기지 못한 채 조용히 정상 응답하지 않는다.
        raise AppError("MEMORY_JOB_UNAVAILABLE", "기억 작업을 등록하지 못했습니다. 잠시 후 다시 시도해주세요.", 503) from None
    try:
        context = get_context(session, ContextRequest(
            user_id=body.userId, character_id=body.characterId, query=body.message.text,
        ), now=now, embedder=embedder)
        return job_id, context
    finally:
        # 기억은 값 객체로 읽었다. 모델을 기다리는 동안 조회 트랜잭션을 붙잡지 않는다.
        session.rollback()


def _blocked(stage: str, result: GuardrailResult) -> BlockedResponse:
    # 현재 binary 가드레일에는 세부 분류가 없다. 없는 SEXUAL_CONTENT 등의 사유를 추측하지 않는다.
    return BlockedResponse(blocked=Blocked(stage=stage, code="CONTENT_BLOCKED", message=result.message))


def _register_and_lookup_owned(body: ChatRequest, embedder, now: datetime):
    # 동기 작업은 await 취소만으로 강제 종료되지 않는다. 세션을 같은 스레드에서
    # 생성·사용·종료하여 HTTP 응답 종료와 DB 세션 close가 경쟁하지 않게 한다.
    with Session(get_engine()) as session:
        return _register_and_lookup(session, body, embedder, now)


async def generate_chat(body: ChatRequest, guardrail: GuardrailService,
                        generator: GmsReplyGenerator, embedder, background_tasks: BackgroundTasks):
    seconds = getattr(generator.settings, 'chat_timeout_seconds', 25)
    try:
        async with asyncio.timeout(seconds):
            return await _generate_chat(body, guardrail, generator, embedder, background_tasks)
    except TimeoutError as error:
        log_chat_failure(body, "chat_deadline", error, "PERSONA_TIMEOUT")
        raise AppError('PERSONA_TIMEOUT', '대화 응답 시간이 초과되었습니다.', 504) from None


async def _generate_chat(body, guardrail, generator, embedder, background_tasks):
    checked = await asyncio.to_thread(_inspect, guardrail.check_input, body.message.text)
    if checked.blocked:
        return _blocked("INPUT", checked)
    now = datetime.now(generator.settings.tz)
    job_id, context = await run_chat_memory(_register_and_lookup_owned, body, embedder, now)
    base_messages = build_chat_messages(body, context, now)
    messages = base_messages
    attempt = 0
    while True:
        attempt += 1
        try:
            async with generator.connection():
                result = await generator.generate_result(messages)
        except ModelNotConfiguredError as error:
            log_chat_failure(body, "model_generation", error, "PERSONA_NOT_CONFIGURED", attempt=attempt)
            raise AppError("PERSONA_NOT_CONFIGURED", "대화 모델 설정을 확인해주세요.", 503) from None
        except (httpx.TimeoutException, TimeoutError) as error:
            log_chat_failure(body, "model_generation", error, "PERSONA_TIMEOUT", attempt=attempt)
            raise AppError("PERSONA_TIMEOUT", "대화 모델 응답 시간이 초과되었습니다.", 504) from None
        except (httpx.HTTPError, ValueError) as error:
            log_chat_failure(body, "model_generation", error, "PERSONA_UPSTREAM_ERROR", attempt=attempt)
            raise AppError("PERSONA_UPSTREAM_ERROR", "대화 모델 응답을 처리하지 못했습니다.", 502) from None
        stage = "parse_chat_answer"
        try:
            answer = parse_chat_answer(result.text)
            stage = "clean_persona_text"
            text = clean_persona_text(answer.text)
            if not text:
                raise ValueError("empty_reply")
            answer = answer.model_copy(update={"text": text})
        except ValueError as error:
            log_chat_failure(body, stage, error, "PERSONA_UPSTREAM_ERROR", action="regenerate", attempt=attempt)
            # 형식 오류는 현재 요청 문맥을 유지하고 실패한 출력은 추가하지 않는다.
            # 즉시 완료되는 생성기에서도 전체 시간 제한과 취소를 반영한다.
            await asyncio.sleep(0)
            continue
        checked = await asyncio.to_thread(_inspect, guardrail.check_output, answer.text, output=True)
        if not checked.blocked:
            break
        messages = build_rewrite_messages(base_messages, checked.reason)
    background_tasks.add_task(jobs.mark_queued_later, job_id)
    return AnswerResponse(answer=answer)
