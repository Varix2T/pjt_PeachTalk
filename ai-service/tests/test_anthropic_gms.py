import asyncio
import json
import copy
import httpx
import pytest
from pydantic import SecretStr
from app.persona.anthropic_gms import AnthropicGmsReplyGenerator
from app.persona.runtime import PersonaRuntime
from app.persona.gms_errors import GmsResponseError
from app.persona.cli_provider import get_reply_generator

def config():
    return PersonaRuntime(_env_file=None, gms_api_key=SecretStr('test-key'), gms_protocol='anthropic',
        gms_chat_url='https://example.invalid/messages', gms_model='claude-sonnet-4-6', gms_max_output_tokens=1024)

def reply(stop='end_turn', text='안녕!'):
    return {'type':'message','role':'assistant','model':'claude-sonnet-4-6',
            'content':[{'type':'text','text':text}], 'stop_reason':stop,
            'usage':{'input_tokens':100,'output_tokens':10}}

def test_native_headers_payload_history_and_usage():
    messages=[{'role':'system','content':'full persona'}, {'role':'user','content':'이름은 민수야'},
              {'role':'assistant','content':'반가워'}, {'role':'user','content':'내 이름 기억해?'}]
    original=copy.deepcopy(messages)
    def handle(request):
        assert request.headers['x-api-key']=='test-key'
        assert request.headers['anthropic-version']=='2023-06-01'
        assert 'authorization' not in request.headers
        body=json.loads(request.content)
        assert body=={'system':'full persona','messages':messages[1:],'model':'claude-sonnet-4-6','max_tokens':1024,'stream':False}
        return httpx.Response(200,json=reply())
    result=asyncio.run(AnthropicGmsReplyGenerator(config(),transport=httpx.MockTransport(handle)).generate_result(messages))
    assert result.text=='안녕!' and result.prompt_tokens==100 and result.completion_tokens==10
    assert messages==original

@pytest.mark.parametrize('history',[[],[{'role':'user','content':'안녕'},{'role':'assistant','content':'반가워'}]])
def test_initiative_trigger_is_transport_only(history):
    messages=[{'role':'system','content':'persona'},*history,{'role':'developer','content':'idle instruction'}]
    original=copy.deepcopy(messages)
    body=AnthropicGmsReplyGenerator(config())._payload(messages)
    assert body['system']=='persona\n\nidle instruction'
    assert body['messages'][-1]['role']=='user'
    assert all(m['role'] in ('user','assistant') for m in body['messages'])
    assert messages==original

@pytest.mark.parametrize('stop,text,reason',[('max_tokens','partial','output_limit'),('end_turn',' ','empty_reply'),('tool_use','partial','incomplete_response')])
def test_incomplete_reply_is_not_success(stop,text,reason):
    generator=AnthropicGmsReplyGenerator(config(),transport=httpx.MockTransport(lambda r:httpx.Response(200,json=reply(stop,text))))
    with pytest.raises(GmsResponseError) as error:
        asyncio.run(generator.generate_result([{'role':'user','content':'hi'}]))
    assert error.value.reason==reason

def test_provider_selection(monkeypatch):
    monkeypatch.setattr('app.persona.cli_provider.get_persona_runtime',config)
    assert isinstance(get_reply_generator(),AnthropicGmsReplyGenerator)
