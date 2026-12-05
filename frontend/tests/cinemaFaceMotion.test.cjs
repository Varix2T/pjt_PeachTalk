const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const ts = require('typescript');
const root = path.join(__dirname,'..');
const mod = {exports:{}};
const code=ts.transpileModule(fs.readFileSync(path.join(root,'src/assets/cinemaFaceMotion.ts'),'utf8'),{compilerOptions:{module:ts.ModuleKind.CommonJS}}).outputText;
new Function('require','module','exports',code)(file=>path.resolve(root,'src/assets',file),mod,mod.exports);
const {getCinemaFaceMotion}=mod.exports;
test('all three face presets have aligned assets and four intermediate blink stages',()=>{
  const bases=new Set();
  for(const id of ['ayaa','komi','niah']){
    const preset=getCinemaFaceMotion(id);bases.add(preset.base);assert.equal(preset.blink.length,4);
    const files=new Set([preset.base,...(preset.silhouette?[preset.silhouette]:[]),...(preset.shyMouthImage?[preset.shyMouthImage]:[]),...(preset.shyFace?[preset.shyFace]:[]),...(preset.openEyes?[preset.openEyes]:[]),preset.surprise,...preset.blink,...Object.values(preset.mouths),...Object.values(preset.brows)]);
    for(const file of files){const png=fs.readFileSync(file);assert.equal(png.subarray(1,4).toString(),'PNG');assert.equal(png.readUInt32BE(16),1024);assert.equal(png.readUInt32BE(20),1536)}
    for(const region of Object.values(preset.regions)) for(const [cx,cy,rx,ry] of region){assert.ok(rx>0&&ry>0&&cx-rx>=0&&cx+rx<=1024&&cy-ry>=0&&cy+ry<=1536)}
    assert.equal(preset.brows.neutral,preset.openEyes??preset.base);
    if(id==='niah'){assert.notEqual(preset.cleanBase,true);assert.ok(preset.base.endsWith('nia-cinema-face-clean-v5-neutral.png'));for(const file of files)assert.ok(!/nia-(pink-v6|parts-v3)/.test(file),'Nia must retain the restored pre-rebuild artwork');}
    if(id==='ayaa'){assert.ok(preset.base.includes('face-polish-v3'));for(const file of files)assert.ok(!file.includes('aya-cinema-face-clean'), 'Aya must never use the old sharp face');}
  }
  assert.equal(bases.size,3);
});
test('unknown IP characters never inherit a PeachGirls facial motion preset',()=>{
  for(const id of ['new-ip','__proto__','constructor','aya','nia'])assert.equal(getCinemaFaceMotion(id),undefined);
});
