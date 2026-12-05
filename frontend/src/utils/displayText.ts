// Match whole emoji sequences, including flags, skin tones, joined families and keycaps.
// Plain digits, punctuation and text copyright marks remain ordinary text.
const pictograph = '(?:[\\u00A9\\u00AE\\u2122]\\uFE0F|(?![\\u00A9\\u00AE\\u2122])[\\p{Extended_Pictographic}\\p{Emoji_Presentation}])';
const modifiers = '(?:[\\uFE0E\\uFE0F]|\\p{Emoji_Modifier}|[\\u{E0020}-\\u{E007F}])*';
const emoji = new RegExp(`[#*0-9]\\uFE0F?\\u20E3|\\p{Regional_Indicator}{1,2}|${pictograph}${modifiers}(?:\\u200D${pictograph}${modifiers})*|\\p{Emoji_Modifier}|[\\u2661\\u2665]`, 'gu');

export function withoutEmoji(text: string): string {
  return text.replace(emoji, '').replace(/[ \t]{2,}/g, ' ');
}
