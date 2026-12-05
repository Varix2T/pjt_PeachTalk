"""Spring 내부 호출용 POST /chat. 공개 사용자 인증·서비스 정책은 Spring 담당."""
from fastapi import APIRouter, BackgroundTasks, Depends
from app.guardrail.service import GuardrailService, get_guardrail_service
from app.memory.embedding import get_embedder
from app.persona.chat_service import generate_chat, get_chat_generator
from app.persona.gms import GmsReplyGenerator
from app.persona.schemas import AnswerResponse, BlockedResponse, ChatRequest

router = APIRouter()


@router.post("/chat", response_model=AnswerResponse | BlockedResponse, response_model_exclude_none=True)
async def chat(body: ChatRequest, background_tasks: BackgroundTasks,
               guardrail: GuardrailService = Depends(get_guardrail_service),
               generator: GmsReplyGenerator = Depends(get_chat_generator),
               embedder=Depends(get_embedder)):
    return await generate_chat(body, guardrail, generator, embedder, background_tasks)
