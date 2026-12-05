"""사용자 요청으로 비활성화한 추론 전환 실험. 실행 코드 없음."""
# def apply_cli_reasoning(generator, mode, configured_effort):
#     """Use a CLI-local settings copy; never mutate cached settings or .env."""
#     if mode not in ("on", "off"):
#         raise ValueError("추론 모드는 on 또는 off를 사용하세요.")
#     if generator.settings.gms_protocol != "responses":
#         raise ValueError("추론 ON/OFF는 Responses 방식에서만 지원합니다.")
#     # ON permits reasoning using the original non-none effort, or provider default.
#     # A default request does not guarantee a positive reasoning-token count.
#     effort = "none" if mode == "off" else (
#         configured_effort if configured_effort != "none" else None)
#     generator.settings = generator.settings.model_copy(update={"gms_reasoning_effort": effort})
#
#
# def describe_cli_reasoning(generator):
#     if generator.settings.gms_protocol != "responses":
#         return "추론 ON/OFF: 지원하지 않는 프로토콜입니다. Responses 방식이 필요합니다."
#     effort = generator.settings.gms_reasoning_effort
#     if effort == "none":
#         return ("추론: OFF (effort=none). 내부 검토를 줄여 응답시간이 빨라집니다. "
#                 "실제 속도와 품질은 모델·네트워크·대화에 따라 달라집니다.")
#     return (f"추론: ON (effort={effort or 'model-default'}). "
#             "기존 추론 설정을 사용합니다. 실제 추론 토큰 사용량은 응답별로 다를 수 있습니다.")
#
#
