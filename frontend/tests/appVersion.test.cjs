const assert = require('node:assert/strict');
const test = require('node:test');
const { createServices } = require('./helpers/loadServices.cjs');

function version({ expoGo = false, application = null, configured = '1.0.0' } = {}) {
  const app = createServices(undefined, 'android', {
    expo: {
      isRunningInExpoGo: () => expoGo,
      requireOptionalNativeModule: name => {
        assert.equal(expoGo, false, 'Expo Go must use the project version');
        assert.equal(name, 'ExpoApplication');
        return application;
      },
    },
    '../../app.json': { expo: { version: configured } },
  });
  return app.load('src/utils/appVersion.ts').getAppVersion();
}

test('installed apps display the native build number as 1.build.0', () => {
  assert.equal(version({ application: { nativeApplicationVersion: '1.0.0', nativeBuildVersion: '9' } }), '1.9.0');
  assert.equal(version({ application: { nativeBuildVersion: '12' } }), '1.12.0');
});

test('Expo Go displays the project version without reading its host build', () => {
  assert.equal(version({ expoGo: true }), '1.0.0');
  assert.equal(version({ expoGo: true, configured: '2.3.4' }), '2.3.4');
});

test('missing or nonnumeric native build information falls back to the app or project version', () => {
  assert.equal(version({ application: { nativeApplicationVersion: '2.3.4' } }), '2.3.4');
  assert.equal(version(), '1.0.0');
  assert.equal(version({ application: { nativeApplicationVersion: '1.2.0', nativeBuildVersion: '1.2.3' } }), '1.2.0');
});
