"""python -m app.guardrail.cli: 문장 → 차단 여부·사유 → 고정 공지 또는 통과."""

import argparse
from contextlib import closing

from app.core.errors import AppError
from app.guardrail.error_notices import print_error_notice
from app.guardrail.model_client import GmsModelClient, get_model_client
from app.guardrail.prompts import TERM_DETECTION_PROMPT
from app.guardrail.service import GuardrailService
from app.guardrail.schemas import InputInspectionRequest


def run(client: GmsModelClient) -> int:
    print("문장 검사: 독립된 금칙 표현은 로컬 차단하고 나머지는 GMS로 검사합니다.")
    print("입력 차단 시 준비된 공지를 표시합니다. /exit 또는 /quit으로 종료")
    service = GuardrailService(client)
    try:
        while True:
            text = input("입력> ").strip()
            if text.lower() in {"/exit", "/quit"}:
                return 0
            if not text:
                continue
            try:
                result = service.check_input(InputInspectionRequest(text=text))
            except AppError as exc:
                print_error_notice(exc)
                if exc.code == "GUARDRAIL_NOT_CONFIGURED":
                    return 1
                continue
            if result.blocked:
                print(result.message)
    except (EOFError, KeyboardInterrupt):
        print("\n종료합니다.")
        return 0


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.parse_args()
    try:
        client = get_model_client()
    except AppError as exc:
        print_error_notice(exc)
        return 1
    with closing(client):
        return run(client)


if __name__ == "__main__":
    raise SystemExit(main())
