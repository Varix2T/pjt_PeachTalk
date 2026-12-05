import type {
  ChatMessage, ChatMessageEvent, ChatSession, MessageContext, MessagePage, SendMessagePayload, SendMessageResult, VoiceAudioSource,
  VoiceAudioState,
} from '../types/chat';
import { ApiError, apiRequest, requestUrl } from './apiClient';
import { getAccessToken } from './apiConfig';
import { cursor, id, imageUrl, invalidResponse, record, string } from './apiValidation';
import { assistantText } from '../utils/assistantText';
import type { Photocard } from '../types/photocard';
import { parsePhotocard } from './photocardService';

const roomPath = (characterId: string) => `/chats/${id(characterId)}`;

// 메시지 전송 응답의 acquiredPhotocard (S15P31C109-380·382). 없거나 null이면 얻지 못한 것
// 카드 모양이 이상해도 대화는 정상으로 처리한다 (알림만 생략. 카드는 사진첩에서 볼 수 있다)
function parseAcquiredPhotocard(value: unknown): Photocard | null {
  if (value == null) return null;
  try {
    return parsePhotocard(value);
  } catch {
    return null;
  }
}

// 답변 음성 상태 (S15P31C109-328). 서버 VOICE-2와 같은 네 값이다. 사용자 메시지는 항상 none
const VOICE_STATES: readonly VoiceAudioState[] = ['none', 'generating', 'ready', 'failed'];

// 캐릭터 이벤트 공지 (S15P31C109-418·419). 없거나 null이면 일반 메시지 (이 필드가 없는 예전 서버도 같다)
// 공지 자체는 있는데 링크 모양만 이상하면 링크만 빼고 공지로 보여 준다 (대화 화면이 깨지지 않게)
// 링크는 https://만 연다 (서버도 https만 저장한다)
function parseEvent(value: unknown, sender: unknown): ChatMessageEvent | null {
  if (value == null || sender !== 'ai') return null;
  const data = record(value);
  const link = data.link;
  if (link == null || typeof link !== 'object') return { link: null };
  const { url, label } = link as Record<string, unknown>;
  if (typeof url !== 'string' || !url.startsWith('https://') || url.length <= 'https://'.length
    || typeof label !== 'string' || label.trim() === '') return { link: null };
  return { link: { url, label } };
}

export function parseMessage(value: unknown): ChatMessage {
  const data = record(value);
  if (!['user', 'ai'].includes(string(data.sender)) || data.status !== 'sent') return invalidResponse();
  const voiceState = data.voiceState as VoiceAudioState;
  if (!VOICE_STATES.includes(voiceState) || (data.sender === 'user' && voiceState !== 'none')) return invalidResponse();
  const emotion = data.emotion;
  const event = parseEvent(data.event, data.sender);
  // 공지는 관리자가 쓴 문구 그대로 보여 준다. 답변용 정리(assistantText)는 {…}를 지우므로 공지에는 쓰지 않는다
  const display = data.sender === 'ai' && !event ? assistantText(string(data.text)) : { text: string(data.text) };
  if (emotion != null && !['neutral', 'happy', 'shy', 'worried', 'surprised'].includes(string(emotion))) return invalidResponse();
  return {
    id: id(data.id), characterId: id(data.characterId), sender: data.sender as ChatMessage['sender'],
    text: display.text, createdAt: string(data.createdAt), status: 'sent', voiceState,
    emotion: emotion as ChatMessage['emotion'], event,
  };
}

function parsePage(value: unknown, characterId?: string): MessagePage {
  const data = record(value);
  if (!Array.isArray(data.items)) return invalidResponse();
  const items = data.items.map(parseMessage);
  if (characterId && items.some((message) => message.characterId !== characterId)) return invalidResponse();
  return { items, nextCursor: cursor(data.nextCursor) };
}

// 대화 목록 한 줄과 대화방 열기 응답 (S15P31C109-404·405)
// 캐릭터 이름·사진·숨김 여부는 숨김 기능이 들어간 서버만 보낸다. 없으면 이름·사진 null, 숨김 false로 본다
function parseSession(value: unknown): ChatSession {
  const data = record(value);
  if (typeof data.unreadCount !== 'number' || !Number.isSafeInteger(data.unreadCount) || data.unreadCount < 0) return invalidResponse();
  if (data.characterHidden != null && typeof data.characterHidden !== 'boolean') return invalidResponse();
  return {
    characterId: id(data.characterId),
    characterName: data.characterName == null ? null : string(data.characterName),
    characterProfileImageUrl: imageUrl(data.characterProfileImageUrl),
    characterHidden: data.characterHidden === true,
    lastMessage: data.lastMessage == null ? undefined : parseMessage(data.lastMessage),
    unreadCount: data.unreadCount,
    updatedAt: string(data.updatedAt),
  };
}

// 답변 음성 상태 응답 (VOICE-1·2, S15P31C109-315·328). retryAfterMs는 generating일 때만 온다
export interface VoiceStatus { state: VoiceAudioState; retryAfterMs: number | null }

const voicePath = (characterId: string, messageId: string) => roomPath(characterId) + `/messages/${id(messageId)}/voice`;

function parseVoice(value: unknown, messageId: string): VoiceStatus {
  const data = record(value);
  const state = data.voiceState as VoiceAudioState;
  if (id(data.messageId) !== messageId || !VOICE_STATES.includes(state)) return invalidResponse();
  const retry = data.retryAfterMs;
  if (state === 'generating' && !(typeof retry === 'number' && Number.isSafeInteger(retry) && retry > 0)) return invalidResponse();
  return { state, retryAfterMs: state === 'generating' ? retry as number : null };
}

export interface HistoryQuery { cursor?: string; after?: string; limit?: number; signal?: AbortSignal }

function queryString(options: HistoryQuery & { q?: string }) {
  if (options.cursor !== undefined && options.after !== undefined) throw new ApiError('INVALID_REQUEST', '이전·이후 대화는 따로 조회해주세요.');
  if (options.limit !== undefined && (!Number.isInteger(options.limit) || options.limit < 1 || options.limit > 50)) {
    throw new ApiError('INVALID_REQUEST', '조회 개수는 1~50개여야 합니다.');
  }
  const entries: string[] = [];
  if (options.q !== undefined) entries.push(`q=${encodeURIComponent(options.q)}`);
  if (options.cursor !== undefined) entries.push(`cursor=${id(options.cursor)}`);
  if (options.after !== undefined) entries.push(`after=${id(options.after)}`);
  if (options.limit !== undefined) entries.push(`limit=${options.limit}`);
  return entries.length ? '?' + entries.join('&') : '';
}

export const chatApi = {
  async getChats(): Promise<ChatSession[]> {
    const data = await apiRequest<unknown>('/chats');
    return Array.isArray(data) ? data.map(parseSession) : invalidResponse();
  },
  async openChat(characterId: string): Promise<ChatSession> {
    return parseSession(await apiRequest(roomPath(characterId), { method: 'POST' }));
  },
  async getMessagePage(characterId: string, options: HistoryQuery = {}): Promise<MessagePage> {
    return parsePage(await apiRequest(roomPath(characterId) + '/messages' + queryString(options), { signal: options.signal }), characterId);
  },
  async searchMessages(characterId: string, q: string, options: Omit<HistoryQuery, 'after'> = {}): Promise<MessagePage> {
    if (!q.trim()) throw new ApiError('INVALID_REQUEST', '검색어를 입력해주세요.');
    // 서버의 최신순 결과를 그대로 유지한다.
    return parsePage(await apiRequest(roomPath(characterId) + '/messages/search' + queryString({ ...options, q: q.trim() }), { signal: options.signal }), characterId);
  },
  async getMessageContext(characterId: string, messageId: string, limit?: number, signal?: AbortSignal): Promise<MessageContext> {
    const data = record(await apiRequest(roomPath(characterId) + `/messages/${id(messageId)}/context` + queryString({ limit }), { signal }));
    const page = parsePage(data, characterId);
    if (!page.items.some((message) => message.id === messageId)) return invalidResponse();
    return { ...page, previousCursor: cursor(data.previousCursor) };
  },
  async markRead(characterId: string, messageId: string): Promise<number> {
    const data = record(await apiRequest(roomPath(characterId) + '/read', { method: 'PATCH', json: { lastReadMessageId: id(messageId) } }));
    return typeof data.unreadCount === 'number' && Number.isSafeInteger(data.unreadCount) && data.unreadCount >= 0
      ? data.unreadCount : invalidResponse();
  },
  async sendMessageResult(payload: SendMessagePayload): Promise<SendMessageResult> {
    if (!payload.text.trim() || payload.text.length > 500 || !payload.clientMessageId || payload.clientMessageId.length > 100) {
      throw new ApiError('INVALID_REQUEST', '메시지와 메시지 ID를 확인해주세요. 메시지는 500자까지 보낼 수 있습니다.');
    }
    const data = record(await apiRequest(roomPath(payload.characterId) + '/messages', {
      method: 'POST', json: { text: payload.text, clientMessageId: payload.clientMessageId }, timeoutMs: 45000,
    }));
    // remainingQuota: 오늘 남은 대화 횟수 (S15P31C109-292). 없으면 null로 두고 화면은 기존 값을 유지한다
    const quota = data.remainingQuota;
    if (quota !== undefined && quota !== null && !(typeof quota === 'number' && Number.isSafeInteger(quota) && quota >= 0)) return invalidResponse();
    const result = { clientMessageId: string(data.clientMessageId), userMessage: parseMessage(data.userMessage), aiMessage: parseMessage(data.aiMessage),
      remainingQuota: typeof quota === 'number' ? quota : null,
      acquiredPhotocard: parseAcquiredPhotocard(data.acquiredPhotocard) };
    if (result.clientMessageId !== payload.clientMessageId || result.userMessage.sender !== 'user' || result.aiMessage.sender !== 'ai'
      || result.userMessage.characterId !== payload.characterId || result.aiMessage.characterId !== payload.characterId) return invalidResponse();
    return result;
  },
  // VOICE-1 음성 요청. 이미 만든 음성이면 ready(200), 합성을 시작했거나 합성 중이면 generating(202)
  // 처음 요청할 때만 오늘 음성 한도를 1회 쓴다. 오류: 400 VOICE_NOT_SUPPORTED, 403 VOICE_PLAN_REQUIRED,
  // 404 NOT_FOUND, 429 USAGE_LIMIT_EXCEEDED, 503 SERVICE_UNAVAILABLE (ApiError.code로 그대로 전달)
  async requestVoice(characterId: string, messageId: string, signal?: AbortSignal): Promise<VoiceStatus> {
    return parseVoice(await apiRequest(voicePath(characterId, messageId), { method: 'POST', signal }), messageId);
  },
  // VOICE-2 음성 상태만 조회 (합성을 시작하지 않는다. 반복 확인용)
  async getVoice(characterId: string, messageId: string, signal?: AbortSignal): Promise<VoiceStatus> {
    return parseVoice(await apiRequest(voicePath(characterId, messageId), { signal }), messageId);
  },
  // VOICE-3 음성 파일(audio/wav) 재생 소스. 재생기(expo-audio)가 직접 받으므로 지금 Access Token을 헤더로 붙인다
  // 토큰은 30분이면 만료되므로 재생 직전에 만든다 (ready를 받은 직후. 그 요청이 토큰을 확인·재발급한다)
  voiceAudioSource(characterId: string, messageId: string): VoiceAudioSource {
    const uri = requestUrl(voicePath(characterId, messageId) + '/audio');
    const token = getAccessToken();
    return token ? { uri, headers: { Authorization: `Bearer ${token}` } } : { uri };
  },
};
