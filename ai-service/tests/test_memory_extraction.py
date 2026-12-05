"""기억 추출 테스트 (S15P31C109-79). LLM은 가짜로 끼우고 실제 GMS는 부르지 않는다.

학습 예시: 사용자 1, 캐릭터 10. 101(면접+취향) → 125(날짜 정정) → 130(취소) → 140(잊어줘), 171·172(기분).
"""

import asyncio
from datetime import datetime, timedelta, timezone

import httpx
import pytest
from pydantic import SecretStr

from app.memory import extraction
from app.memory.extraction import ExtractionError, parse_gate, rule_skips, run_gate
from app.memory.llm import GmsMemoryLlm, LlmReply, MemoryLlmError, MemoryRuntime
from app.memory.schemas import ExtractionInput, LlmCallUsage, RecentMessage, SourceMessage

KST = timezone(timedelta(hours=9))


def _input(text: str, message_id: int = 125, recent: list[RecentMessage] | None = None) -> ExtractionInput:
    return ExtractionInput(
        user_id=1,
        character_id=10,
        message=SourceMessage(message_id=message_id, text=text, at=datetime(2026, 10, 15, 21, 0, tzinfo=KST)),
        recent=recent or [],
    )


class FakeLlm:
    """정해진 답을 차례로 돌려준다. 받은 메시지는 보관해 프롬프트 내용을 검사한다."""

    model = "fake-model"

    def __init__(self, *replies: str | MemoryLlmError) -> None:
        self._replies = list(replies)
        self.calls: list[list[dict[str, str]]] = []

    async def complete(self, messages: list[dict[str, str]]) -> LlmReply:
        self.calls.append(messages)
        reply = self._replies.pop(0)
        if isinstance(reply, MemoryLlmError):
            raise reply
        return LlmReply(text=reply, model=self.model, prompt_tokens=100, completion_tokens=3, elapsed_ms=250)


# --- 0단계 규칙 ---------------------------------------------------------------


@pytest.mark.parametrize(
    "text",
    ["ㅋㅋㅋ", "ㅎㅎ", "ㅠㅠ", "😂😂", "와...!!", "ㅠㅠ 헐", "👍", "!!!", "오오 ~~", "ㅋㅋㅋ 😆 헐"],
)
def test_rule_skips_exclamations_laughter_and_emoji(text: str) -> None:
    assert rule_skips(text) is True


@pytest.mark.parametrize(
    "text",
    ["응", "네", "ㅇㅇ", "21일로", "취소됐어", "ㅋㅋ 면접 취소됐어", "오늘 우울해서 빵 샀어", "헐 진짜? 나 21일이야", "ok"],
)
def test_rule_does_not_skip_short_answers_or_any_real_words(text: str) -> None:
    # 글자 수로 거르지 않는다. "응"은 직전 질문에 대한 답(변경 확인)일 수 있다.
    assert rule_skips(text) is False


# --- 1단계 게이트 -------------------------------------------------------------


@pytest.mark.parametrize(
    ("raw", "expected"),
    [
        ("예", True),
        ("아니오", False),
        ("아니요", False),
        ("  '아니오'  ", False),
        ("No", False),
        ("Yes", True),
        ("", True),  # 빈 답도 통과시킨다(재현율 우선)
        ("판단이 어렵습니다", True),
        ("아니, 잠깐. 예", False),  # '아니'로 시작하면 아니오로 본다. 프롬프트가 한 단어만 요구하므로 드문 경우
    ],
)
def test_parse_gate_only_clear_no_blocks(raw: str, expected: bool) -> None:
    assert parse_gate(raw) is expected


def test_gate_prompt_includes_previous_character_line_and_current_message() -> None:
    llm = FakeLlm("예")
    given = _input(
        "응",
        recent=[
            RecentMessage(role="user", text="면접 어떻게 됐어?", message_id=123),
            RecentMessage(role="assistant", text="면접 취소된 거야?"),
        ],
    )
    usage: list[LlmCallUsage] = []

    verdict = asyncio.run(run_gate(llm, given, usage))

    assert verdict.has_memory is True
    assert verdict.raw == "예"
    user_prompt = llm.calls[0][-1]["content"]
    assert "면접 취소된 거야?" in user_prompt
    assert user_prompt.endswith("응")
    assert "면접 어떻게 됐어?" not in user_prompt  # 직전 사용자 발화는 게이트에 넣지 않는다(짧게)
    assert llm.calls[0][0]["role"] == "system"


def test_gate_records_usage_with_tokens_and_elapsed() -> None:
    usage: list[LlmCallUsage] = []

    verdict = asyncio.run(run_gate(FakeLlm("아니오"), _input("ㅋㅋ 그렇구나 오늘 날씨 좋다", 171), usage))

    assert verdict.has_memory is False
    assert [u.model_dump() for u in usage] == [
        {
            "stage": "gate",
            "model": "fake-model",
            "prompt_tokens": 100,
            "completion_tokens": 3,
            "elapsed_ms": 250,
            "ok": True,
            "error": None,
        }
    ]


def test_gate_failure_becomes_503_and_keeps_failed_call_in_usage() -> None:
    usage: list[LlmCallUsage] = []
    llm = FakeLlm(MemoryLlmError("timeout", elapsed_ms=25_000, model="fake-model"))

    with pytest.raises(ExtractionError) as info:
        asyncio.run(run_gate(llm, _input("면접 취소됐어", 130), usage))

    assert info.value.status_code == 503
    assert info.value.code == "MEMORY_EXTRACTION_UNAVAILABLE"
    assert info.value.usage is usage
    assert usage[0].ok is False
    assert usage[0].error == "timeout"
    assert usage[0].elapsed_ms == 25_000


# --- GMS 연결부 (가짜 HTTP) ------------------------------------------------------


def _runtime(**extra) -> MemoryRuntime:
    fields = dict(
        gms_api_key=SecretStr("test-key"),
        gms_chat_url="https://example.invalid/chat/completions",
        gms_model="persona-model",
        gms_protocol="openai",
    )
    fields.update(extra)
    return MemoryRuntime(_env_file=None, **fields)


def _chat_completion(text: str) -> dict:
    return {
        "model": "gate-model",
        "choices": [{"message": {"content": text}, "finish_reason": "stop"}],
        "usage": {"prompt_tokens": 80, "completion_tokens": 2},
    }


def test_memory_runtime_falls_back_to_persona_model_and_overrides_per_stage() -> None:
    plain = _runtime()
    assert plain.gate_runtime().gms_model == "persona-model"
    assert plain.extract_runtime().gms_model == "persona-model"

    tuned = _runtime(
        memory_gate_model="gate-model",
        memory_gate_chat_url="https://example.invalid/openai/chat/completions",
        memory_gate_protocol="openai",
        memory_extract_model="extract-model",
        memory_llm_timeout_seconds=40,
    )
    gate = tuned.gate_runtime()
    assert (gate.gms_model, gate.gms_chat_url, gate.gms_protocol) == (
        "gate-model", "https://example.invalid/openai/chat/completions", "openai"
    )
    assert gate.gms_timeout_seconds == 40
    assert gate.gms_api_key.get_secret_value() == "test-key"  # 키는 하나를 같이 쓴다
    extract = tuned.extract_runtime()
    # 모델만 바꾸고 주소·프로토콜은 비우면 페르소나 값을 쓴다
    assert (extract.gms_model, extract.gms_chat_url, extract.gms_protocol) == (
        "extract-model", "https://example.invalid/chat/completions", "openai"
    )


def test_gms_memory_llm_returns_text_tokens_and_elapsed() -> None:
    seen: list[httpx.Request] = []

    def handle(request: httpx.Request) -> httpx.Response:
        seen.append(request)
        return httpx.Response(200, json=_chat_completion("예"))

    llm = GmsMemoryLlm(_runtime(memory_gate_model="gate-model").gate_runtime(), transport=httpx.MockTransport(handle))

    reply = asyncio.run(llm.complete([{"role": "system", "content": "s"}, {"role": "user", "content": "u"}]))

    assert reply.text == "예"
    assert reply.model == "gate-model"
    assert (reply.prompt_tokens, reply.completion_tokens) == (80, 2)
    assert reply.elapsed_ms >= 0
    body = seen[0].read().decode("utf-8")
    assert '"model": "gate-model"' in body or '"model":"gate-model"' in body
    assert "test-key" in seen[0].headers["Authorization"]


@pytest.mark.parametrize(
    ("make_response", "expected_kind"),
    [
        (lambda request: httpx.Response(500, json={"error": "boom"}), "http_500"),
        (lambda request: (_ for _ in ()).throw(httpx.ConnectError("down", request=request)), "network"),
        (lambda request: (_ for _ in ()).throw(httpx.ReadTimeout("slow", request=request)), "timeout"),
        (lambda request: httpx.Response(200, json={"choices": [{"message": {"content": ""}, "finish_reason": "stop"}]}), "response:empty_reply"),
        (lambda request: httpx.Response(200, json={"choices": [{"message": {"content": "x"}, "finish_reason": "length"}]}), "response:output_limit"),
    ],
)
def test_gms_memory_llm_classifies_failures_without_leaking_details(make_response, expected_kind: str) -> None:
    llm = GmsMemoryLlm(_runtime().gate_runtime(), transport=httpx.MockTransport(make_response))

    with pytest.raises(MemoryLlmError) as info:
        asyncio.run(llm.complete([{"role": "user", "content": "u"}]))

    assert info.value.kind == expected_kind
    assert "test-key" not in str(info.value)
    assert info.value.model == "persona-model"


def test_gms_memory_llm_without_model_is_not_configured() -> None:
    llm = GmsMemoryLlm(_runtime(gms_model=None).gate_runtime(), transport=httpx.MockTransport(lambda r: httpx.Response(200)))

    with pytest.raises(MemoryLlmError) as info:
        asyncio.run(llm.complete([{"role": "user", "content": "u"}]))

    assert info.value.kind == "not_configured"


def test_extraction_module_exposes_only_pure_helpers_without_db() -> None:
    # 이 단계의 함수들은 DB 없이 동작한다. 후보 수집(임베딩·검색)은 다음 단계에서 세션을 받는다.
    assert callable(extraction.rule_skips) and callable(extraction.parse_gate)


# --- 2단계 후보 수집 (개발 DB) ----------------------------------------------------

from datetime import date, time  # noqa: E402

from sqlalchemy.orm import Session  # noqa: E402

from app.memory import service  # noqa: E402
from app.memory.extraction import CANDIDATE_LIMIT, collect_candidates, parse_extraction_output  # noqa: E402
from app.memory.prompts import extraction_messages, format_now  # noqa: E402
from app.memory.schemas import MemoryEventChange, MemoryEventCreate  # noqa: E402
from tests.test_memory_embedding import FailingEmbedder, FakeEmbedder  # noqa: E402

USER_A = 990_001
CHAR_1 = 990_101


def _create(session: Session, content: str, kind: str = "fact", key: str = "misc", message_id: int = 101, **extra) -> int:
    request = MemoryEventCreate(
        user_id=USER_A, character_id=CHAR_1, source_message_id=message_id, kind=kind, event_key=key, content=content, **extra
    )
    return service.create_event(session, request, FakeEmbedder()).event_id


def _owner_input(text: str, message_id: int = 125) -> ExtractionInput:
    return ExtractionInput(
        user_id=USER_A,
        character_id=CHAR_1,
        message=SourceMessage(message_id=message_id, text=text, at=datetime(2026, 10, 15, 21, 0, tzinfo=KST)),
    )


def test_collect_with_few_memories_returns_all_without_embedding(db_session: Session) -> None:
    interview = _create(db_session, "10월 19일 오후 2시 피치회사 면접", "schedule", "interview", event_date=date(2026, 10, 19), event_time=time(14, 0))
    food = _create(db_session, "매운 음식은 잘 못 먹지만 순한 로제 떡볶이는 좋아함", "preference", "food")
    usage: list[LlmCallUsage] = []

    chosen = collect_candidates(db_session, FailingEmbedder(), _owner_input("그 면접 21일로 바뀌었어"), usage)

    assert [fact.event_id for fact in chosen] == [interview, food]
    assert usage == []  # 임베딩을 부르지 않았다 (FailingEmbedder가 호출됐다면 예외가 났을 것)


def test_collect_with_many_memories_takes_top_five_by_meaning_and_records_embedding(db_session: Session) -> None:
    interview = _create(db_session, "10월 19일 오후 2시 피치회사 면접", "schedule", "interview", event_date=date(2026, 10, 19), event_time=time(14, 0))
    for i, content in enumerate(["고양이를 키움", "판교에서 근무함", "아침형 인간임", "피아노를 배움", "부산 출신임", "커피를 좋아함"]):
        _create(db_session, content, message_id=102 + i)
    usage: list[LlmCallUsage] = []

    chosen = collect_candidates(db_session, FakeEmbedder(), _owner_input("피치회사 면접 21일로 바뀌었어"), usage)

    assert len(chosen) == CANDIDATE_LIMIT
    assert chosen[0].event_id == interview  # 같은 말이 많아 가장 가깝다
    assert [u.stage for u in usage] == ["embedding"]
    assert usage[0].ok is True and usage[0].model == "fake-bigram"


def test_collect_puts_pending_events_first_even_if_far(db_session: Session) -> None:
    far = _create(db_session, "xyz qwe asdf", "fact", "noise")  # 뜻이 멀어 상위 5건에 못 든다
    for i, content in enumerate(["면접 준비 중", "면접 복장 고민", "면접 장소 확인", "면접 질문 연습", "면접 전날 저녁", "면접 후 식사"]):
        _create(db_session, content, message_id=102 + i)
    held = MemoryEventChange(
        user_id=USER_A, character_id=CHAR_1, action="correct", content="바뀜", source_message_id=120,
        needs_review=True, review_reason="대상 불명",
    )
    assert service.apply_change(db_session, far, held).outcome == "held"
    usage: list[LlmCallUsage] = []

    chosen = collect_candidates(db_session, FakeEmbedder(), _owner_input("면접 21일로 바뀌었어"), usage)

    assert chosen[0].event_id == far and chosen[0].pending_review is True
    assert len(chosen) == CANDIDATE_LIMIT + 1
    assert len({fact.event_id for fact in chosen}) == len(chosen)


def test_collect_fails_instead_of_running_without_candidates(db_session: Session) -> None:
    for i in range(CANDIDATE_LIMIT + 1):
        _create(db_session, f"사실 {i}", message_id=101 + i)
    usage: list[LlmCallUsage] = []

    with pytest.raises(ExtractionError) as info:
        collect_candidates(db_session, FailingEmbedder(), _owner_input("면접 취소됐어"), usage)
    assert usage[0].ok is False and usage[0].error == "embedding_unavailable"
    assert info.value.usage is usage

    with pytest.raises(ExtractionError):
        collect_candidates(db_session, None, _owner_input("면접 취소됐어"), [])


# --- 3단계 프롬프트·출력 읽기 ----------------------------------------------------


def test_extraction_prompt_lists_now_candidates_recent_and_message() -> None:
    from app.memory.schemas import MemoryFact

    given = _input(
        "그 면접 21일로 바뀌었어. 시간은 그대로야.",
        recent=[RecentMessage(role="user", text="ㅋㅋ", message_id=123), RecentMessage(role="assistant", text="응응!")],
    )
    facts = [
        MemoryFact(event_id=501, version_id=1, version=1, kind="schedule", content="10월 19일 오후 2시 피치회사 면접",
                   event_date=date(2026, 10, 19), event_time=time(14, 0), event_state="scheduled", source_message_id=101),
        MemoryFact(event_id=502, version_id=2, version=1, kind="preference", content="매운 음식을 잘 못 먹음",
                   source_message_id=101, pending_review=True),
        MemoryFact(event_id=503, version_id=3, version=1, kind="schedule", content="10월 25일 부산 여행",
                   event_date=date(2026, 10, 25), event_state="scheduled", source_message_id=102),
    ]

    messages = extraction_messages(given, facts)

    assert messages[0]["role"] == "system" and "JSON" in messages[0]["content"]
    user = messages[1]["content"]
    assert "[지금 시각] 2026년 10월 15일 (목) 21:00 (Asia/Seoul)" in user
    assert "- id 501 | schedule | scheduled | 2026-10-19 14:00 | 10월 19일 오후 2시 피치회사 면접" in user
    assert "- id 502 | preference | 매운 음식을 잘 못 먹음 [확인 중" in user
    assert "- id 503 | schedule | scheduled | 2026-10-25 | 10월 25일 부산 여행" in user  # 시각 없는 일정은 날짜만
    assert "사용자: ㅋㅋ\n캐릭터: 응응!" in user
    assert user.endswith("[현재 사용자 메시지] (message_id 125)\n그 면접 21일로 바뀌었어. 시간은 그대로야.")


def test_extraction_prompt_without_candidates_or_recent_says_so() -> None:
    user = extraction_messages(_input("면접 있어"), [])[1]["content"]

    assert "[기존 기억 후보] (target_event_id는 이 목록의 ID만)\n- 없음" in user
    assert "[직전 대화]\n(없음)" in user


def test_format_now_converts_to_service_timezone() -> None:
    assert format_now(datetime(2026, 10, 15, 12, 0, tzinfo=timezone.utc)) == "2026년 10월 15일 (목) 21:00 (Asia/Seoul)"


@pytest.mark.parametrize(
    "text",
    [
        '{"candidates": [{"action": "create"}]}',
        '```json\n{"candidates": [{"action": "create"}]}\n```',
        '[{"action": "create"}]',
        '  {"candidates": [{"action": "create"}]}  ',
    ],
)
def test_parse_extraction_output_accepts_object_list_and_fences(text: str) -> None:
    assert parse_extraction_output(text) == [{"action": "create"}]


def test_parse_extraction_output_empty_list_is_normal() -> None:
    assert parse_extraction_output('{"candidates": []}') == []


@pytest.mark.parametrize(
    ("text", "message"),
    [
        ("후보 없음", "JSON이 아닙니다"),
        ('{"result": []}', "candidates"),
        ('{"candidates": "none"}', "candidates"),
        ('{"candidates": [1, 2]}', "객체가 아닙니다"),
    ],
)
def test_parse_extraction_output_rejects_wrong_shapes(text: str, message: str) -> None:
    with pytest.raises(ValueError, match=message):
        parse_extraction_output(text)
