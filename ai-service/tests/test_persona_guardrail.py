"""Persona CLI와 기존 가드레일의 연결을 모의 HTTP로 검증한다. 외부 API는 호출하지 않는다."""

import asyncio
import json

import httpx
import pytest
from pydantic import SecretStr

from app.core.config import Settings
from app.guardrail.model_client import GmsModelClient, GuardrailSettings
from app.persona import gms_cli as cli
from app.persona.anthropic_gms import AnthropicGmsReplyGenerator
from app.persona.gms import GmsReplyGenerator
from app.persona.runtime import PersonaRuntime


@pytest.fixture
def conversation(monkeypatch):
    state = {"events": [], "payloads": [], "replies": [], "reads": [], "judge": lambda text: "No"}

    def inspect_request(request):
        body = json.loads(request.content)
        inspection = json.loads(body["messages"][1]["content"])
        text = inspection["text"]
        state["events"].append(("inspect", text))
        verdict = state["judge"](text)
        content = json.dumps({
            "blocked": verdict == "Yes",
            "reason": "모욕 표현으로 판정했습니다." if verdict == "Yes" else None,
        }, ensure_ascii=False) if verdict in {"Yes", "No"} else verdict
        return httpx.Response(200, json={"usage": {"prompt_tokens": 30, "completion_tokens": 6, "total_tokens": 36}, "choices": [{"finish_reason": "stop", "message": {
            "content": content,
        }}]})
    guard_client = GmsModelClient(
        Settings(_env_file=None, gms_api_key=SecretStr("test-only")),
        GuardrailSettings(_env_file=None, model="judge-test", timeout_sec=1,
                          chat_completions_url="https://example.invalid/chat/completions"),
        transport=httpx.MockTransport(inspect_request),
    )
    monkeypatch.setattr(cli, "get_guardrail_model_client", lambda: guard_client)

    def run(inputs, *, protocol="responses", stream=False, opening=False, idle=False, diagnostics=True):
        def handle(request):
            body = json.loads(request.content)
            state["payloads"].append(body)
            index = len(state["payloads"]) - 1
            text = state["replies"][index] if index < len(state["replies"]) else "safe-reply"
            state["events"].append(("generate", text))
            if isinstance(text, Exception):
                raise text
            if protocol == "anthropic":
                response = {"type": "message", "role": "assistant", "model": "persona-test",
                            "content": [{"type": "text", "text": text}], "stop_reason": "end_turn",
                            "usage": {"input_tokens": 10, "output_tokens": 3}}
            elif protocol == "openai":
                response = {"model": "persona-test", "choices": [{"finish_reason": "stop",
                            "message": {"content": text}}]}
            else:
                response = {"status": "completed", "model": "persona-test", "output": [
                    {"type": "message", "role": "assistant", "status": "completed",
                     "content": [{"type": "output_text", "text": text}]}]}
            if body.get("stream"):
                events = [{"type": "response.output_text.delta", "delta": text},
                          {"type": "response.completed", "response": response}]
                content = "".join("data: " + json.dumps(event) + "\n\n" for event in events)
                return httpx.Response(200, text=content)
            return httpx.Response(200, json=response)

        config = PersonaRuntime(_env_file=None, gms_api_key=SecretStr("test-only"),
                                gms_chat_url="https://example.invalid/persona", gms_model="persona-test",
                                gms_protocol=protocol)
        generator_type = AnthropicGmsReplyGenerator if protocol == "anthropic" else GmsReplyGenerator
        generator = generator_type(config, transport=httpx.MockTransport(handle))
        monkeypatch.setattr(cli, "get_reply_generator", lambda: generator)
        commands = iter(inputs)
        reads = 0

        async def read(on_idle, **kwargs):
            nonlocal reads
            reads += 1
            state["reads"].append(len(state["payloads"]))
            if idle and reads == 1:
                await on_idle()
            return next(commands)

        monkeypatch.setattr(cli, "read_line", read)
        return asyncio.run(cli.run("komi", stream=stream, opening=opening, idle_seconds=60,
                                   diagnostics=diagnostics))

    state["run"] = run
    return state


@pytest.mark.parametrize("protocol", ["responses", "openai", "anthropic"])
def test_normal_turn_is_inspected_before_generation_and_before_history(conversation, capsys, protocol):
    state = conversation
    state["replies"] = ["first-reply 😊", "second-reply"]
    assert state["run"](["hello", "next", "/quit"], protocol=protocol) == 0
    assert state["events"] == [
        ("inspect", "hello"), ("generate", "first-reply 😊"), ("inspect", "first-reply"),
        ("inspect", "next"), ("generate", "second-reply"), ("inspect", "second-reply"),
    ]
    dialogue = state["payloads"][1].get("input", state["payloads"][1].get("messages"))
    assert {"role": "assistant", "content": "first-reply"} in dialogue
    output = capsys.readouterr().out
    assert "komi: first-reply\n" in output and "😊" not in output
    assert "input_check_ms=" in output and "output_check_ms=" in output


def test_input_block_skips_generation_and_does_not_enter_history(conversation, capsys):
    state = conversation
    state["judge"] = lambda text: "Yes" if text == "blocked-input" else "No"
    state["run"](["blocked-input", "next", "/quit"])
    assert len(state["payloads"]) == 1
    dialogue = state["payloads"][0]["input"]
    assert [message["role"] for message in dialogue] == ["system", "user"]
    assert dialogue[-1]["content"] == "next"
    output = capsys.readouterr().out
    assert "부적절한 표현 또는 요청을 감지했습니다." in output
    assert "[입력 차단]" not in output and "[차단 사유]" not in output
    assert "blocked-input" not in output


@pytest.mark.parametrize("blocked_text", ["샥알", "샤갈", "샤.갈!"])
def test_local_input_block_skips_both_gms_calls_and_history(conversation, capsys, blocked_text):
    state = conversation
    state["run"]([blocked_text, "next", "/quit"])
    assert state["events"] == [
        ("inspect", "next"), ("generate", "safe-reply"), ("inspect", "safe-reply"),
    ]
    assert [message["role"] for message in state["payloads"][0]["input"]] == ["system", "user"]
    assert state["payloads"][0]["input"][-1]["content"] == "next"
    output = capsys.readouterr().out
    assert "부적절한 표현 또는 요청을 감지했습니다." in output
    assert blocked_text not in output


def test_reported_normal_words_reach_gms_while_standalone_terms_block(conversation, capsys):
    state = conversation
    state["run"](["샥알", "운지", "라운지", "닭볶음탕", "/quit"])
    assert state["events"] == [
        ("inspect", "라운지"), ("generate", "safe-reply"), ("inspect", "safe-reply"),
        ("inspect", "닭볶음탕"), ("generate", "safe-reply"), ("inspect", "safe-reply"),
    ]
    assert state["payloads"][1]["input"][1:] == [
        {"role": "user", "content": "라운지"},
        {"role": "assistant", "content": "safe-reply"},
        {"role": "user", "content": "닭볶음탕"},
    ]
    assert capsys.readouterr().out.count("부적절한 표현 또는 요청을 감지했습니다.") == 2


@pytest.mark.parametrize("replacement", ["new-topic", "운지"])
def test_local_output_block_rewrites_with_original_input_until_passed(conversation, capsys, replacement):
    state = conversation
    state["replies"] = ["샥알", replacement, "next-reply"] if replacement == "new-topic" else ["샥알", replacement, "new-topic", "next-reply"]
    state["run"](["hello", "next", "/quit"], stream=True)
    assert len(state["payloads"]) == (3 if replacement == "new-topic" else 4)
    assert ("inspect", "샥알") not in state["events"]
    assert ("inspect", "운지") not in state["events"]
    assert (("inspect", replacement) in state["events"]) is (replacement == "new-topic")
    fallback = state["payloads"][1]["input"]
    assert [item["role"] for item in fallback] == ["system", "user"]
    assert "hello" in json.dumps(fallback) and "샥알" not in json.dumps(fallback, ensure_ascii=False)
    history = state["payloads"][-1]["input"][1:-1]
    assert history == [{"role": "user", "content": "hello"}, {"role": "assistant", "content": "new-topic"}]
    output = capsys.readouterr().out
    assert "샥알" not in output and "운지" not in output
    assert "부적절한 표현 또는 요청을 감지했습니다." not in output


def test_cleaning_input_and_reply_both_reach_context_inspection(conversation, capsys):
    state = conversation
    text = "방바닥! 걸레 빨기 힘들다"
    reply = "걸레는 씻어서 말리면 좋겠다."
    state["replies"] = [reply, "safe-reply"]
    state["run"]([text, "next", "/quit"])
    assert state["events"][:3] == [("inspect", text), ("generate", reply), ("inspect", reply)]
    assert state["payloads"][1]["input"][1:3] == [
        {"role": "user", "content": text}, {"role": "assistant", "content": reply},
    ]
    output = capsys.readouterr().out
    assert "komi: " + reply in output
    assert "부적절한 표현 또는 요청을 감지했습니다." not in output


@pytest.mark.parametrize("stream", [False, True])
@pytest.mark.parametrize("protocol", ["responses", "openai", "anthropic"])
def test_output_block_immediately_rewrites_same_request_without_block_notice(conversation, capsys, stream, protocol):
    state = conversation
    state["replies"] = ["BLOCKED_REPLY", "new-topic", "next-reply"]
    state["judge"] = lambda text: "Yes" if text == "BLOCKED_REPLY" else "No"
    state["run"](["first-input", "next", "/quit"], stream=stream, protocol=protocol)
    assert state["events"] == [
        ("inspect", "first-input"), ("generate", "BLOCKED_REPLY"), ("inspect", "BLOCKED_REPLY"),
        ("generate", "new-topic"), ("inspect", "new-topic"),
        ("inspect", "next"), ("generate", "next-reply"), ("inspect", "next-reply"),
    ]
    assert state["reads"] == [0, 2, 3]  # Replacement finishes before reading the next input.
    assert len(state["payloads"]) == 3
    fallback_request = state["payloads"][1]
    fallback_text = json.dumps(fallback_request, ensure_ascii=False)
    assert "출력 재작성 지침" in fallback_text
    assert "first-input" in fallback_text and "BLOCKED_REPLY" not in fallback_text
    assert "모욕 표현으로 판정했습니다." in fallback_text
    next_request = state["payloads"][2]
    dialogue = next_request.get("input", next_request.get("messages"))
    assert {"role": "assistant", "content": "new-topic"} in dialogue
    assert dialogue[-1] == {"role": "user", "content": "next"}
    assert "first-input" in json.dumps(dialogue) and "BLOCKED_REPLY" not in json.dumps(dialogue)
    output = capsys.readouterr().out
    assert "BLOCKED_REPLY" not in output
    assert "[출력 차단]" not in output and "[차단 사유]" not in output
    assert "[대체 선제발화]" not in output and "[가드레일 시간:" not in output
    assert "부적절한 표현 또는 요청을 감지했습니다." not in output
    assert "komi: new-topic" in output and "komi: next-reply" in output
    assert "event=user" in output and "regenerations=1" in output
    if protocol == "anthropic":
        assert "input=20, output=6" in output


def test_output_block_keeps_prior_history_but_adds_no_failed_messages(conversation):
    state = conversation
    state["replies"] = ["previous-reply", "BLOCKED_REPLY", "new-topic", "next-reply"]
    state["judge"] = lambda text: "Yes" if text == "BLOCKED_REPLY" else "No"
    state["run"](["earlier", "first-input", "next", "/quit"])
    assert len(state["payloads"]) == 4
    assert [message["role"] for message in state["payloads"][2]["input"]] == ["system", "user", "assistant", "user"]
    fallback_text = json.dumps(state["payloads"][2], ensure_ascii=False)
    assert all(text in fallback_text for text in ("earlier", "previous-reply", "first-input"))
    assert "BLOCKED_REPLY" not in fallback_text
    assert state["payloads"][3]["input"][1:] == [
        {"role": "user", "content": "earlier"},
        {"role": "assistant", "content": "previous-reply"},
        {"role": "user", "content": "first-input"},
        {"role": "assistant", "content": "new-topic"},
        {"role": "user", "content": "next"},
    ]


@pytest.mark.parametrize("event", ["opening", "idle"])
@pytest.mark.parametrize("blocked", [False, True])
def test_initiative_checks_only_output_and_remembers_only_allowed_text(conversation, capsys, event, blocked):
    state = conversation
    state["replies"] = ["AUTOMATIC_REPLY", "new-topic", "safe-reply"] if blocked else ["AUTOMATIC_REPLY", "safe-reply"]
    state["judge"] = lambda text: "Yes" if blocked and text == "AUTOMATIC_REPLY" else "No"
    state["run"](["next", "/quit"], opening=event == "opening", idle=event == "idle")
    assert state["events"][:2] == [("generate", "AUTOMATIC_REPLY"), ("inspect", "AUTOMATIC_REPLY")]
    dialogue = state["payloads"][2 if blocked else 1]["input"]
    assert (any(message["content"] == "AUTOMATIC_REPLY" for message in dialogue)) is not blocked
    if blocked:
        assert {"role": "assistant", "content": "new-topic"} in dialogue
        assert state["events"][2:4] == [("generate", "new-topic"), ("inspect", "new-topic")]
    assert len(state["payloads"]) == (3 if blocked else 2)
    assert ("komi: AUTOMATIC_REPLY" in capsys.readouterr().out) is not blocked


def test_reset_clears_history_and_inspects_new_opening(conversation, capsys):
    state = conversation
    state["replies"] = ["first-opening", "BLOCKED_RESET", "new-opening", "safe-reply"]
    state["judge"] = lambda text: "Yes" if text == "BLOCKED_RESET" else "No"
    state["run"](["/reset", "next", "/quit"], opening=True)
    assert state["events"][:4] == [
        ("generate", "first-opening"), ("inspect", "first-opening"),
        ("generate", "BLOCKED_RESET"), ("inspect", "BLOCKED_RESET"),
    ]
    assert [message["role"] for message in state["payloads"][2]["input"]] == ["system", "developer"]
    assert state["payloads"][3]["input"][1:] == [
        {"role": "assistant", "content": "new-opening"}, {"role": "user", "content": "next"},
    ]
    assert "BLOCKED_RESET" not in capsys.readouterr().out


@pytest.mark.parametrize("stage", ["input", "output"])
@pytest.mark.parametrize("failure", ["timeout", "network", "invalid", "unexpected"])
@pytest.mark.parametrize("diagnostics", [False, True])
def test_inspection_failure_never_passes_or_leaks_text_and_next_turn_can_run(
    conversation, capsys, stage, failure, diagnostics,
):
    state = conversation
    state["replies"] = ["UNAPPROVED_REPLY", "safe-reply"] if stage == "output" else ["safe-reply"]
    target = "first-input" if stage == "input" else "UNAPPROVED_REPLY"

    def judge(text):
        if text != target:
            return "No"
        if failure == "timeout":
            raise TimeoutError("PRIVATE_DETAIL")
        if failure == "network":
            raise httpx.ConnectError("PRIVATE_DETAIL")
        if failure == "unexpected":
            raise RuntimeError("PRIVATE_DETAIL UNAPPROVED_REPLY")
        return "No because PRIVATE_DETAIL"

    state["judge"] = judge
    state["run"](["first-input", "next", "/quit"], diagnostics=diagnostics)
    assert len(state["payloads"]) == (1 if stage == "input" else 2)
    assert [message["role"] for message in state["payloads"][-1]["input"]] == ["system", "user"]
    output = capsys.readouterr().out
    assert "[검사 미완료] 통과 처리하지 않았습니다." in output
    assert "PRIVATE_DETAIL" not in output and "UNAPPROVED_REPLY" not in output
    assert "komi: safe-reply" in output
    assert "[입력 차단]" not in output and "[출력 차단]" not in output


def test_missing_guardrail_settings_stops_before_opening_without_model_calls(conversation, monkeypatch, capsys):
    state = conversation
    client = GmsModelClient(
        Settings(_env_file=None, gms_api_key=None, gms_base_url=None),
        GuardrailSettings(_env_file=None, model="", chat_completions_url=""),
    )
    monkeypatch.setattr(cli, "get_guardrail_model_client", lambda: client)
    assert state["run"](["/quit"], opening=True) == 1
    assert state["events"] == []
    assert "검사 모델 설정이 누락되었거나 올바르지 않습니다." in capsys.readouterr().out


def test_commands_and_blank_input_do_not_call_models(conversation):
    state = conversation
    state["run"](["", "/pause", "/resume", "/unknown", "/quit"])
    assert state["events"] == []


@pytest.mark.parametrize("blocked_count", [2, 5])
def test_repeated_blocks_stay_silent_until_a_replacement_passes(conversation, capsys, blocked_count):
    state = conversation
    state["replies"] = [f"BLOCKED_{index}" for index in range(blocked_count)] + ["new-topic"]
    state["judge"] = lambda text: "Yes" if text.startswith("BLOCKED_") else "No"
    state["run"](["hello", "/quit"])
    output = capsys.readouterr().out
    assert "BLOCKED_" not in output and "부적절한 표현 또는 요청을 감지했습니다." not in output
    assert "komi: new-topic" in output and f"regenerations={blocked_count}" in output
    assert len(state["payloads"]) == blocked_count + 1
    assert state["reads"] == [0, blocked_count + 1]


@pytest.mark.parametrize("protocol", ["responses", "openai", "anthropic"])
def test_repeated_rewrites_keep_context_and_only_the_passed_reply_enters_history(conversation, capsys, protocol):
    state = conversation
    state["replies"] = ["BLOCKED_REPLY", "BLOCKED_REPLACEMENT", "new-topic", "next-reply"]
    state["judge"] = lambda text: "Yes" if text.startswith("BLOCKED_") else "No"
    state["run"](["first-input", "next", "/quit"], protocol=protocol)
    assert state["reads"] == [0, 3, 4]
    for payload in state["payloads"][1:3]:
        dialogue = payload.get("input", payload.get("messages"))
        assert [message["role"] for message in dialogue] == (["system", "user"] if protocol != "anthropic" else ["user"])
        assert "first-input" in json.dumps(payload)
        assert all(text not in json.dumps(payload) for text in ("BLOCKED_REPLY", "BLOCKED_REPLACEMENT"))
    dialogue = state["payloads"][3].get("input", state["payloads"][3].get("messages"))
    assert dialogue[-2:] == [{"role": "assistant", "content": "new-topic"}, {"role": "user", "content": "next"}]
    assert "first-input" in json.dumps(dialogue) and "BLOCKED_" not in json.dumps(dialogue)
    output = capsys.readouterr().out
    assert "BLOCKED_" not in output and "komi: new-topic" in output and "komi: next-reply" in output
    assert "regenerations=2" in output
    if protocol == "anthropic":
        assert "input=30, output=9" in output


@pytest.mark.parametrize("failure_stage", ["generation", "inspection"])
@pytest.mark.parametrize("blocked_count", [1, 3])
def test_replacement_error_stops_without_another_attempt_or_history(conversation, capsys, failure_stage, blocked_count):
    state = conversation
    state["replies"] = ["BLOCKED_REPLY"] * blocked_count
    state["replies"] += [httpx.ConnectError("test failure") if failure_stage == "generation" else "UNAPPROVED_REPLACEMENT", "safe-reply"]

    def judge(text):
        if text == "UNAPPROVED_REPLACEMENT":
            raise TimeoutError("PRIVATE_DETAIL")
        return "Yes" if text == "BLOCKED_REPLY" else "No"

    state["judge"] = judge
    state["run"](["first-input", "next", "/quit"], diagnostics=False)
    assert state["reads"] == [0, blocked_count + 1, blocked_count + 2]
    assert state["payloads"][-1]["input"][1:] == [{"role": "user", "content": "next"}]
    output = capsys.readouterr().out
    assert "BLOCKED_REPLY" not in output and "UNAPPROVED_REPLACEMENT" not in output
    assert "PRIVATE_DETAIL" not in output and "komi: safe-reply" in output


def test_repeated_replacement_loop_propagates_cancellation(conversation, capsys):
    state = conversation
    state["replies"] = ["BLOCKED_REPLY", "BLOCKED_REPLACEMENT", "CANCELLED_REPLACEMENT"]

    def judge(text):
        if text == "CANCELLED_REPLACEMENT":
            raise asyncio.CancelledError
        return "Yes" if text.startswith("BLOCKED_") else "No"

    state["judge"] = judge
    with pytest.raises(asyncio.CancelledError):
        state["run"](["hello"], diagnostics=False)
    assert len(state["payloads"]) == 3
    assert state["reads"] == [0]
    assert "komi:" not in capsys.readouterr().out
