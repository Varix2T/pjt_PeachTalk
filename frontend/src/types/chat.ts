import { CharacterId } from './character';
import type { Photocard } from './photocard';

export type MessageSender = 'user' | 'ai';

export type MessageDeliveryStatus = 'sending' | 'sent' | 'failed';

export type VoiceAudioState = 'none' | 'generating' | 'ready' | 'failed';

// 음성 재생 소스 (S15P31C109-328). expo-audio의 AudioSource 객체 형태 그대로 넘긴다
// 서버 음성 파일 API(VOICE-3)는 로그인이 필요해서 Authorization 헤더를 함께 보낸다
export interface VoiceAudioSource {
  uri: string;
  headers?: Record<string, string>;
}

export interface ChatMessage {
  id: string;                         // 고유 messageId (검색 및 이동 기준)
  characterId: CharacterId;           // 캐릭터 식별자 (ayaa | komi | niah)
  sender: MessageSender;              // 'ai' 또는 'user'
  text: string;                       // 메시지 본문
  emotion?: 'neutral' | 'happy' | 'shy' | 'worried' | 'surprised' | null;
  createdAt: string;                  // ISO 8601 타임스탬프
  status: MessageDeliveryStatus;       // 전송 상태
  voiceState: VoiceAudioState;        // 음성 준비/재생 가능 상태
  voiceUrl?: string | null;           // S3 mp3 URL (추후 연동)
  audioDurationSec?: number;          // 음성 길이 (초)
  event?: ChatMessageEvent | null;    // 관리자가 등록한 캐릭터 이벤트 공지면 채워진다 (S15P31C109-418·419). 일반 메시지는 null
}

// 캐릭터 이벤트 공지 (S15P31C109-419). 말풍선 위에 공지 표시를 붙이고 음성 버튼을 숨긴다
// link: 말풍선 아래 링크 버튼 (https://만). 관리자가 링크를 넣지 않았으면 null
export interface ChatMessageEvent {
  link: { url: string; label: string } | null;
}

export interface ChatSession {
  characterId: CharacterId;
  // 관리자가 숨긴 캐릭터는 캐릭터 목록(/characters)에서 빠지므로, 대화 목록이 이름·사진을 함께 준다 (S15P31C109-404·405)
  // 숨김 기능이 없는 서버는 세 값을 보내지 않는다 → 이름·사진 null, 숨김 false로 읽는다
  characterName: string | null;
  characterProfileImageUrl: string | null;  // 대표 사진(갤러리 1순위). 없으면 null
  characterHidden: boolean;                 // true면 기존 대화는 읽기만 되고 새로 보낼 수 없다
  lastMessage?: ChatMessage;
  unreadCount: number;
  updatedAt: string;
}

export interface SendMessagePayload {
  characterId: CharacterId;
  text: string;
  clientMessageId: string;
}

export interface MessagePage {
  items: ChatMessage[];
  nextCursor: string | null;
}
export interface MessageContext extends MessagePage {
  previousCursor: string | null;
}
export interface SendMessageResult {
  clientMessageId: string;
  userMessage: ChatMessage;
  aiMessage: ChatMessage;
  // 이번 답변까지 반영한 오늘 남은 대화 횟수 (S15P31C109-222·292). 서버가 보내지 않으면 null
  remainingQuota: number | null;
  // 이번 답변으로 얻은 포토카드 (S15P31C109-380·382). 대화 50번마다 한 장. 얻지 못했으면 null
  acquiredPhotocard: Photocard | null;
}
