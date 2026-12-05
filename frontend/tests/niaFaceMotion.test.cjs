const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const ts = require('typescript');
const mod = { exports: {} };
const code = ts.transpileModule(fs.readFileSync(path.join(__dirname, '../src/assets/niaFaceMotion.ts'), 'utf8'), {
  compilerOptions: { module: ts.ModuleKind.CommonJS },
}).outputText;
new Function('module', 'exports', code)(mod, mod.exports);
const { niaBlinkFrame, niaFaceMood, NIA_MOUTH_BY_MOOD, NIA_BROWS_BY_MOOD } = mod.exports;
test('blink closes progressively, holds, reopens and returns to open', () => {
  const duration = 1000;
  assert.deepEqual([0, 100, 200, 300, 700, 800, 950, 1000].map(ms => niaBlinkFrame(ms, duration)), [1, 2, 3, 4, 3, 2, 1, 0]);
  for (const time of [-1, NaN, Infinity]) assert.equal(niaBlinkFrame(time), 0);
  for (const duration of [0, -1, NaN, Infinity]) assert.equal(niaBlinkFrame(0, duration), 0);
});
test('five moods stay in range; surprise keeps neutral brows and uses a small oh mouth', () => {
  assert.deepEqual([0,1,2,3,4].map(niaFaceMood), ['neutral','happy','shy','worried','surprised']);
  assert.equal(niaFaceMood(NaN), 'neutral');
  assert.equal(niaFaceMood(-1), 'neutral');
  assert.equal(niaFaceMood(10), 'surprised');
  assert.deepEqual([...new Set(Object.values(NIA_MOUTH_BY_MOOD))].sort(), ['calm','oh','sad','smile']);
  assert.equal(NIA_BROWS_BY_MOOD.surprised, 'neutral');
  assert.equal(NIA_MOUTH_BY_MOOD.surprised, 'oh');
});
