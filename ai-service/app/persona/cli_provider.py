"""CLI 전용 GMS 공급자. FastAPI Request나 서버 수명에 의존하지 않는다."""
from app.persona.gms import GmsReplyGenerator
from app.persona.anthropic_gms import AnthropicGmsReplyGenerator
from app.persona.gms_errors import ModelNotConfiguredError
from app.persona.runtime import get_persona_runtime

def get_reply_generator():
    config = get_persona_runtime()
    if not (config.gms_api_key and config.gms_chat_url and config.gms_model):
        raise ModelNotConfiguredError
    if config.gms_protocol == "anthropic":
        return AnthropicGmsReplyGenerator(config)
    return GmsReplyGenerator(config)
