const assert = require('node:assert/strict');
const test = require('node:test');
const { createServices, response } = require('./helpers/loadServices.cjs');

// 그룹별 공식 채널 화면 연결 (그룹 코드 → 채널 화면)
test('only groups with an in-app channel screen get the channel; an older server without groupCode keeps peach girls', () => {
  const { groupChannelScreen, isGroupMember } = createServices().load('src/content/groupChannels.ts');
  assert.equal(groupChannelScreen({ groupCode: 'peachgirls' }), 'PeachGirls');
  assert.equal(groupChannelScreen({ groupCode: 'other-ip' }), null);
  assert.equal(groupChannelScreen({ groupCode: 'toString' }), null); // 객체 기본 속성 이름도 그룹으로 보지 않는다
  assert.equal(groupChannelScreen({ groupCode: undefined }), 'PeachGirls');
  assert.equal(isGroupMember({ groupCode: 'peachgirls' }, 'peachgirls'), true);
  assert.equal(isGroupMember({ groupCode: 'other-ip' }, 'peachgirls'), false);
  assert.equal(isGroupMember({ groupCode: undefined }, 'peachgirls'), true);
});

test('character responses keep groupCode, and an empty or missing value is read as unknown', async () => {
  const base = { name: '루미', englishName: 'LUMI', shortBio: '', bio: '', themeColor: '#127ACD' };
  const h = createServices(async () => response([
    { ...base, id: '1', groupCode: 'peachgirls' },
    { ...base, id: '2', groupCode: '' },
    { ...base, id: '3' },
  ]));
  const characters = await h.load('src/services/characterService.ts').characterService.getCharacters();
  assert.deepEqual(characters.map(({ groupCode }) => groupCode), ['peachgirls', undefined, undefined]);
});
