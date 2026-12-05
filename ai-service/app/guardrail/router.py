"""문장 검사 API. main.py의 /guardrail 접두사로 연결된다."""

from fastapi import APIRouter, Depends

from app.guardrail.schemas import GuardrailResult, InputInspectionRequest, OutputInspectionRequest
from app.guardrail.service import GuardrailService, get_guardrail_service

router = APIRouter()


@router.get("/ping")
def ping() -> dict[str, str]:
    return {"module": "guardrail"}


@router.post("/input", response_model=GuardrailResult, response_model_exclude_none=True)
def check_input(
    request: InputInspectionRequest,
    service: GuardrailService = Depends(get_guardrail_service),
) -> GuardrailResult:
    return service.check_input(request)


@router.post("/output", response_model=GuardrailResult, response_model_exclude_none=True)
def check_output(
    request: OutputInspectionRequest,
    service: GuardrailService = Depends(get_guardrail_service),
) -> GuardrailResult:
    return service.check_output(request)
