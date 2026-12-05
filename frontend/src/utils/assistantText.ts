const EMPTY_DIALOGUE = '답변을 표시하지 못했어요. 다시 대화해 주세요.';

function visibleDialogue(text: string): string {
  let visible = '';
  let start = 0;
  let depth = 0;
  const quotedValue = /"(?:\\.|[^"\\\r\n])*"/y;
  for (let index = 0; index < text.length; index++) {
    const character = text[index];
    if (character === '"' && depth > 0) {
      // Braces inside a JSON string do not close the surrounding object.
      quotedValue.lastIndex = index;
      if (quotedValue.test(text)) index = quotedValue.lastIndex - 1;
    } else if (character === '{') {
      if (depth === 0) visible += text.slice(start, index);
      depth++;
    } else if (character === '}' && depth > 0) {
      depth--;
      if (depth === 0) start = index + 1;
    }
  }
  if (depth === 0) visible += text.slice(start);
  return visible.trim();
}

// 과거 DB에 대사와 JSON 포장이 함께 저장된 메시지도 표정 메타데이터를 노출하지 않는다.
// 사용자 메시지에는 적용하지 않는다.
export function assistantText(raw: string): { text: string; emotion?: string } {
  // Preserve legacy envelopes even when a known artifact follows them.
  const source = raw.replace(/(?:\s*\{\s*"(?:oops|opps)"\s*:\s*""\s*\})+\s*$/i, '').trim();
  const matches = source.matchAll(/\{\s*"(?:text|emotion)"\s*:/g);
  for (const match of matches) {
    const start = match.index!;
    let value: unknown;
    try { value = JSON.parse(source.slice(start).replace(/\s*```\s*$/, '')); }
    catch {
      if (/"emotion"\s*:/.test(source.slice(start))) {
        return { text: visibleDialogue(source.slice(0, start).replace(/```(?:json)?\s*$/, '')) || EMPTY_DIALOGUE };
      }
      continue;
    }
    const envelope = value as { text?: unknown; emotion?: unknown };
    if (!envelope || typeof envelope.text !== 'string' || typeof envelope.emotion !== 'string') continue;
    const text = visibleDialogue(envelope.text) || EMPTY_DIALOGUE;
    const prefix = visibleDialogue(source.slice(0, start).replace(/```(?:json)?\s*$/, ''));
    if (!prefix || prefix.replace(/\s+/g, ' ') === text.trim().replace(/\s+/g, ' ')) {
      return { text, emotion: envelope.emotion };
    }
    return { text: prefix };
  }
  return { text: visibleDialogue(source) || EMPTY_DIALOGUE };
}
