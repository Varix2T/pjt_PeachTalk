import type { ChatMessage, SendMessagePayload, SendMessageResult, VoiceAudioSource } from '../types/chat';
import { ApiError, unsupported } from './apiClient';
import { getSessionVersion, subscribeSession } from './apiConfig';
import { chatApi } from './chatApi';

const pending = new Map<string, { version: number; payload: SendMessagePayload }>();
subscribeSession(() => pending.clear());
const key = (characterId: string, clientMessageId: string) => characterId + ':' + clientMessageId;

// 음성 합성을 기다리는 시간 상한. 서버는 3분 넘게 멈춘 합성을 failed로 바꾸므로 그보다 조금 길게 기다린다
const VOICE_WAIT_LIMIT_MS = 200_000;
// 서버가 준 retryAfterMs(기본 1500)를 쓰되 너무 짧거나 길지 않게 맞춘다
const clampRetry = (ms: number) => Math.min(Math.max(ms, 500), 10_000);

// ms만큼 기다린다. 화면이 요청을 취소하거나(signal) 로그인 상태가 바뀌면 바로 멈춘다
function wait(ms: number, signal: AbortSignal | undefined, version: number): Promise<void> {
  return new Promise((resolve, reject) => {
    const stop = (error: ApiError) => { cleanup(); reject(error); };
    const onAbort = () => stop(new ApiError('REQUEST_CANCELLED', '요청이 취소되었습니다.'));
    const unsubscribe = subscribeSession(() => {
      if (getSessionVersion() !== version) stop(new ApiError('SESSION_CHANGED', '로그인 상태가 변경되었습니다.'));
    });
    const timer = setTimeout(() => { cleanup(); resolve(); }, ms);
    function cleanup() { clearTimeout(timer); unsubscribe(); signal?.removeEventListener('abort', onAbort); }
    if (signal?.aborted) return onAbort();
    signal?.addEventListener('abort', onAbort, { once: true });
  });
}

/**
 * 답변 음성을 요청하고 준비될 때까지 기다린다 (VOICE-1 → generating이면 retryAfterMs마다 VOICE-2, S15P31C109-328).
 * 결과는 ready 또는 failed. failed면 다시 부르면 서버가 재합성한다 (실패한 합성의 한도는 서버가 돌려준다).
 * 상한 시간 안에 끝나지 않으면 failed로 본다 (서버도 3분 뒤 failed로 바꾼다).
 * 서버 오류(403 VOICE_PLAN_REQUIRED·429 USAGE_LIMIT_EXCEEDED·400 VOICE_NOT_SUPPORTED·503 등)와
 * 취소(REQUEST_CANCELLED)·로그인 변경(SESSION_CHANGED)은 ApiError로 던진다.
 * 같은 답변을 동시에 여러 번 부르지 않도록 화면은 기다리는 동안 버튼을 막는다 (서버는 중복이어도 한 번만 합성·차감한다).
 */
async function waitForVoice(characterId: string, messageId: string, signal?: AbortSignal): Promise<'ready' | 'failed'> {
  const version = getSessionVersion();
  const deadline = Date.now() + VOICE_WAIT_LIMIT_MS;
  let status = await chatApi.requestVoice(characterId, messageId, signal);
  while (status.state === 'generating') {
    const delay = clampRetry(status.retryAfterMs ?? 1500);
    if (Date.now() + delay > deadline) return 'failed';
    await wait(delay, signal, version);
    status = await chatApi.getVoice(characterId, messageId, signal);
  }
  // VOICE-1·2는 요청 뒤에 none을 주지 않는다 (요청하면 행이 생긴다). 만약 오면 실패로 보고 다시 요청하게 한다
  return status.state === 'ready' ? 'ready' : 'failed';
}

async function sendMessage(payload: SendMessagePayload): Promise<SendMessageResult> {
  const requestKey = key(payload.characterId, payload.clientMessageId);
  const version = getSessionVersion();
  pending.set(requestKey, { version, payload: { ...payload } });
  try {
    const result = await chatApi.sendMessageResult(payload);
    if (getSessionVersion() !== version) throw new ApiError('SESSION_CHANGED', '로그인 상태가 변경되었습니다.');
    pending.delete(requestKey);
    return result;
  } catch (error) {
    if (error instanceof ApiError && ['MESSAGE_BLOCKED', 'AI_REPLY_BLOCKED', 'SESSION_CHANGED', 'CHARACTER_HIDDEN'].includes(error.code)) pending.delete(requestKey);
    throw error;
  }
}

export const chatService = {
  ...chatApi,
  async getMessages(characterId: string): Promise<ChatMessage[]> {
    return (await chatApi.getMessagePage(characterId)).items;
  },
  sendMessage,
  async retryMessage(characterId: string, clientMessageId: string): Promise<SendMessageResult> {
    const request = pending.get(key(characterId, clientMessageId));
    if (!request || request.version !== getSessionVersion()) {
      throw new ApiError('INVALID_REQUEST', '재전송할 메시지가 없습니다. 대화를 다시 불러와주세요.');
    }
    return sendMessage(request.payload);
  },
  // 음성 버튼: 준비될 때까지 기다린 결과. ready면 재생 소스(source)를 함께 준다 → expo-audio 재생기에 그대로 넘긴다
  // 다시 듣기도 이 함수를 부르면 된다 (이미 만든 음성은 서버가 바로 ready를 주고 한도를 쓰지 않는다)
  async requestAudioUrl(characterId: string, messageId: string, signal?: AbortSignal):
    Promise<{ state: 'ready'; source: VoiceAudioSource } | { state: 'failed' }> {
    const state = await waitForVoice(characterId, messageId, signal);
    return state === 'ready' ? { state, source: chatApi.voiceAudioSource(characterId, messageId) } : { state };
  },
  resetChat(_characterId: string): void {
    unsupported('대화 내역 초기화는 아직 제공되지 않습니다.');
  },
};
