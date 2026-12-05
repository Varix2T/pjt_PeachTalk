import type { CharacterId } from './character';

export interface ChatRoomSettings {
  roomName: string;
  backgroundColor: string;
  backgroundImageUri: string | null;
}

export type ChatRoomSettingsMap = Record<CharacterId, ChatRoomSettings>;
