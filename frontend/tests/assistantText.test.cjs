const assert = require('node:assert/strict');
const test = require('node:test');
const { createServices } = require('./helpers/loadServices.cjs');
const { parseMessage } = createServices().load('src/services/chatApi.ts');
const message = (text, sender = 'ai') => ({ id: '10', characterId: '1', sender, text,
  createdAt: '2026-11-03T13:35:00+09:00', status: 'sent', voiceState: 'none', emotion: 'happy' });

test('stored duplicate dialogue and emotion JSON renders only dialogue, preserving expression metadata', () => {
  const text = '따끈한 밥 한 공기 차려주고 싶네.';
  const result = parseMessage(message(text + '\n\n' + JSON.stringify({ text, emotion: 'neutral' })));
  assert.equal(result.text, text);
  assert.equal(result.emotion, 'happy'); // 서버의 실제 메타데이터가 우선
});

test('plain, fenced, malformed and nested legacy envelopes never expose emotion metadata', () => {
  for (const raw of ['{"text":"반가워","emotion":"happy"}', '```json\n{"text":"반가워","emotion":"happy"}\n```',
    '반가워\n{"text":"반가워","emotion":', '{"text":"{\\"text\\":\\"반가워\\",\\"emotion\\":\\"happy\\"}","emotion":"happy"}']) {
    assert.doesNotMatch(parseMessage(message(raw)).text, /"emotion"/);
  }
});

test('ordinary assistant text and user JSON are preserved', () => {
  assert.equal(parseMessage(message('오늘 뭐 먹었어?')).text, '오늘 뭐 먹었어?');
  const raw = '{"text":"내가 보낸 예시","emotion":"happy"}';
  assert.equal(parseMessage(message(raw, 'user')).text, raw);
});

test('screenshot empty JSON tail is hidden on AI messages while emotion is preserved', () => {
  const text = '오늘은 감자랑 반숙 취향이 같다는 걸 알았네.';
  for (const tail of ['\n{"oops":""}', '\n{ "opps" : "" }', '\n{"oops":""}\n{"oops":""}']) {
    const result = parseMessage(message(text + tail));
    assert.equal(result.text, text);
    assert.equal(result.emotion, 'happy');
  }
  const wrapped = JSON.stringify({text: text + '\n{"oops":""}', emotion:'shy'});
  assert.equal(parseMessage(message(wrapped)).text,text);
});

test('AI dialogue hides empty, malformed, inline and nested brace blocks', () => {
  for (const [raw, expected] of [
    ['반가워.\n{"?}', '반가워.'],
    ['반가워.\n{}', '반가워.'],
    ['반가워.\n{"missing":', '반가워.'],
    ['반가워. {"meta":{"value":"}"}}다음에 보자.', '반가워. 다음에 보자.'],
    ['{"oops":""}\n그건 예시야.', '그건 예시야.'],
    ['{"another":""}', '답변을 표시하지 못했어요. 다시 대화해 주세요.'],
  ]) {
    assert.equal(parseMessage(message(raw)).text, expected);
  }
});

test('ordinary parentheses, English words and user messages are preserved', () => {
  for (const text of ['내가 잘못 봤네. ("oops!")', '주말(토요일)에 보자.']) {
    assert.equal(parseMessage(message(text)).text,text);
  }
  const text='오늘은 반숙이 좋아.\n{"oops":""}';
  assert.equal(parseMessage(message(text,'user')).text,text);
  assert.equal(parseMessage(message('{"oops":""}')).text,'답변을 표시하지 못했어요. 다시 대화해 주세요.');
});
