import json

import pytest

from app.persona.chat_emotion import parse_chat_answer
from app.persona.output_style import clean_persona_text


@pytest.mark.parametrize('tail', ['", "emotion":"happy"}', '",\n "emotion" : "neutral"}', '", "emotion":'])
def test_missing_opening_envelope_never_becomes_dialogue(tail):
    raw = '발표 응원할게!' + tail
    with pytest.raises(ValueError):
        parse_chat_answer(raw)
    with pytest.raises(ValueError):
        parse_chat_answer(json.dumps({'text': raw, 'emotion': 'happy'}))


def test_plain_dialogue_quotes_remain_valid():
    raw = '발표 전에 “천천히 해도 괜찮아”라고 생각해 봐.'
    assert parse_chat_answer(raw).text == raw


@pytest.mark.parametrize('tail', ['\n{"oops":""}', '\n{ "opps" : "" }', '\n{"oops":""}\n{"oops":""}'])
def test_screenshot_trailing_empty_artifact_is_removed(tail):
    text = '오늘은 감자랑 반숙 취향이 같다는 걸 알았네.'
    assert clean_persona_text(text + tail) == text
    assert parse_chat_answer(text + tail).text == text


@pytest.mark.parametrize('text', ['오류 내용은 {"oops":"확인 필요"}', '예시는 \'{"oops":""}\'야.',
    '내가 잘못 봤네. ("oops!")', '주말(토요일)에 보자.', '{"another":""}',
    '{"oops":""}\n그건 예시야.'])
def test_unrelated_text_and_meaningful_json_are_preserved(text):
    assert clean_persona_text(text) == text


@pytest.mark.parametrize('emotion', ['neutral', 'happy', 'shy', 'worried', 'surprised'])
def test_valid_emotion_survives_artifact_inside_or_after_envelope(emotion):
    text = '너랑 이야기해서 좋다.'
    for raw in [json.dumps({'text':text + '\n{"oops":""}', 'emotion':emotion}),
                json.dumps({'text':text, 'emotion':emotion}) + '\n{"oops":""}']:
        answer = parse_chat_answer(raw)
        assert clean_persona_text(answer.text) == text
        assert answer.emotion == emotion
