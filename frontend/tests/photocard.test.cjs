const assert = require('node:assert/strict');
const test = require('node:test');
const { createServices, response } = require('./helpers/loadServices.cjs');

// 포토카드: 사진첩 조회, 메시지 전송 응답의 획득 카드, 캐릭터별 묶기 (S15P31C109-382)

const card = (id, characterId = '42', gradeCode = 'RARE', gradeName = '희귀') => ({
  id, characterId, gradeCode, gradeName,
  imageUrl: `https://api.example.test/api/images/photocards/${characterId}/${id}.png`,
  acquiredAt: '2026-11-13T11:40:00+09:00',
});
const message = (id, sender = 'ai') => ({ id, characterId: '42', sender, text: '안녕',
  createdAt: '2026-11-03T10:00:00+09:00', status: 'sent', voiceState: 'none', emotion: sender === 'ai' ? 'happy' : null });

test('album request returns owned cards in server order', async () => {
  const calls = [];
  const h = createServices(async (url, options) => {
    calls.push({ url, options });
    return response([card('12'), card('7', '43', 'COMMON', '일반')]);
  });
  const cards = await h.load('src/services/photocardService.ts').photocardService.getMyPhotocards();
  assert.ok(calls[0].url.endsWith('/photocards/me'));
  assert.deepEqual(cards.map(({ id }) => id), ['12', '7']);
  assert.equal(cards[0].gradeName, '희귀');
  assert.equal(cards[1].characterId, '43');
  assert.ok(cards[0].imageUrl.includes('/images/photocards/42/'));
});

test('album request accepts an empty album and rejects malformed responses', async () => {
  let body = [];
  const h = createServices(async () => response(body));
  const service = h.load('src/services/photocardService.ts').photocardService;
  assert.deepEqual(await service.getMyPhotocards(), []);
  const invalid = error => error.code === 'INVALID_RESPONSE';
  body = { items: [] };
  await assert.rejects(service.getMyPhotocards(), invalid);
  body = [{ ...card('12'), imageUrl: 'photocards/42/12.png' }]; // 주소가 아니라 키
  await assert.rejects(service.getMyPhotocards(), invalid);
  body = [{ ...card('12'), gradeName: '' }];
  await assert.rejects(service.getMyPhotocards(), invalid);
});

test('send response carries the acquired photocard, and a broken card never fails the message', async () => {
  let acquired;
  const h = createServices(async () => response({ clientMessageId: 'client-17', userMessage: message('100', 'user'),
    aiMessage: message('101'), remainingQuota: 3, ...(acquired === undefined ? {} : { acquiredPhotocard: acquired }) }));
  const chat = h.load('src/services/chatService.ts').chatService;
  const send = () => chat.sendMessage({ characterId: '42', text: '안녕', clientMessageId: 'client-17' });

  acquired = card('12');
  const result = await send();
  assert.equal(result.acquiredPhotocard.id, '12');
  assert.equal(result.acquiredPhotocard.gradeCode, 'RARE');

  // 대부분의 답변: 카드 없음
  acquired = null;
  assert.equal((await send()).acquiredPhotocard, null);
  acquired = undefined; // 포토카드 이전 서버
  assert.equal((await send()).acquiredPhotocard, null);

  // 카드 모양이 이상해도 답변은 그대로 받는다 (알림만 생략)
  acquired = { id: '12' };
  const broken = await send();
  assert.equal(broken.acquiredPhotocard, null);
  assert.equal(broken.aiMessage.id, '101');
});

test('cards are grouped by character in character-list order, unknown characters last', async () => {
  const h = createServices(async () => response([]));
  const { groupPhotocards, photocardGradeColor } = h.load('src/utils/photocardAlbum.ts');
  const characters = [{ id: '1', name: '아야' }, { id: '2', name: '코미' }, { id: '3', name: '니아' }];
  const cards = [
    { ...card('30', '3'), id: '30' }, { ...card('10', '1'), id: '10' }, { ...card('99', '9'), id: '99' },
    { ...card('11', '1'), id: '11' },
  ];
  const groups = groupPhotocards(cards, characters);
  assert.deepEqual(groups.map(({ characterName }) => characterName), ['아야', '니아', '포토카드']);
  // 묶음 안에서는 받은 순서(최근에 얻은 순서)를 지킨다
  assert.deepEqual(groups[0].cards.map(({ id }) => id), ['10', '11']);
  assert.deepEqual(groupPhotocards([], characters), []);

  // 모르는 등급은 일반 색
  assert.equal(photocardGradeColor('MYTHIC'), photocardGradeColor('COMMON'));
  assert.notEqual(photocardGradeColor('LEGENDARY'), photocardGradeColor('RARE'));
});
