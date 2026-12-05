import http from 'k6/http';
import { check, fail, sleep } from 'k6';
import { Trend, Rate } from 'k6/metrics';

const base = 'http://api:8080/api'; // Deliberately fixed to isolated Compose service.
const loginTime = new Trend('smoke_login_ms', true);
const listTime = new Trend('smoke_list_ms', true);
const historyTime = new Trend('smoke_history_ms', true);
const failures = new Rate('smoke_request_failed');
export const options = {
  scenarios: { smoke: { executor: 'per-vu-iterations', vus: 1, iterations: 5, maxDuration: '2m' } },
  thresholds: { checks: ['rate==1'], smoke_request_failed: ['rate==0'], iterations: ['count==5'] },
  summaryTrendStats: ['avg', 'min', 'med', 'max', 'p(95)', 'p(99)'],
  setupTimeout: '2m',
};
function assert(ok, label) {
  if (!check(ok, { [label]: v => v })) fail(label);
}
function params(token, phase, name) {
  return { headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: 'Bearer ' + token } : {}) },
    tags: { phase, name }, timeout: '10s', redirects: 0 };
}
function request(method, path, body, token, phase, name, metric) {
  const r = http.request(method, base + path, body === null ? null : JSON.stringify(body), params(token, phase, name));
  if (metric) { metric.add(r.timings.duration); failures.add(r.status !== 200); }
  assert(r.status === 200, phase + ': ' + name + ' HTTP 200');
  return r.json();
}
export function setup() {
  // Readiness probe before creating data; no real external credentials enter this container.
  let ready = false;
  for (let i = 0; i < 45; i++) {
    const r = http.get(base + '/health', { tags: { phase: 'readiness' }, timeout: '2s' });
    if (r.status === 200) { ready = true; break; }
    sleep(1);
  }
  assert(ready, 'API ready');
  const stamp = String(Date.now());
  const email = 'smoke427-' + stamp + '@example.invalid';
  const password = 'LocalSmoke427Pass';
  const signup = { email, password, nickname: 'smoke' + stamp.slice(-6), birthday: '2000-01-01',
    agreements: ['TERMS_OF_SERVICE', 'PRIVACY_POLICY'].map(termsType => ({ termsType, version: 'smoke-427', agreed: true })) };
  const sr = http.post(base + '/auth/signup', { request: http.file(JSON.stringify(signup), 'request.json', 'application/json') },
    { tags: { phase: 'seed', name: 'signup' }, timeout: '10s' });
  assert(sr.status === 200, 'seed signup HTTP 200');
  const login = request('POST', '/auth/login', { email, password }, null, 'seed', 'login');
  const token = login.tokens.accessToken;
  assert(!!token, 'seed access token');
  const chars = request('GET', '/characters', null, token, 'seed', 'characters');
  assert(Array.isArray(chars) && chars.length > 0, 'available character from API');
  const characterId = String(chars[0].id);
  const room = request('POST', '/chats/' + characterId, null, token, 'seed', 'open');
  const expected = {};
  if (room.lastMessage) expected[room.lastMessage.id] = room.lastMessage;
  for (let i = 0; i < 6; i++) {
    const sent = request('POST', '/chats/' + characterId + '/messages',
      { text: 'Isolated smoke fixture message ' + i, clientMessageId: 'smoke427-' + stamp + '-' + i },
      token, 'seed', 'send-fake');
    assert(!!sent.userMessage && !!sent.aiMessage, 'seed user and fake AI messages');
    expected[sent.userMessage.id] = sent.userMessage;
    expected[sent.aiMessage.id] = sent.aiMessage;
  }
  console.log('Fixture: 1 account, 1 character selected from API, 1 room, ' + Object.keys(expected).length + ' messages; 6 fake AI replies.');
  return { email, password, characterId, expected, memberId: login.member.memberId };
}
export default function(data) {
  const login = request('POST', '/auth/login', { email: data.email, password: data.password },
    null, 'smoke', 'login', loginTime);
  assert(login.member.memberId === data.memberId && !!login.tokens.accessToken, 'login identity and token');
  const token = login.tokens.accessToken;
  sleep(0.2);
  const rooms = request('GET', '/chats', null, token, 'smoke', 'list', listTime);
  assert(rooms.length === 1 && String(rooms[0].characterId) === data.characterId, 'list matches fixture room');
  const seen = {};
  let cursor = null;
  let previousMin = Infinity;
  let pages = 0;
  do {
    sleep(0.2);
    const page = request('GET', '/chats/' + data.characterId + '/messages?limit=5' +
      (cursor ? '&cursor=' + encodeURIComponent(cursor) : ''), null, token,
      'smoke', 'history', historyTime);
    assert(Array.isArray(page.items) && page.items.length > 0 && page.items.length <= 5, 'page size 1..5');
    let lastId = -1;
    for (const item of page.items) {
      const expected = data.expected[item.id];
      assert(!seen[item.id] && !!expected, 'no duplicate or unexpected message');
      assert(item.text === expected.text && item.sender === expected.sender &&
        String(item.characterId) === data.characterId, 'message content and owner match');
      assert(Number(item.id) > lastId && Number(item.id) < previousMin, 'ascending page and older cursor boundary');
      seen[item.id] = true;
      lastId = Number(item.id);
    }
    previousMin = Number(page.items[0].id);
    cursor = page.nextCursor;
    pages++;
    assert(pages <= 10, 'pagination terminates');
  } while (cursor);
  assert(Object.keys(seen).length === Object.keys(data.expected).length, 'no missing messages');
  sleep(0.2);
}
export function handleSummary(data) {
  return { '/results/summary.json': JSON.stringify(data, null, 2) };
}
