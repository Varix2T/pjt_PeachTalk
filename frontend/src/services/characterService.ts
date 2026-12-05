import type { Character, CharacterGalleryImage, CharacterId, CharacterIntroduction, CharacterIntroductionSection } from '../types/character';
import { apiRequest } from './apiClient';
import { imageUrl } from './apiValidation';

export interface CharacterService {
  getCharacters(): Promise<Character[]>;
  getCharacterById(id: CharacterId): Promise<Character | null>;
}

const parseGalleryImages = (value: unknown): CharacterGalleryImage[] => {
  if (!Array.isArray(value)) return [];
  const ids = new Set<string>();
  return value.flatMap((item: unknown): CharacterGalleryImage[] => {
    if (!item || typeof item !== 'object') return [];
    const data = item as Record<string, unknown>;
    if (typeof data.id !== 'string' || !data.id.trim() || ids.has(data.id)
      || typeof data.imageUrl !== 'string' || !/^https?:\/\//i.test(data.imageUrl)
      || typeof data.sortOrder !== 'number' || !Number.isSafeInteger(data.sortOrder) || data.sortOrder < 0) return [];
    ids.add(data.id);
    const hasSize = typeof data.width === 'number' && Number.isSafeInteger(data.width) && data.width > 0
      && typeof data.height === 'number' && Number.isSafeInteger(data.height) && data.height > 0;
    return [{
      id: data.id, imageUrl: data.imageUrl, sortOrder: data.sortOrder,
      ...(hasSize ? { width: data.width as number, height: data.height as number } : {}),
    }];
  }).sort((first, second) => first.sortOrder - second.sortOrder);
};

const parseFacts = (value: unknown): CharacterIntroduction['details'] => Array.isArray(value)
  ? value.filter((detail): detail is CharacterIntroduction['details'][number] =>
    !!detail && typeof detail === 'object' && typeof detail.label === 'string' && !!detail.label.trim()
    && typeof detail.value === 'string' && !!detail.value.trim(),
  ).map(({ label, value }) => ({ label, value })) : [];

const parseSections = (value: unknown): CharacterIntroductionSection[] => {
  if (!Array.isArray(value)) return [];
  const ids = new Set<string>();
  return value.flatMap((item: unknown) => {
    if (!item || typeof item !== 'object') return [];
    const data = item as Record<string, unknown>;
    if (typeof data.id !== 'string' || !data.id.trim() || ids.has(data.id)
      || typeof data.title !== 'string' || !data.title.trim()) return [];
    const paragraphs = Array.isArray(data.paragraphs)
      ? data.paragraphs.filter((text): text is string => typeof text === 'string' && !!text.trim()) : [];
    const facts = parseFacts(data.facts);
    const tags = Array.isArray(data.tags)
      ? data.tags.filter((tag): tag is string => typeof tag === 'string' && !!tag.trim()) : [];
    if (!paragraphs.length && !facts.length && !tags.length) return [];
    ids.add(data.id);
    return [{ id: data.id, title: data.title, paragraphs, facts, ...(tags.length ? { tags } : {}) }];
  });
};

const parseIntroduction = (value: unknown): CharacterIntroduction | undefined => {
  if (!value || typeof value !== 'object') return undefined;
  const data = value as Record<string, unknown>;
  if (typeof data.headline !== 'string' || !data.headline.trim()) return undefined;
  const sections = parseSections(data.sections);
  return {
    headline: data.headline,
    tags: Array.isArray(data.tags) ? data.tags.filter((tag): tag is string => typeof tag === 'string' && !!tag.trim()) : [],
    quote: typeof data.quote === 'string' ? data.quote : undefined,
    description: typeof data.description === 'string' ? data.description : undefined,
    details: parseFacts(data.details),
    ...(sections.length ? { sections } : {}),
  };
};

const parseCharacter = (value: unknown): Character => {
  if (!value || typeof value !== 'object') throw new Error('캐릭터 응답 형식이 올바르지 않습니다.');
  const data = value as Record<string, unknown>;
  const required = ['id', 'name', 'englishName', 'shortBio', 'bio', 'themeColor'] as const;
  if (required.some((key) => typeof data[key] !== 'string') || !data.id || !data.name
    || !/^#[\da-f]{6}$/i.test(data.themeColor as string)
  ) {
    throw new Error('캐릭터 색상을 포함한 응답 필드를 확인해주세요.');
  }
  return {
    id: data.id as string,
    code: typeof data.code === 'string' ? data.code : undefined,
    groupCode: typeof data.groupCode === 'string' && data.groupCode ? data.groupCode : undefined,
    name: data.name as string,
    englishName: data.englishName as string,
    role: typeof data.role === 'string' ? data.role : '',
    shortBio: data.shortBio as string,
    bio: data.bio as string,
    introduction: parseIntroduction(data.introduction),
    themeColor: data.themeColor as string,
    profileImageUrl: imageUrl(data.profileImageUrl),
    backgroundImageUrl: imageUrl(data.backgroundImageUrl),
    galleryImages: parseGalleryImages(data.galleryImages),
    bgmAvailable: data.bgmAvailable === true,
    miniImageUrl: imageUrl(data.miniImageUrl),
    placeholderText: typeof data.placeholderText === 'string' ? data.placeholderText : data.name as string,
    unreadCount: typeof data.unreadCount === 'number' && Number.isFinite(data.unreadCount) ? Math.max(0, data.unreadCount) : 0,
    personaPromptStub: '', // 내부 프롬프트는 앱 API에서 받지 않는다.
    initialMessage: typeof data.initialMessage === 'string' ? data.initialMessage : '',
    channelPreviewText: typeof data.channelPreviewText === 'string' ? data.channelPreviewText : undefined,
  };
};

class AppCharacterService implements CharacterService {
  async getCharacters(): Promise<Character[]> {
    const data = await apiRequest<unknown>('/characters');
    if (!Array.isArray(data)) throw new Error('캐릭터 목록 응답은 배열이어야 합니다.');
    const characters = data.map(parseCharacter);
    if (new Set(characters.map(({ id }) => id)).size !== characters.length) {
      throw new Error('캐릭터 목록에 중복된 ID가 있습니다.');
    }
    return characters;
  }

  async getCharacterById(id: CharacterId): Promise<Character | null> {
    return parseCharacter(await apiRequest(`/characters/${encodeURIComponent(id)}`));
  }
}

export const characterService: CharacterService = new AppCharacterService();
