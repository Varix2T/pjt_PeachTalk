const assert = require('node:assert/strict');
const test = require('node:test');
const fs = require('node:fs');
const path = require('node:path');
const ts = require('typescript');
const root = path.join(__dirname, '..');
function compile(file, requireModule) {
  const module = {exports: {}};
  const code = ts.transpileModule(fs.readFileSync(path.join(root, file), 'utf8'), {
    compilerOptions: {module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.React, esModuleInterop: true},
  }).outputText;
  new Function('require','module','exports',code)(requireModule,module,module.exports);
  return module.exports;
}
function loader(prefetch) {
  return compile('src/assets/cinemaImageLoading.ts', () => ({Image: {
    resolveAssetSource: source => ({uri: typeof source === 'number' ? `https://example.invalid/${source}.png` : source}), prefetch,
  }})).prefetchRemoteFaceImages;
}
test('APK drawable, file and asset sources never enter remote prefetch', async () => {
  const calls = [];
  await loader(uri => {calls.push(uri); return Promise.resolve(true);})([
    'assets_cinema_aya_base', 'file:///app/face.png', 'asset:/face.png', undefined,
    'https://example.invalid/face.png', 'https://example.invalid/face.png',
  ]);
  assert.deepEqual(calls, ['https://example.invalid/face.png']);
});
test('remote cache failure is optional and does not reject asset preparation', async () => {
  await assert.doesNotReject(loader(() => Promise.reject(new Error('offline')))(['https://example.invalid/face.png']));
  await assert.doesNotReject(loader(() => {throw new Error('native failure');})(['http://example.invalid/face.png']));
});
test('all five facial expressions and blinking remain enabled after failed cache warming', async () => {
  for (const expression of [0,1,2,3,4]) {
    const state = []; let cursor = 0; const effects = [];
    const React = {createElement: (type,props,...children) => ({type,props:props||{},children}),
      memo: fn => fn, useId: () => 'face',
      useState: initial => {const i=cursor++; if (!(i in state)) state[i]=initial;
        return [state[i],value => {state[i]=value;}];}, useEffect: fn => effects.push(fn)};
    const preset = {base:1,surprise:2,blink:[3,4,5,6],mouths:{calm:1,smile:2,sad:3,oh:4},
      brows:{neutral:1,shy:2,worried:3},regions:{eyes:[],mouth:[],brows:[]}};
    let warmCalls = 0;
    const warm = loader(() => {warmCalls++; return Promise.reject(new Error('offline'));});
    const mood = ['neutral','happy','shy','worried','surprised'][expression];
    const {SpriteFacePortrait} = compile('src/components/chat/SpriteFacePortrait.tsx', name => {
      if(name==='react') return React;
      if(name==='react-native') return {View:'View',Image:'Image',StyleSheet:{create:x=>x,absoluteFill:{}}};
      if(name.includes('cinemaImageLoading')) return {prefetchRemoteFaceImages:warm};
      if(name.includes('cinemaFaceMotion')) return {getCinemaFaceMotion:()=>preset};
      if(name.includes('niaFaceMotion')) return {niaFaceMood:()=>mood,
        NIA_BROWS_BY_MOOD:{neutral:'neutral',happy:'neutral',shy:'shy',worried:'worried',surprised:'neutral'},
        NIA_MOUTH_BY_MOOD:{neutral:'calm',happy:'smile',shy:'smile',worried:'sad',surprised:'oh'}};
      return {};
    });
    const component=SpriteFacePortrait({characterId:'ayaa',expression,motionEnabled:true});
    const render=()=>{cursor=0;return component.type(component.props);};
    let tree=render(); tree.children[0].props.onLoad(); effects[0]();
    await new Promise(resolve=>setImmediate(resolve)); tree=render();
    assert.ok(warmCalls > 0, 'the component must exercise rejected network prefetch');
    const layers=tree.children.find(x=>x?.props?.pointerEvents==='none');
    assert.equal(layers.props.style[1].opacity,1);
    assert.equal(layers.children.find(x=>x?.type?.name==='BlinkingEyes').props.motionEnabled,true);
  }
});
