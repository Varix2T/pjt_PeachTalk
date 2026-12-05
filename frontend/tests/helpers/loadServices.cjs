const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const ts = require('typescript');

// 실제 fetch 대신 주어진 모의 전송만 사용한다. 각 harness의 모듈·세션 상태는 격리한다.
// modules: 테스트가 직접 넣는 모듈 대역 (예: expo-notifications). 이름이 같으면 아래 기본 대역보다 먼저 쓴다
function createServices(fetcher = () => assert.fail('Unexpected network request'), platform = 'web', modules = {}) {
  const cache = new Map();
  // 기기 암호화 저장소(expo-secure-store) 대역. harness마다 비어 있는 상태로 시작한다.
  const asyncStorage = new Map();
  const asyncStorageModule = {
    getItem: async key => asyncStorage.get(key) ?? null,
    setItem: async (key, value) => { asyncStorage.set(key, value); },
    removeItem: async key => { asyncStorage.delete(key); },
  };
  const secureStore = new Map();
  const secureStoreModule = {
    getItemAsync: async (key) => secureStore.get(key) ?? null,
    setItemAsync: async (key, value) => { secureStore.set(key, value); },
    deleteItemAsync: async (key) => { secureStore.delete(key); },
  };
  const root = path.resolve(__dirname, '../..');
  function load(relative) {
    const file = path.resolve(root, relative);
    if (cache.has(file)) return cache.get(file).exports;
    const module = { exports: {} };
    cache.set(file, module);
    const source = fs.readFileSync(file, 'utf8');
    const js = ts.transpileModule(source, { compilerOptions: {
      module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.React, esModuleInterop: true,
    } }).outputText;
    new Function('require', 'module', 'exports', 'fetch', js)((name) => {
      if (name in modules) return modules[name];
      if (name === 'react-native') return { Platform: { OS: platform } };
      if (name === 'expo-file-system') return {};
      if (name === 'expo-secure-store') return secureStoreModule;
      if (name === '@react-native-async-storage/async-storage') return asyncStorageModule;
      if (!name.startsWith('.')) throw new Error(`Unexpected import ${name}`);
      const target = path.resolve(path.dirname(file), name);
      return load(path.relative(root, fs.existsSync(target + '.ts') ? target + '.ts' : target + '.tsx'));
    }, module, module.exports, (...args) => fetcher(...args));
    return module.exports;
  }
  const config = load('src/services/apiConfig.ts');
  config.API_CONFIG.baseUrl = 'https://api.example.test/api';
  config.API_CONFIG.timeoutMs = 100;
  config.setSessionTokens({ accessToken: 'test-access', refreshToken: 'test-refresh' });
  return { load, config, secureStore, setFetch: (next) => { fetcher = next; } };
}
const response = (data, status = 200) => new Response(status === 204 ? null : JSON.stringify(data), {
  status, headers: { 'Content-Type': 'application/json' },
});
module.exports = { createServices, response };
