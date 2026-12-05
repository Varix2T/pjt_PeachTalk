import type { Photocard } from '../types/photocard';

// 사진첩 화면의 캐릭터별 묶음
export interface PhotocardGroup {
  characterId: string;
  characterName: string;
  cards: Photocard[];
}

// 카드를 캐릭터별로 묶는다 (S15P31C109-382)
// - 묶음 순서: 캐릭터 목록 순서. 목록에 없는 캐릭터의 카드는 맨 뒤에 "포토카드"라는 이름으로 모은다
// - 묶음 안 순서: 받은 순서 그대로 (서버가 최근에 얻은 카드를 먼저 준다)
export function groupPhotocards(cards: Photocard[], characters: { id: string; name: string }[]): PhotocardGroup[] {
  const groups: PhotocardGroup[] = characters
    .map((character) => ({
      characterId: character.id,
      characterName: character.name,
      cards: cards.filter((card) => card.characterId === character.id),
    }))
    .filter((group) => group.cards.length > 0);
  const known = new Set(characters.map((character) => character.id));
  const others = cards.filter((card) => !known.has(card.characterId));
  if (others.length > 0) groups.push({ characterId: 'others', characterName: '포토카드', cards: others });
  return groups;
}

// 등급별 강조 색. 모르는 등급(서버에서 새로 생긴 등급)은 일반 색으로 보여 준다
export function photocardGradeColor(gradeCode: string): string {
  if (gradeCode === 'LEGENDARY') return '#E0A100';
  if (gradeCode === 'RARE') return '#7A5CFF';
  return '#9290AD';
}
