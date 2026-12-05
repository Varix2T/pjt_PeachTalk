const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const ts = require('typescript');
const root = path.join(__dirname, '..');
const mod = { exports: {} };
const code = ts.transpileModule(fs.readFileSync(path.join(root, 'src/assets/cinemaCharacters.ts'), 'utf8'), {
  compilerOptions: { module: ts.ModuleKind.CommonJS },
}).outputText;
new Function('require', 'module', 'exports', code)((file) => path.resolve(root, 'src/assets', file), mod, mod.exports);
const { getCinemaPresentation, CINEMA_EXPRESSION_KEYS } = mod.exports;

test('each dev character resolves five distinct final transparent PNG assets', () => {
  const all = new Set();
  for (const id of ['ayaa', 'komi', 'niah']) {
    const preset = getCinemaPresentation(id);
    assert.deepEqual(Object.keys(preset.portraits), [...CINEMA_EXPRESSION_KEYS]);
    for (const file of Object.values(preset.portraits)) {
      const png = fs.readFileSync(file);
      assert.equal(png.subarray(1, 4).toString(), 'PNG');
      assert.equal(png.readUInt32BE(16), 1024);
      assert.equal(png.readUInt32BE(20), 1536);
      assert.equal(png[25], 6, 'RGBA PNG retains alpha');
      all.add(file);
    }
  }
  assert.equal(all.size, 15);
});

test('unknown external character IDs do not inherit another character sprite', () => {
  for (const id of ['new-external-ip', '__proto__', 'constructor', 'aya', 'nia']) {
    assert.equal(getCinemaPresentation(id), undefined);
  }
});


test('each character has a distinct existing sample room background', () => {
  const backgrounds = ['ayaa', 'komi', 'niah'].map(id => getCinemaPresentation(id).roomBackground);
  assert.equal(new Set(backgrounds).size, 3);
  for (const file of backgrounds) {
    assert.ok(file);
    assert.equal(fs.readFileSync(file).subarray(1, 4).toString(), 'PNG');
  }
});

function loadAssets(file, imports) {
  const assetModule = { exports: {} };
  const output = ts.transpileModule(fs.readFileSync(path.join(root, 'src/assets', file), 'utf8'), {
    compilerOptions: { module: ts.ModuleKind.CommonJS },
  }).outputText;
  new Function('require', 'module', 'exports', output)((name) => imports?.[name] ?? path.resolve(root, 'src/assets', name), assetModule, assetModule.exports);
  return assetModule.exports;
}
const gallery = loadAssets('characterGallery.ts', {
  './characterImages': loadAssets('characterImages.ts'),
  './cinemaCharacters': mod.exports,
}).getCharacterGallery;

test('profile gallery exposes representative, stage and cafe PNGs for each character', () => {
  const all = new Set();
  for (const id of ['ayaa', 'komi', 'niah']) {
    const photos = gallery(id);
    assert.deepEqual(photos.map(photo => photo.id), ['profile', 'stage', 'cafe']);
    assert.equal(new Set(photos.map(photo => photo.id)).size, photos.length);
    for (const photo of photos) {
      const png = fs.readFileSync(photo.source);
      assert.equal(png.subarray(1, 4).toString(), 'PNG');
      assert.ok(png.readUInt32BE(16) > 0 && png.readUInt32BE(20) > 0);
      assert.equal(path.dirname(photo.source), path.join(root, 'assets/characters/gallery', id));
      all.add(photo.source);
    }
  }
  assert.equal(all.size, 9);
});

test('unknown gallery IDs never borrow another character picture', () => {
  for (const id of ['new-external-ip', '__proto__', 'constructor', 'aya', 'nia']) {
    assert.deepEqual(gallery(id), []);
  }
});
