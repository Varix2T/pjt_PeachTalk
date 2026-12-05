// 상세 소개는 대응 API가 마련될 때까지 로컬 콘텐츠를 유지한다.
// 갤러리는 서버 사진(galleryImages, 관리자가 등록)만 쓴다. 없으면 대표 사진 자리에 이름 첫 글자를 보여 준다 (S15P31C109-360)
import { Text } from '../../components/common/AppText';
import React, { useEffect, useRef, useState } from 'react';
import { FlatList, Image, Modal, ScrollView, StyleSheet, TouchableOpacity, View, useWindowDimensions, type ImageStyle, type StyleProp } from 'react-native';
import { Image as RemoteImage } from 'expo-image';
import { SafeAreaView } from 'react-native-safe-area-context';
import { Megaphone } from 'lucide-react-native';
import Svg, { Defs, LinearGradient, Rect, Stop } from 'react-native-svg';
import { CharacterImage } from '../../components/common/CharacterImage';
import { Icon } from '../../components/common/Icon';
import { useNavigation, useRoute } from '../../navigation/NavigationContext';
import { useApp } from '../../state/AppContext';
import { useAuthImageSource } from '../../state/useAuthImageSource';
import { characterService } from '../../services/characterService';
import type { Character, CharacterId, CharacterIntroductionSection } from '../../types/character';
import { colors } from '../../theme/colors';
import { MOCK_CHARACTER_INTRODUCTIONS } from '../../mocks/characterIntroductions';
import { showNotice } from '../../state/noticeStore';
import { CHARACTER_UNAVAILABLE_NOTICE, isCharacterUnavailable } from '../../utils/characterAvailability';
import { groupChannelScreen } from '../../content/groupChannels';

// 갤러리 화면이 그리는 사진 한 장 (서버 galleryImages 항목)
interface CharacterGalleryPhoto {
  id: string;
  source: { uri: string; width?: number; height?: number };
}

const GalleryPhotoImage: React.FC<{
  photo: CharacterGalleryPhoto;
  style: StyleProp<ImageStyle>;
  contentFit: 'contain' | 'cover';
  accessibilityLabel?: string;
  fallback?: React.ReactNode;
}> = ({ photo, style, contentFit, accessibilityLabel, fallback }) => {
  const uri = typeof photo.source === 'object' && 'uri' in photo.source ? photo.source.uri : undefined;
  const remoteSource = useAuthImageSource(uri);
  const source = remoteSource || photo.source;
  const [failedSource, setFailedSource] = useState<typeof source | null>(null);
  if (source === failedSource) return fallback ?? <Icon name="image" size={24} color={colors.textMuted} />;
  if (remoteSource) {
    return <RemoteImage source={remoteSource} style={style} contentFit={contentFit} transition={120}
      accessible={!!accessibilityLabel} accessibilityLabel={accessibilityLabel} onError={() => setFailedSource(source)} />;
  }
  return <Image source={photo.source} style={style} resizeMode={contentFit} fadeDuration={120}
    accessible={!!accessibilityLabel} accessibilityLabel={accessibilityLabel} onError={() => setFailedSource(source)} />;
};

const GalleryViewer: React.FC<{
  photos: CharacterGalleryPhoto[];
  selectedPhotoId: string;
  characterName: string;
  onSelect: (id: string) => void;
  onClose: () => void;
}> = ({ photos, selectedPhotoId, characterName, onSelect, onClose }) => {
  const { width } = useWindowDimensions();
  const pages = useRef<FlatList<CharacterGalleryPhoto>>(null);
  const selectedIndex = Math.max(0, photos.findIndex(photo => photo.id === selectedPhotoId));
  return (
    <Modal visible animationType="fade" presentationStyle="fullScreen" statusBarTranslucent onRequestClose={onClose}>
      <SafeAreaView style={styles.viewer} edges={['top', 'bottom']}>
        <View style={styles.viewerHeader}>
          <TouchableOpacity style={styles.viewerClose} onPress={onClose} accessibilityRole="button" accessibilityLabel="전체화면 사진 닫기">
            <Icon name="close" size={28} color={colors.textPrimary} />
          </TouchableOpacity>
          <Text style={styles.viewerTitle} numberOfLines={1} accessibilityRole="header">{characterName}</Text>
        </View>
        <FlatList
          key={width}
          ref={pages}
          data={photos}
          horizontal
          pagingEnabled
          showsHorizontalScrollIndicator={false}
          style={styles.viewerPages}
          initialScrollIndex={selectedIndex}
          keyExtractor={item => item.id}
          getItemLayout={(_data, index) => ({ length: width, offset: width * index, index })}
          onMomentumScrollEnd={({ nativeEvent }) => {
            const index = Math.max(0, Math.min(photos.length - 1, Math.round(nativeEvent.contentOffset.x / width)));
            onSelect(photos[index].id);
          }}
          renderItem={({ item, index }) => (
            <View style={[styles.viewerPage, { width }]}>
              <GalleryPhotoImage photo={item} style={styles.viewerPhoto} contentFit="contain"
                accessibilityLabel={`${characterName} ${index + 1}번 전체 사진`} />
            </View>
          )}
        />
        <View style={styles.viewerFooter}>
          <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={styles.viewerThumbnails} accessibilityLabel="전체화면 사진 선택">
            {photos.map((item, index) => (
              <TouchableOpacity key={item.id} style={[styles.viewerThumbnail, item.id === selectedPhotoId && styles.viewerThumbnailSelected]}
                accessibilityRole="button" accessibilityLabel={`${characterName} ${index + 1}번 전체 사진 보기`}
                accessibilityState={{ selected: item.id === selectedPhotoId }}
                onPress={() => {
                  pages.current?.scrollToOffset({ offset: index * width, animated: true });
                  onSelect(item.id);
                }}>
                <GalleryPhotoImage photo={item} style={styles.viewerThumbnailPhoto} contentFit="cover" />
              </TouchableOpacity>
            ))}
          </ScrollView>
        </View>
      </SafeAreaView>
    </Modal>
  );
};

export const CharacterChannelScreen: React.FC = () => {
  const { findCharacter, applyCharacterDetail, refreshCharactersSilently } = useApp();
  // 함수는 그릴 때마다 새로 만들어지므로 ref로 최신 함수를 부른다 (상세 조회 effect가 캐릭터가 바뀔 때만 돌게)
  const applyDetailRef = useRef(applyCharacterDetail);
  applyDetailRef.current = applyCharacterDetail;
  const { width, fontScale } = useWindowDimensions();
  const navigation = useNavigation();
  // 상세가 404면 그사이 관리자가 숨긴 것이므로 안내하고 돌아가며 캐릭터 목록을 다시 받는다 (405)
  const leaveRef = useRef(() => {});
  leaveRef.current = () => {
    showNotice(CHARACTER_UNAVAILABLE_NOTICE, { kind: 'error' });
    navigation.goBack();
    void refreshCharactersSilently();
  };
  const route = useRoute<{ characterId: CharacterId }>();
  const characterId = route.params?.characterId;
  const [detail, setDetail] = useState<Character | null>(null);
  const [detailError, setDetailError] = useState(false);
  // 숨긴 캐릭터(405)는 소개를 보여 주지 않는다
  const listed = findCharacter(characterId);
  const character = detail?.id === characterId ? detail : listed && !listed.hidden ? listed : undefined;
  const [photoChoice, setPhotoChoice] = useState({ characterId: '', id: '' });
  const [viewerCharacterId, setViewerCharacterId] = useState<string | null>(null);
  const [sectionChoice, setSectionChoice] = useState({ characterId: '', id: '' });
  const [scrollHeight, setScrollHeight] = useState(0);
  const [tabBarHeight, setTabBarHeight] = useState(0);
  const scroll = useRef<ScrollView>(null);
  const tabsTop = useRef(0);
  const compact = width < 350 || fontScale > 1.3;

  useEffect(() => {
    let active = true;
    setDetail(null);
    setDetailError(false);
    setViewerCharacterId(null);
    if (characterId) {
      characterService.getCharacterById(characterId).then((result) => {
        if (!result || result.id !== characterId) throw new Error('캐릭터 상세 응답의 ID를 확인해주세요.');
        if (!active) return;
        setDetail(result);
        // 최신 상세를 공통 목록에도 반영한다 → 돌아간 프로필 화면·아바타도 같은 사진을 쓴다 (S15P31C109-360)
        applyDetailRef.current(result);
      }).catch((failure: unknown) => {
        if (!active) return;
        if (isCharacterUnavailable(failure)) leaveRef.current();
        else setDetailError(true);
      });
    }
    return () => { active = false; };
  }, [characterId]);

  if (!character) {
    return (
      <View style={styles.container}>
        <TouchableOpacity style={styles.emptyBack} onPress={() => navigation.goBack()} accessibilityRole="button" accessibilityLabel="돌아가기">
          <Icon name="back" size={26} color={colors.textPrimary} />
        </TouchableOpacity>
        <Text style={styles.emptyText}>{detailError ? '캐릭터 정보를 불러오지 못했습니다.'
          : characterId ? '캐릭터 정보를 불러오는 중입니다.' : '캐릭터 정보를 찾을 수 없습니다.'}</Text>
      </View>
    );
  }

  const contentCode = character.code || character.id;
  const localIntroduction = Object.prototype.hasOwnProperty.call(MOCK_CHARACTER_INTRODUCTIONS, contentCode)
    ? MOCK_CHARACTER_INTRODUCTIONS[contentCode] : undefined;
  const introduction = character.introduction || localIntroduction;
  const photos: CharacterGalleryPhoto[] = (character.galleryImages || []).map((image) => ({
    id: image.id, source: { uri: image.imageUrl, width: image.width, height: image.height },
  }));
  const photo = photos.find((item) => photoChoice.characterId === character.id && item.id === photoChoice.id) || photos[0];
  const photoKey = photo ? `${character.id}:${photo.id}` : '';
  const sections: CharacterIntroductionSection[] = introduction?.sections?.length ? introduction.sections : [
    {
      id: 'introduction', title: '소개',
      paragraphs: [introduction?.description || character.bio],
      facts: introduction?.details || [],
    },
    {
      id: 'profile', title: '프로필', paragraphs: [],
      facts: [
        { label: '이름', value: character.name },
        { label: '영문 이름', value: character.englishName },
        { label: '포지션', value: character.role },
      ],
    },
  ];
  const section = sections.find((item) => sectionChoice.characterId === character.id && item.id === sectionChoice.id) || sections[0];
  // 공식 채널 화면은 그 화면이 있는 그룹(피치걸스 등)의 캐릭터에게만 보여 준다. 새로 등록한 다른 IP 캐릭터는 버튼 없음
  const channelScreen = groupChannelScreen(character);
  const openOfficialChannel = () => channelScreen && navigation.navigate('MainTabs', {
    screen: 'CharactersTab',
    params: { screen: channelScreen, initial: false },
  }, { pop: true });

  return (
    <View style={styles.container}>
      <ScrollView
        ref={scroll}
        onLayout={({ nativeEvent }) => setScrollHeight(nativeEvent.layout.height)}
        contentContainerStyle={styles.content}
        showsVerticalScrollIndicator={false}
        stickyHeaderIndices={[2]}
      >
        <View style={[styles.gallery, { aspectRatio: 3 / 4 }]}>
          {photo ? (
            <TouchableOpacity style={styles.mainPhoto} activeOpacity={0.95} onPress={() => setViewerCharacterId(character.id)}
              accessibilityRole="button" accessibilityLabel={`${character.name} ${photos.indexOf(photo) + 1}번 사진 전체화면 보기`}>
              <GalleryPhotoImage
                key={photoKey}
                photo={photo}
                style={styles.mainPhoto}
                contentFit="cover"
                fallback={<CharacterImage character={character} imageUrl={null}
                  style={styles.mainPhoto} resizeMode="cover" accessibilityLabel={`${character.name} 대표 사진`} />}
              />
            </TouchableOpacity>
          ) : (
            <CharacterImage character={character} style={styles.mainPhoto} resizeMode="contain" accessibilityLabel={`${character.name} 대표 사진`} />
          )}
          <Svg width="100%" height={200} viewBox="0 0 100 100" preserveAspectRatio="none" style={styles.photoFade} pointerEvents="none" accessible={false}>
            <Defs>
              <LinearGradient id="characterGalleryFade" x1="0" y1="0" x2="0" y2="1">
                <Stop offset="0" stopColor={colors.background} stopOpacity="0" />
                <Stop offset="0.35" stopColor={colors.background} stopOpacity="0.2" />
                <Stop offset="0.75" stopColor={colors.background} stopOpacity="0.9" />
                <Stop offset="1" stopColor={colors.background} stopOpacity="1" />
              </LinearGradient>
            </Defs>
            <Rect width="100" height="100" fill="url(#characterGalleryFade)" />
          </Svg>
          <View style={styles.photoHeader}>
            <TouchableOpacity
              style={styles.backButton}
              onPress={() => navigation.goBack()}
              accessibilityRole="button"
              accessibilityLabel="캐릭터 프로필로 돌아가기"
            >
              <Icon name="back" size={25} color={colors.textPrimary} />
            </TouchableOpacity>
          </View>
          <View style={styles.thumbnailStrip}>
            {photos.length > 0 && (
              <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={styles.thumbnailTrack} accessibilityLabel="캐릭터 사진 선택">
                {photos.map((item, index) => {
                  const selected = item.id === photo?.id;
                  return (
                    <TouchableOpacity
                      key={item.id}
                      style={styles.thumbnailButton}
                      onPress={() => setPhotoChoice({ characterId: character.id, id: item.id })}
                      activeOpacity={0.8}
                      accessibilityRole="button"
                      accessibilityLabel={`${character.name} ${index + 1}번 사진 보기`}
                      accessibilityState={{ selected }}
                    >
                      <View style={[styles.thumbnailFrame, selected && styles.thumbnailSelected]}>
                        <GalleryPhotoImage photo={item} style={styles.thumbnailImage} contentFit="cover" />
                      </View>
                    </TouchableOpacity>
                  );
                })}
              </ScrollView>
            )}
          </View>
        </View>

        <View style={styles.identity}>
          {detailError && <Text style={styles.photoError} accessibilityRole="alert">사진 정보를 불러오지 못했습니다.</Text>}
          <View style={styles.nameRow}>
            <Text style={styles.name} accessibilityRole="header">{character.name}</Text>
            <Text style={styles.englishName}>{character.englishName}</Text>
          </View>
          <Text style={styles.headline}>{introduction?.headline || character.shortBio}</Text>
          {!!introduction?.tags.length && (
            <View style={styles.tags}>
              {introduction.tags.map((tag, index) => <Text key={`${index}-${tag}`} style={styles.tag}>#{tag}</Text>)}
            </View>
          )}
        </View>

        <View
          style={styles.tabBar}
          onLayout={({ nativeEvent }) => {
            tabsTop.current = nativeEvent.layout.y;
            setTabBarHeight(nativeEvent.layout.height);
          }}
          accessibilityRole="tablist"
        >
          <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={styles.tabTrack}>
            {sections.map((item) => (
              <TouchableOpacity
                key={item.id}
                style={[styles.tab, item.id === section.id && styles.tabSelected]}
                onPress={() => {
                  setSectionChoice({ characterId: character.id, id: item.id });
                  scroll.current?.scrollTo({ y: tabsTop.current, animated: true });
                }}
                activeOpacity={0.8}
                accessibilityRole="tab"
                accessibilityLabel={item.title}
                accessibilityState={{ selected: item.id === section.id }}
              >
                <Text style={[styles.tabText, item.id === section.id && styles.tabTextSelected]}>{item.title}</Text>
              </TouchableOpacity>
            ))}
          </ScrollView>
        </View>

        <View style={[styles.section, { minHeight: Math.max(260, scrollHeight - tabBarHeight) }]} key={`${character.id}:${section.id}`}>
          {section.id === sections[0].id && !!introduction?.quote && (
            <View style={styles.quoteBox}>
              <Text style={styles.quoteMark} accessible={false}>“</Text>
              <View style={styles.quoteLines}>
                {introduction.quote.replace(/([.!?。！？…]+)\s*/g, '$1\n').trim().split('\n').map((line, index) => (
                  <Text key={index} style={styles.quote}>{line}</Text>
                ))}
              </View>
              <Text style={styles.quoteMark} accessible={false}>”</Text>
            </View>
          )}
          {!!section.tags?.length && (
            <View style={styles.sectionTags}>
              {section.tags.map((tag, index) => (
                <View key={`${index}-${tag}`} style={styles.sectionTag}>
                  <Text style={styles.sectionTagText}>{tag}</Text>
                </View>
              ))}
            </View>
          )}
          {section.paragraphs.map((paragraph, index) => (
            <Text key={index} style={styles.paragraph}>{paragraph}</Text>
          ))}
          {!!section.facts.length && (
            <View style={styles.facts}>
              {section.facts.map(({ label, value }, index) => (
                <View key={`${index}-${label}`} style={[styles.factRow, compact && styles.factRowCompact]}>
                  <Text style={styles.factLabel}>{label}</Text>
                  <Text style={[styles.factValue, compact && styles.factValueCompact]}>{value}</Text>
                </View>
              ))}
            </View>
          )}
        </View>
      </ScrollView>

      <View style={styles.footer}>
        {channelScreen && (
          <TouchableOpacity style={styles.officialButton} onPress={openOfficialChannel} accessibilityRole="button" accessibilityLabel="공식 채널 열기">
            <Megaphone size={24} color={colors.peachPrimary} strokeWidth={1.8} />
            <Text style={styles.officialButtonText}>공식 채널</Text>
          </TouchableOpacity>
        )}
        <TouchableOpacity
          style={styles.chatButton}
          onPress={() => navigation.navigate('ChatRoom', { characterId: character.id })}
          activeOpacity={0.85}
          accessibilityRole="button"
          accessibilityLabel={`${character.name}와 대화 시작`}
        >
          <Icon name="chat" size={20} color={colors.white} />
          <Text style={styles.chatButtonText}>대화 시작하기</Text>
        </TouchableOpacity>
      </View>
      {viewerCharacterId === character.id && photo && (
        <GalleryViewer key={character.id} photos={photos} selectedPhotoId={photo.id} characterName={character.name}
          onSelect={id => setPhotoChoice({ characterId: character.id, id })} onClose={() => setViewerCharacterId(null)} />
      )}
    </View>
  );
};

const styles = StyleSheet.create({
  container: { flex: 1, backgroundColor: colors.background },
  content: { width: '100%', paddingBottom: 32 },
  gallery: { width: '100%', backgroundColor: colors.backgroundTertiary, overflow: 'hidden' },
  mainPhoto: { position: 'absolute', top: 0, left: 0, width: '100%', height: '100%' },
  photoFade: { position: 'absolute', left: 0, right: 0, bottom: -1 },
  photoHeader: { position: 'absolute', top: 12, left: 16 },
  backButton: { width: 44, height: 44, borderRadius: 22, backgroundColor: colors.surfaceGlass, alignItems: 'center', justifyContent: 'center' },
  thumbnailStrip: { position: 'absolute', bottom: 18, left: 0, right: 0 },
  thumbnailTrack: { paddingHorizontal: 18, gap: 8 },
  thumbnailButton: { width: 44, minHeight: 52, alignItems: 'center', justifyContent: 'center' },
  thumbnailFrame: { width: 44, height: 52, borderRadius: 7, borderWidth: 1.5, borderColor: colors.borderLight, overflow: 'hidden', backgroundColor: colors.backgroundSecondary, alignItems: 'center', justifyContent: 'center' },
  thumbnailSelected: { borderColor: colors.peachPrimary },
  thumbnailImage: { width: '100%', height: '100%', borderRadius: 5 },
  viewer: { flex: 1, backgroundColor: colors.background },
  viewerHeader: { height: 64, flexDirection: 'row', alignItems: 'center', paddingHorizontal: 12 },
  viewerClose: { width: 48, height: 48, alignItems: 'center', justifyContent: 'center' },
  viewerTitle: { flex: 1, marginRight: 48, textAlign: 'center', color: colors.textPrimary, fontSize: 18, fontWeight: '700' },
  viewerPages: { flex: 1 },
  viewerPage: { flex: 1, justifyContent: 'center', alignItems: 'center' },
  viewerPhoto: { width: '100%', height: '100%' },
  viewerFooter: { height: 110, justifyContent: 'center', paddingVertical: 14 },
  viewerThumbnails: { flexGrow: 1, alignItems: 'center', justifyContent: 'center', gap: 12, paddingHorizontal: 20 },
  viewerThumbnail: { width: 58, height: 78, borderRadius: 8, overflow: 'hidden', borderWidth: 2, borderColor: 'transparent', opacity: 0.55, alignItems: 'center', justifyContent: 'center' },
  viewerThumbnailSelected: { borderColor: colors.peachPrimary, opacity: 1 },
  viewerThumbnailPhoto: { width: '100%', height: '100%' },
  identity: { paddingHorizontal: 22, paddingTop: 14, paddingBottom: 20 },
  photoError: { color: colors.textSecondary, fontSize: 13, marginBottom: 12 },
  nameRow: { flexDirection: 'row', alignItems: 'baseline', flexWrap: 'wrap', columnGap: 12, rowGap: 4 },
  name: { color: colors.textPrimary, fontSize: 30, fontWeight: '800' },
  englishName: { color: colors.textSecondary, fontSize: 15, fontWeight: '600', letterSpacing: 1.5 },
  headline: { color: colors.textPrimary, fontSize: 16, lineHeight: 25, marginTop: 8 },
  tags: { flexDirection: 'row', flexWrap: 'wrap', columnGap: 10, rowGap: 6, marginTop: 14 },
  tag: { color: colors.textSecondary, fontSize: 13, lineHeight: 21 },
  tabBar: { backgroundColor: colors.background, borderBottomWidth: 1, borderBottomColor: colors.borderLight },
  tabTrack: { paddingHorizontal: 20, gap: 24 },
  tab: { minHeight: 50, justifyContent: 'center', paddingHorizontal: 2, paddingVertical: 13, borderBottomWidth: 3, borderBottomColor: 'transparent' },
  tabSelected: { borderBottomColor: colors.peachPrimary },
  tabText: { color: colors.textSecondary, fontSize: 15, fontWeight: '600' },
  tabTextSelected: { color: colors.textPrimary, fontWeight: '700' },
  section: { paddingHorizontal: 22, paddingTop: 14, minHeight: 260 },
  sectionTags: { flexDirection: 'row', flexWrap: 'wrap', gap: 8, marginBottom: 12 },
  sectionTag: { maxWidth: '100%', borderRadius: 9, backgroundColor: colors.peachLight, paddingHorizontal: 8, paddingVertical: 4 },
  sectionTagText: { color: colors.textPrimary, fontSize: 14, lineHeight: 21 },
  quoteBox: { flexDirection: 'row', alignItems: 'center', gap: 10, borderRadius: 16, padding: 18, marginBottom: 12 },
  quoteMark: { width: 24, textAlign: 'center', color: colors.peachPrimary, fontSize: 34, lineHeight: 34, fontWeight: '700' },
  quoteLines: { flex: 1 },
  quote: { textAlign: 'center', color: colors.textPrimary, fontSize: 17, lineHeight: 27, fontWeight: '600' },
  paragraph: { color: colors.textPrimary, fontSize: 15, lineHeight: 25, marginBottom: 10 },
  facts: { marginTop: 0 },
  factRow: { flexDirection: 'row', alignItems: 'flex-start', columnGap: 16, rowGap: 6, paddingVertical: 10, borderBottomWidth: StyleSheet.hairlineWidth, borderBottomColor: colors.borderLight },
  factRowCompact: { flexDirection: 'column' },
  factLabel: { width: 88, color: colors.textSecondary, fontSize: 14, lineHeight: 25 },
  factValue: { flex: 1, color: colors.textPrimary, fontSize: 15, lineHeight: 25 },
  factValueCompact: { flex: 0, alignSelf: 'stretch' },
  footer: { width: '100%', maxWidth: 700, alignSelf: 'center', flexDirection: 'row', alignItems: 'center', gap: 16, paddingHorizontal: 20, paddingTop: 12, paddingBottom: 12, borderTopWidth: 1, borderTopColor: colors.borderLight, backgroundColor: colors.background },
  officialButton: { width: 62, minHeight: 54, alignItems: 'center', justifyContent: 'center', gap: 5 },
  officialButtonText: { color: colors.textSecondary, fontSize: 11, lineHeight: 17, textAlign: 'center' },
  chatButton: { flex: 1, minHeight: 54, borderRadius: 14, backgroundColor: colors.peachPrimary, flexDirection: 'row', alignItems: 'center', justifyContent: 'center', paddingHorizontal: 14, paddingVertical: 14, gap: 9 },
  chatButtonText: { color: colors.white, fontSize: 17, fontWeight: '700', flexShrink: 1 },
  emptyBack: { width: 48, height: 48, margin: 12, justifyContent: 'center', alignItems: 'center' },
  emptyText: { padding: 24, color: colors.textSecondary, fontSize: 16 },
});

export default CharacterChannelScreen;
