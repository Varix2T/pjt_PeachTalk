import { Text } from '../common/AppText';
import { KeyboardScreen } from '../common/KeyboardScreen';
import React, { useEffect, useRef, useState } from 'react';
import { FlatList, Keyboard, Modal, StyleSheet, TextInput, TouchableOpacity, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';
import type { ChatMessage } from '../../types/chat';
import { colors } from '../../theme/colors';
import { AppHeader } from '../common/AppHeader';
import { Icon } from '../common/Icon';
import { chatService } from '../../services/chatService';

interface ChatSearchModalProps {
  visible: boolean;
  characterName: string;
  userName: string;
  characterId: string;
  onSelect: (message: ChatMessage) => void;
  onClose: () => void;
}

const SearchPreview: React.FC<{ text: string; query: string }> = ({ text, query }) => {
  const normalizedText = text.normalize('NFC');
  const index = normalizedText.toLocaleLowerCase().indexOf(query.toLocaleLowerCase());
  if (index < 0) return <Text style={styles.preview} numberOfLines={3}>{text}</Text>;
  const start = Math.max(0, index - 24);
  const end = Math.min(normalizedText.length, index + query.length + 64);
  return (
    <Text preserveEmoji style={styles.preview} numberOfLines={3}>
      {start > 0 ? '…' : ''}{normalizedText.slice(start, index)}
      <Text preserveEmoji style={styles.match}>{normalizedText.slice(index, index + query.length)}</Text>
      {normalizedText.slice(index + query.length, end)}{end < normalizedText.length ? '…' : ''}
    </Text>
  );
};

export const ChatSearchModal: React.FC<ChatSearchModalProps> = ({ visible, characterName, userName, characterId, onSelect, onClose }) => {
  const [query, setQuery] = useState('');
  const [results, setResults] = useState<ChatMessage[]>([]);
  const [nextCursor, setNextCursor] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [retry, setRetry] = useState(0);
  const revision = useRef(0);
  const moreLock = useRef(false);
  const inputRef = useRef<TextInput>(null);
  const keyword = query.trim().normalize('NFC');

  useEffect(() => {
    const request = ++revision.current;
    const controller = new AbortController();
    moreLock.current = false;
    setResults([]);
    setNextCursor(null);
    setError(null);
    setLoading(visible && !!keyword);
    if (!visible || !keyword) return;
    const timer = setTimeout(() => {
      void chatService.searchMessages(characterId, keyword, { signal: controller.signal }).then((page) => {
        if (request !== revision.current || controller.signal.aborted) return;
        setResults(page.items);
        setNextCursor(page.nextCursor);
      }).catch((failure) => {
        if (request === revision.current && !controller.signal.aborted) setError(failure instanceof Error ? failure.message : '검색하지 못했습니다.');
      }).finally(() => { if (request === revision.current && !controller.signal.aborted) setLoading(false); });
    }, 300);
    return () => { clearTimeout(timer); controller.abort(); revision.current++; };
  }, [visible, characterId, keyword, retry]);

  const loadMore = async () => {
    if (!nextCursor || loading || moreLock.current) return;
    moreLock.current = true;
    const request = revision.current;
    setLoading(true);
    setError(null);
    try {
      const page = await chatService.searchMessages(characterId, keyword, { cursor: nextCursor });
      if (request !== revision.current) return;
      setResults((previous) => [...previous, ...page.items.filter((item) => !previous.some(({ id }) => id === item.id))]);
      setNextCursor(page.nextCursor);
    } catch (failure) {
      if (request === revision.current) setError(failure instanceof Error ? failure.message : '검색하지 못했습니다.');
    } finally {
      if (request === revision.current) { moreLock.current = false; setLoading(false); }
    }
  };

  if (!visible) return null;

  return (
    <Modal visible transparent={false} animationType="fade" statusBarTranslucent onRequestClose={onClose} onShow={() => inputRef.current?.focus()}>
      <SafeAreaView style={styles.safeArea}>
        <KeyboardScreen style={styles.container}>
          <AppHeader title="대화 검색" rightActions={[{ icon: 'close', onPress: onClose, accessibilityLabel: '대화 검색 닫기' }]} />
          <View style={styles.searchField}>
            <Icon name="search" size={20} color={colors.peachPrimary} />
            <TextInput
              ref={inputRef}
              style={styles.input}
              value={query}
              onChangeText={setQuery}
              placeholder="대화 내용을 검색하세요"
              placeholderTextColor={colors.textMuted}
              autoCapitalize="none"
              autoCorrect={false}
              returnKeyType="search"
              onSubmitEditing={() => Keyboard.dismiss()}
              maxLength={200}
              accessibilityLabel="대화 검색어 입력"
            />
            {query.length > 0 && (
              <TouchableOpacity style={styles.clearButton} onPress={() => { setQuery(''); inputRef.current?.focus(); }} accessibilityRole="button" accessibilityLabel="검색어 지우기">
                <Icon name="close" size={18} color={colors.textSecondary} />
              </TouchableOpacity>
            )}
          </View>
          {!!keyword && <Text style={styles.resultCount} accessibilityLiveRegion="polite">{`불러온 검색 결과 ${results.length}건`}</Text>}
          {error && <TouchableOpacity onPress={() => results.length ? void loadMore() : setRetry((value) => value + 1)} accessibilityRole="button">
            <Text style={styles.emptyText}>{error} · 다시 시도</Text>
          </TouchableOpacity>}
          <FlatList
            data={results}
            keyExtractor={(message) => message.id}
            style={styles.container}
            contentContainerStyle={styles.results}
            keyboardShouldPersistTaps="handled"
            keyboardDismissMode="on-drag"
            onEndReached={() => { if (!error) void loadMore(); }}
            ListFooterComponent={loading ? <Text style={styles.emptyText}>검색 중…</Text> : nextCursor ? (
              <TouchableOpacity onPress={() => { void loadMore(); }}><Text style={styles.emptyText}>검색 결과 더 보기</Text></TouchableOpacity>
            ) : null}
            renderItem={({ item }) => (
              <TouchableOpacity
                style={styles.result}
                onPress={() => { Keyboard.dismiss(); onSelect(item); }}
                accessibilityRole="button"
                accessibilityLabel={`${item.sender === 'ai' ? characterName : userName}의 검색 결과: ${item.text}`}
                accessibilityHint="선택한 메시지가 있는 채팅 위치로 이동합니다"
                activeOpacity={0.7}
              >
                <View style={styles.meta}>
                  <Text style={styles.sender}>{item.sender === 'ai' ? characterName : userName}</Text>
                  <Text style={styles.time}>{new Date(item.createdAt).toLocaleString('ko-KR', { month: 'numeric', day: 'numeric', hour: 'numeric', minute: '2-digit' })}</Text>
                </View>
                <SearchPreview text={item.text} query={keyword} />
              </TouchableOpacity>
            )}
            ListEmptyComponent={keyword ? (
              <View style={styles.empty}>
                <Text style={styles.emptyText}>{loading ? '검색 중…' : error ? '검색 결과를 불러오지 못했어요.' : '검색 결과가 없어요. 다른 단어로 검색해 보세요.'}</Text>
              </View>
            ) : null}
          />
        </KeyboardScreen>
      </SafeAreaView>
    </Modal>
  );
};

const styles = StyleSheet.create({
  safeArea: { flex: 1, backgroundColor: colors.background },
  container: { flex: 1 },
  searchField: { flexDirection: 'row', alignItems: 'center', gap: 10, margin: 16, paddingLeft: 14, paddingRight: 8, borderRadius: 16, backgroundColor: colors.card, borderWidth: 1, borderColor: colors.peachBorder, minHeight: 52 },
  input: { flex: 1, minWidth: 0, color: colors.textPrimary, fontSize: 15, paddingVertical: 14, outlineWidth: 0 },
  clearButton: { width: 36, height: 40, alignItems: 'center', justifyContent: 'center' },
  resultCount: { color: colors.textSecondary, fontSize: 12, marginHorizontal: 20, marginBottom: 12 },
  results: { flexGrow: 1, paddingHorizontal: 16, paddingBottom: 24 },
  result: { paddingVertical: 18, paddingHorizontal: 4, borderBottomWidth: StyleSheet.hairlineWidth, borderBottomColor: colors.borderLight },
  meta: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', gap: 10, marginBottom: 8 },
  sender: { flex: 1, color: colors.textPrimary, fontSize: 14, fontWeight: '700' },
  time: { color: colors.textMuted, fontSize: 11 },
  preview: { color: colors.textSecondary, fontSize: 14, lineHeight: 22 },
  match: { color: colors.peachHover, backgroundColor: colors.peachLight, fontWeight: '700' },
  empty: { alignItems: 'center', paddingVertical: 56, paddingHorizontal: 16 },
  emptyText: { color: colors.textSecondary, fontSize: 14, lineHeight: 22, textAlign: 'center' },
});
