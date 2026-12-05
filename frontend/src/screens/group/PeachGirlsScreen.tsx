// 이 페이지는 API 연결 필수 — 그룹 소개·게시글은 기존 정적 콘텐츠이며 멤버 기본 정보만 API로 받는다.
import { Text } from '../../components/common/AppText';
import React, { useRef, useState } from 'react';
import { useNavigation as useStackNavigation } from '@react-navigation/native';
import type { NativeStackNavigationProp } from '@react-navigation/native-stack';
import type { CharacterStackParamList } from '../../types/navigation';
import { Image, ImageBackground, Keyboard, Linking, Modal, ScrollView, StyleSheet, TextInput, TouchableOpacity, useWindowDimensions, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { Heart } from 'lucide-react-native';
import Svg, { Circle, Path, Rect } from 'react-native-svg';
import { Avatar } from '../../components/common/Avatar';
import { AppHeader } from '../../components/common/AppHeader';
import { KeyboardScreen } from '../../components/common/KeyboardScreen';
import { Icon } from '../../components/common/Icon';
import { useNavigation } from '../../navigation/NavigationContext';
import { useApp } from '../../state/AppContext';
import { colors } from '../../theme/colors';
import { fontSize } from '../../theme/typography';
import { showNotice } from '../../state/noticeStore';
import { isGroupMember, PEACH_GIRLS_GROUP_CODE } from '../../content/groupChannels';

const SOCIAL_LINKS = [
  { label: 'YouTube', url: 'https://youtube.com/@peach_girls?si=1sHGXSREb-FbnSJd' },
  { label: 'Instagram', url: 'https://instagram.com/peachgirls.official?cplk=ZWhqeXdpZDNvODJv' },
  { label: 'Melon', url: 'https://m2.melon.com/artist/detail.htm?artistId=4711052' },
  { label: 'Bugs', url: 'https://music.bugs.co.kr/artist/20249183' },
  { label: 'Apple Music', url: 'https://music.apple.com/kr/artist/%ED%94%BC%EC%B9%98%EA%B1%B8%EC%8A%A4/1854698484' },
] as const;

const CHANNEL_TABS = ['Artist', 'Video', 'Media'] as const;

const SocialLogo: React.FC<{ brand: typeof SOCIAL_LINKS[number]['label']; size?: number }> = ({ brand, size = 25 }) => {
  if (brand === 'Bugs') {
    // 벅스 공식 사이트의 faviconBugs.ico를 PNG로 변환한 로고.
    return <Image source={require('../../../assets/platforms/bugs.png')} style={{ width: size, height: size }} resizeMode="contain" />;
  }
  if (brand === 'Apple Music') {
    // Apple Music 아이콘 경로. https://cdn.simpleicons.org/applemusic
    return (
      <Svg width={size} height={size} viewBox="0 0 24 24">
        <Path fill="#FA243C" d="M23.994 6.124a9.23 9.23 0 00-.24-2.19c-.317-1.31-1.062-2.31-2.18-3.043a5.022 5.022 0 00-1.877-.726 10.496 10.496 0 00-1.564-.15c-.04-.003-.083-.01-.124-.013H5.986c-.152.01-.303.017-.455.026-.747.043-1.49.123-2.193.4-1.336.53-2.3 1.452-2.865 2.78-.192.448-.292.925-.363 1.408-.056.392-.088.785-.1 1.18 0 .032-.007.062-.01.093v12.223c.01.14.017.283.027.424.05.815.154 1.624.497 2.373.65 1.42 1.738 2.353 3.234 2.801.42.127.856.187 1.293.228.555.053 1.11.06 1.667.06h11.03a12.5 12.5 0 001.57-.1c.822-.106 1.596-.35 2.295-.81a5.046 5.046 0 001.88-2.207c.186-.42.293-.87.37-1.324.113-.675.138-1.358.137-2.04-.002-3.8 0-7.595-.003-11.393zm-6.423 3.99v5.712c0 .417-.058.827-.244 1.206-.29.59-.76.962-1.388 1.14-.35.1-.706.157-1.07.173-.95.045-1.773-.6-1.943-1.536a1.88 1.88 0 011.038-2.022c.323-.16.67-.25 1.018-.324.378-.082.758-.153 1.134-.24.274-.063.457-.23.51-.516a.904.904 0 00.02-.193c0-1.815 0-3.63-.002-5.443a.725.725 0 00-.026-.185c-.04-.15-.15-.243-.304-.234-.16.01-.318.035-.475.066-.76.15-1.52.303-2.28.456l-2.325.47-1.374.278c-.016.003-.032.01-.048.013-.277.077-.377.203-.39.49-.002.042 0 .086 0 .13-.002 2.602 0 5.204-.003 7.805 0 .42-.047.836-.215 1.227-.278.64-.77 1.04-1.434 1.233-.35.1-.71.16-1.075.172-.96.036-1.755-.6-1.92-1.544-.14-.812.23-1.685 1.154-2.075.357-.15.73-.232 1.108-.31.287-.06.575-.116.86-.177.383-.083.583-.323.6-.714v-.15c0-2.96 0-5.922.002-8.882 0-.123.013-.25.042-.37.07-.285.273-.448.546-.518.255-.066.515-.112.774-.165.733-.15 1.466-.296 2.2-.444l2.27-.46c.67-.134 1.34-.27 2.01-.403.22-.043.442-.088.663-.106.31-.025.523.17.554.482.008.073.012.148.012.223.002 1.91.002 3.822 0 5.732z" />
      </Svg>
    );
  }
  if (brand === 'YouTube') {
    return (
      <Svg width={size} height={size} viewBox="0 0 24 24">
        <Path d="M23.498 6.186a3.016 3.016 0 0 0-2.122-2.136C19.505 3.545 12 3.545 12 3.545s-7.505 0-9.377.505A3.017 3.017 0 0 0 .502 6.186C0 8.07 0 12 0 12s0 3.93.502 5.814a3.016 3.016 0 0 0 2.122 2.136c1.871.505 9.376.505 9.376.505s7.505 0 9.377-.505a3.015 3.015 0 0 0 2.122-2.136C24 15.93 24 12 24 12s0-3.93-.502-5.814z" fill="#FF0033" />
        <Path d="M9.545 8.432v7.136L15.818 12z" fill="#FFFFFF" />
      </Svg>
    );
  }
  if (brand === 'Melon') {
    return (
      <Svg width={size} height={size} viewBox="0 0 24 24" fill="none">
        <Circle cx={10} cy={14} r={7} stroke="#00CD3C" strokeWidth={4} />
        <Circle cx={20} cy={4} r={3} fill="#00CD3C" />
      </Svg>
    );
  }
  return (
    <Svg width={size} height={size} viewBox="0 0 24 24" fill="none">
      <Rect x={2} y={2} width={20} height={20} rx={5} stroke={colors.peachPrimary} strokeWidth={2.3} />
      <Circle cx={12} cy={12} r={4.2} stroke={colors.peachPrimary} strokeWidth={2.3} />
      <Circle cx={18} cy={6} r={1.3} fill={colors.peachPrimary} />
    </Svg>
  );
};

// 공식 채널의 공개 영상 목록. 2026-11-09 확인, 영상 목록 API 연동 시 교체한다.
const CHANNEL_VIDEOS = [
  { id: 'szWLX0z7eDk', title: '사랑의 핑크 빔 (Komi Solo) · Official Lyric Video (Minipeach ver.)' },
  { id: 'Fo5tAfZkV6w', title: '사랑의 핑크 빔 (Komi Solo) · Official Lyric Video' },
  { id: '3nzz-mGpaL4', title: '사랑의 핑크 빔 (Komi Solo) · Official Lyric Video Teaser' },
  { id: 'k9VBTycamFY', title: '너에게 닿는 계절 (Niah Solo) · Official Lyric Video (Minipeach ver.)' },
  { id: 'kuFie2hothg', title: '너에게 닿는 계절 (Niah Solo) · Official MV' },
  { id: 'R1v1UiltqjA', title: '너에게 닿는 계절 (Niah Solo) · Official MV Teaser' },
  { id: 'es0rLoZ3Z4I', title: '이름 없는 밤 (Ayaa Solo) · Official Lyric Video' },
  { id: 'eij_uboyVrs', title: '이름 없는 밤 (Ayaa Solo) · Official MV' },
  { id: 'p_Md5uAXZq4', title: '이름 없는 밤 (Ayaa Solo) · Official MV Teaser' },
  { id: '2Vctee7Z07I', title: '기억해 모두, 반짝거릴 내일을 · Official Lyric Video (Minipeach ver.)' },
  { id: 'R0tFd4w6ios', title: '기억해 모두, 반짝거릴 내일을 · Official MV' },
];

const GROUP_PHOTO = require('../../../assets/group/peach-girls.png');
const GROUP_LOGO = require('../../../assets/group/peach-girls-logo.png');
// 첨부된 그룹 소개 자료의 임시 표시값. 그룹 정보 API 연동 시 교체한다.
const GROUP_DETAILS = [
  { label: '데뷔', value: '2025.12.01' },
  { label: '유형', value: '그룹' },
  { label: '소속사', value: '피치파이브' },
];
const DEBUT_RELEASE = {
  title: '기억해 모두, 반짝거릴 내일을',
  url: 'https://youtu.be/R0tFd4w6ios?si=wfuSg0-fNxa8hcd4',
};
const WELCOME_POST = {
  image: require('../../../assets/group/peachtalk-welcome.png'),
  author: '피치걸스',
  title: '피치톡에 오신 걸 환영해요!',
  body: '우리의 일상이 조금 더 가까워지는 곳, 피치톡에 오신 여러분을 환영해요.\n멤버들과 이야기하고 새로운 소식도 함께 만나보세요. 댓글로 첫인사를 남겨주세요!',
};

export const PeachGirlsScreen: React.FC = () => {
  const { characters, user } = useApp();
  const navigation = useNavigation();
  const characterNavigation = useStackNavigation<NativeStackNavigationProp<CharacterStackParamList>>();
  const { width, fontScale } = useWindowDimensions();
  const insets = useSafeAreaInsets();
  const memberSize = Math.min(112, Math.max(0, (width - 68) / 3));
  const [selectedTab, setSelectedTab] = useState<typeof CHANNEL_TABS[number]>('Artist');
  const scrollRef = useRef<ScrollView>(null);
  const scrollOffset = useRef(0);
  const heroHeight = useRef(300);
  const [tabsPinned, setTabsPinned] = useState(false);
  const [tabBarHeight, setTabBarHeight] = useState(50);
  // 게시글 API 연동 전 화면 내에서만 사용하는 찜·댓글 상태.
  const [isBookmarked, setIsBookmarked] = useState(false);
  const [isPostImageVisible, setIsPostImageVisible] = useState(false);
  const [commentsVisible, setCommentsVisible] = useState(false);
  const [commentDraft, setCommentDraft] = useState('');
  const [comments, setComments] = useState<{ id: number; author: string; avatarImageUri?: string | null; text: string }[]>([]);

  const submitComment = () => {
    const text = commentDraft.trim();
    if (!text) return;
    setComments((previous) => [...previous, {
      id: previous.length + 1, author: user.name || '사용자', avatarImageUri: user.avatarImageUri, text,
    }]);
    setCommentDraft('');
    Keyboard.dismiss();
  };

  const openLink = async (url: string) => {
    try {
      await Linking.openURL(url);
    } catch {
      showNotice('링크를 열 수 없습니다. 잠시 후 다시 시도해주세요.', { kind: 'error' });
    }
  };

  // 고정 탭은 세로 스크롤 밖에서 터치를 받아 스크롤·관성 이동 중에도 선택할 수 있다.
  const tabBar = (
    <View style={styles.tabBar} accessibilityRole="tablist"
      onLayout={({ nativeEvent }) => setTabBarHeight(nativeEvent.layout.height)}>
      <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={styles.tabTrack}
        keyboardShouldPersistTaps="always">
        {CHANNEL_TABS.map((tab) => (
          <TouchableOpacity key={tab}
            style={[styles.tab, selectedTab === tab && styles.selectedTab]}
            onPress={() => {
              Keyboard.dismiss();
              scrollRef.current?.scrollTo({ y: Math.min(scrollOffset.current, heroHeight.current), animated: false });
              setSelectedTab(tab);
            }}
            accessibilityRole="tab" accessibilityLabel={tab}
            accessibilityState={{ selected: selectedTab === tab }}>
            <Text style={[styles.tabText, selectedTab === tab && styles.selectedTabText]}>{tab}</Text>
          </TouchableOpacity>
        ))}
      </ScrollView>
    </View>
  );

  return (
    <KeyboardScreen style={styles.container}>
      <AppHeader title="피치걸스" onBack={() => characterNavigation.goBack()} />
      <View style={styles.channelContent}>
        <ScrollView ref={scrollRef} contentContainerStyle={styles.content} showsVerticalScrollIndicator={false}
          scrollEventThrottle={16} onScroll={({ nativeEvent }) => {
            scrollOffset.current = Math.max(0, nativeEvent.contentOffset.y);
            setTabsPinned(scrollOffset.current >= heroHeight.current);
          }} keyboardShouldPersistTaps="handled" keyboardDismissMode="on-drag">
          <ImageBackground
            source={GROUP_PHOTO}
            style={styles.hero}
            onLayout={({ nativeEvent }) => { heroHeight.current = nativeEvent.layout.height; }}
            imageStyle={styles.heroImage}
            resizeMode="cover"
          >
            <View style={styles.heroShade} />
            <Image source={GROUP_LOGO} style={styles.heroLogo} resizeMode="contain" accessibilityRole="image" accessibilityLabel="피치걸스 로고" />
          </ImageBackground>

          {tabsPinned ? <View style={{ height: tabBarHeight }} /> : tabBar}

          {selectedTab === 'Artist' && <View style={styles.section}>
            <Text style={styles.sectionTitle}>상세정보</Text>
            <View style={styles.details}>
              {GROUP_DETAILS.slice(0, 1).map((detail) => <View key={detail.label} style={styles.detailRow}>
                <Text style={styles.detailLabel}>{detail.label}</Text>
                <Text style={styles.detailValue}>{detail.value}</Text>
              </View>)}
              <View style={styles.detailRow}>
                <Text style={styles.detailLabel}>데뷔곡</Text>
                <TouchableOpacity style={styles.debutSong} onPress={() => openLink(DEBUT_RELEASE.url)}
                  hitSlop={{ top: 11, bottom: 11 }}
                  accessibilityRole="link" accessibilityLabel="유튜브에서 데뷔곡 보기">
                  <Text style={styles.detailValue}>{DEBUT_RELEASE.title}</Text>
                  <Icon name="link" size={styles.detailValue.fontSize * fontScale} color={colors.textPrimary} />
                </TouchableOpacity>
              </View>
              {GROUP_DETAILS.slice(1).map((detail) => <View key={detail.label} style={styles.detailRow}>
                <Text style={styles.detailLabel}>{detail.label}</Text>
                <Text style={styles.detailValue}>{detail.value}</Text>
              </View>)}
            </View>
            <View style={styles.groupIntroduction}>
              <Text style={styles.description}>
                음악으로 마음을 전하는 17살 3인조 걸그룹, 피치걸스.
                {'\n'}우정과 꿈을 나누며 함께 성장해요.
              </Text>
            </View>
            <Text style={[styles.sectionTitle, styles.membersTitle]}>멤버</Text>
            <ScrollView horizontal showsHorizontalScrollIndicator={false} style={styles.memberScroll}
              contentContainerStyle={styles.members} accessibilityLabel="멤버 목록">
              {/* 피치걸스 그룹 캐릭터만. 관리자가 새로 등록한 다른 그룹 캐릭터는 멤버로 보이지 않는다 */}
              {characters.filter((character) => isGroupMember(character, PEACH_GIRLS_GROUP_CODE)).map((character) => (
                <TouchableOpacity
                  key={character.id}
                  style={[styles.member, { width: memberSize }]}
                  onPress={() => navigation.navigate('CharacterProfile', { characterId: character.id })}
                  accessibilityRole="button"
                  accessibilityLabel={`${character.name} 프로필 보기`}
                >
                  <Avatar
                    size={memberSize}
                    name={character.name}
                    imageUrl={character.profileImageUrl}
                    textColor={character.themeColor}
                  />
                  <Text style={styles.memberName}>{character.englishName ? `${character.name}(${character.englishName})` : character.name}</Text>
                </TouchableOpacity>
              ))}
            </ScrollView>
          </View>}

          {selectedTab === 'Video' && <View style={styles.section}>
            <Text style={styles.sectionTitle}>영상</Text>
            {CHANNEL_VIDEOS.map((video) => (
              <TouchableOpacity
                key={video.id}
                style={styles.videoPreview}
                onPress={() => openLink(`https://www.youtube.com/watch?v=${video.id}`)}
                accessibilityRole="link"
                accessibilityLabel={`${video.title} 영상 보기`}
              >
                <View style={styles.thumbnailWrap}>
                  <Image source={{ uri: `https://i.ytimg.com/vi/${video.id}/maxresdefault.jpg` }} style={styles.thumbnail} resizeMode="cover" />
                  <View style={styles.videoPlatform} pointerEvents="none">
                    <SocialLogo brand="YouTube" />
                  </View>
                </View>
                <Text style={styles.videoTitle} numberOfLines={2}>{video.title}</Text>
              </TouchableOpacity>
            ))}
          </View>}

          {selectedTab === 'Media' && <View style={[styles.section, styles.mediaSection]}>
            <View style={styles.socialLinks}>
              {SOCIAL_LINKS.map((link) => (
                <TouchableOpacity
                  key={link.label}
                  style={styles.socialButton}
                  onPress={() => openLink(link.url)}
                  accessibilityRole="link"
                  accessibilityLabel={`${link.label} 열기`}
                >
                  <SocialLogo brand={link.label} size={28} />
                </TouchableOpacity>
              ))}
            </View>
            <Text style={[styles.sectionTitle, styles.postsTitle]}>게시글</Text>
            <View style={styles.post}>
              <View style={styles.postHeader}>
                <Avatar size={42} name={WELCOME_POST.author} imageSource={GROUP_PHOTO} />
                <View style={styles.authorDetails}>
                  <Text style={styles.authorName}>{WELCOME_POST.author}</Text>
                  <Text style={styles.authorLabel}>공식 채널</Text>
                </View>
              </View>
              <Text style={styles.postTitle}>{WELCOME_POST.title}</Text>
              <Text style={styles.postText}>{WELCOME_POST.body}</Text>
              <TouchableOpacity style={styles.postImageFrame}
                onPress={() => { Keyboard.dismiss(); setIsPostImageVisible(true); }}
                activeOpacity={0.9} accessibilityRole="button" accessibilityLabel="게시글 이미지 확대 보기">
                <Image source={WELCOME_POST.image} style={styles.postImage} resizeMode="contain" accessibilityLabel="피치걸스 단체사진" />
              </TouchableOpacity>
              <View style={styles.postActions}>
                <TouchableOpacity style={styles.postAction}
                  onPress={() => setIsBookmarked((previous) => !previous)}
                  accessibilityRole="button" accessibilityLabel="좋아요" accessibilityState={{ selected: isBookmarked }}>
                  <Heart size={22} color={isBookmarked ? colors.peachPrimary : colors.textSecondary} fill={isBookmarked ? colors.peachPrimary : 'none'} />
                  <Text style={styles.postActionText}>좋아요</Text>
                </TouchableOpacity>
                <TouchableOpacity style={styles.postAction} onPress={() => setCommentsVisible((visible) => !visible)}
                  accessibilityRole="button" accessibilityLabel="댓글" accessibilityState={{ expanded: commentsVisible }}>
                  <Icon name="chat" size={20} color={commentsVisible ? colors.peachPrimary : colors.textSecondary} />
                  <Text style={styles.postActionText}>댓글 {comments.length}</Text>
                </TouchableOpacity>
              </View>
              {commentsVisible && <View style={styles.comments}>
                {comments.length === 0 && <Text style={styles.emptyComments}>첫 번째 인사를 남겨주세요.</Text>}
                {comments.map((comment) => <View key={comment.id} style={styles.comment}>
                  <Avatar size={30} name={comment.author} imageUrl={comment.avatarImageUri} isUserPlaceholder />
                  <View style={styles.commentBody}>
                    <Text style={styles.commentAuthor}>{comment.author}</Text>
                    <Text preserveEmoji style={styles.commentText}>{comment.text}</Text>
                  </View>
                </View>)}
                <View style={styles.commentComposer}>
                  <TextInput style={styles.commentInput} value={commentDraft} onChangeText={setCommentDraft}
                    placeholder="댓글을 입력하세요" placeholderTextColor={colors.textMuted} multiline accessibilityLabel="댓글 입력" />
                  <TouchableOpacity style={styles.commentSubmit} onPress={submitComment} disabled={!commentDraft.trim()}
                    accessibilityRole="button" accessibilityLabel="댓글 등록" accessibilityState={{ disabled: !commentDraft.trim() }}>
                    <Icon name="send" size={20} color={commentDraft.trim() ? colors.peachPrimary : colors.textMuted} />
                  </TouchableOpacity>
                </View>
              </View>}
            </View>
          </View>}
        </ScrollView>
        {tabsPinned && <View style={styles.pinnedTabBar}>{tabBar}</View>}
      </View>
      {isPostImageVisible && (
        <Modal visible transparent animationType="fade" statusBarTranslucent navigationBarTranslucent
          onRequestClose={() => setIsPostImageVisible(false)}>
          <View style={[styles.imageViewer, { paddingTop: insets.top, paddingBottom: insets.bottom }]}
            accessibilityViewIsModal onAccessibilityEscape={() => setIsPostImageVisible(false)}>
            <View style={styles.imageViewerHeader}>
              <TouchableOpacity style={styles.imageViewerClose} onPress={() => setIsPostImageVisible(false)}
                accessibilityRole="button" accessibilityLabel="확대 이미지 닫기">
                <Icon name="close" size={28} color={colors.white} />
              </TouchableOpacity>
            </View>
            <Image source={WELCOME_POST.image} style={styles.expandedPostImage} resizeMode="contain"
              accessibilityLabel="확대한 피치걸스 단체사진" />
          </View>
        </Modal>
      )}
    </KeyboardScreen>
  );
};

const styles = StyleSheet.create({
  container: { flex: 1, backgroundColor: colors.background },
  channelContent: { flex: 1 },
  pinnedTabBar: { position: 'absolute', top: 0, left: 0, right: 0, zIndex: 1, elevation: 1 },
  content: { paddingBottom: 36 },
  hero: { height: 300, justifyContent: 'flex-end', backgroundColor: '#22242A' },
  heroImage: { width: '100%' },
  heroShade: { ...StyleSheet.absoluteFill, backgroundColor: 'rgba(0, 0, 0, 0.28)' },
  heroLogo: { width: 132, height: 100, marginLeft: 24, marginBottom: 26 },
  tabBar: { flexDirection: 'row', backgroundColor: colors.background, borderBottomWidth: StyleSheet.hairlineWidth, borderBottomColor: colors.borderLight },
  tabTrack: { flexGrow: 1, flexDirection: 'row' },
  tab: { flex: 1, minWidth: 96, minHeight: 50, alignItems: 'center', justifyContent: 'center', paddingVertical: 12, borderBottomWidth: 3, borderBottomColor: 'transparent' },
  selectedTab: { borderBottomColor: colors.peachPrimary },
  tabText: { fontSize: 16, fontWeight: '600', color: colors.textSecondary },
  selectedTabText: { color: colors.peachPrimary, fontWeight: '700' },
  section: { paddingHorizontal: 22, paddingTop: 28 },
  mediaSection: { paddingTop: 12 },
  sectionTitle: { color: colors.textPrimary, fontSize: 21, fontWeight: '700' },
  details: { marginTop: 20, gap: 16 },
  detailRow: { flexDirection: 'row', alignItems: 'center', gap: 14 },
  detailLabel: { width: 72, color: colors.textSecondary, fontSize: 15, lineHeight: 23 },
  detailValue: { flexShrink: 1, color: colors.textPrimary, fontSize: 15, lineHeight: 23 },
  debutSong: { flex: 1, minWidth: 0, flexDirection: 'row', alignItems: 'center', gap: 4 },
  groupIntroduction: { marginTop: 24 },
  description: { color: colors.textSecondary, fontSize: 14, lineHeight: 22 },
  membersTitle: { marginTop: 42 },
  memberScroll: { marginTop: 20 },
  members: { flexGrow: 1, flexDirection: 'row', justifyContent: 'space-around', gap: 12 },
  member: { flexShrink: 0, alignItems: 'center' },
  memberName: { color: colors.textPrimary, fontSize: fontSize.title, lineHeight: 26, textAlign: 'center', marginTop: 12 },
  socialLinks: { flexDirection: 'row', flexWrap: 'nowrap', gap: 4 },
  socialButton: {
    flex: 1, minWidth: 0, minHeight: 54, alignItems: 'center', justifyContent: 'center',
    paddingHorizontal: 4, paddingVertical: 10,
  },
  videoPreview: { marginTop: 18 },
  thumbnailWrap: { aspectRatio: 16 / 9, borderRadius: 12, overflow: 'hidden', backgroundColor: colors.backgroundTertiary },
  thumbnail: { ...StyleSheet.absoluteFill, width: '100%', height: '100%' },
  videoTitle: { color: colors.textPrimary, fontSize: 15, fontWeight: '600', lineHeight: 21, marginTop: 10 },
  videoPlatform: { position: 'absolute', bottom: 8, right: 8 },
  postsTitle: { marginTop: 12 },
  post: { marginTop: 14, padding: 16, borderRadius: 18, backgroundColor: colors.card },
  postHeader: { flexDirection: 'row', alignItems: 'center', gap: 10 },
  authorDetails: { flex: 1 },
  authorName: { color: colors.textPrimary, fontSize: 15, fontWeight: '700' },
  authorLabel: { color: colors.textMuted, fontSize: 12, marginTop: 3 },
  postTitle: { color: colors.textPrimary, fontSize: 18, fontWeight: '700', marginTop: 16 },
  postText: { color: colors.textSecondary, fontSize: 14, lineHeight: 22, marginTop: 10 },
  postImageFrame: { width: '100%', aspectRatio: 1122 / 1220, flexShrink: 0, marginTop: 16 },
  postImage: { ...StyleSheet.absoluteFill, width: '100%', height: '100%', borderRadius: 12 },
  imageViewer: { flex: 1, backgroundColor: '#000000' },
  imageViewerHeader: { alignItems: 'flex-end', paddingHorizontal: 12, paddingVertical: 8 },
  imageViewerClose: { width: 44, height: 44, alignItems: 'center', justifyContent: 'center' },
  expandedPostImage: { flex: 1, width: '100%', minHeight: 0 },
  postActions: { flexDirection: 'row', flexWrap: 'wrap', marginTop: 12, gap: 8 },
  postAction: { flexGrow: 1, flexDirection: 'row', alignItems: 'center', justifyContent: 'center', gap: 5, minHeight: 44 },
  postActionText: { color: colors.textSecondary, fontSize: 12 },
  comments: { marginTop: 8, paddingTop: 12, borderTopWidth: StyleSheet.hairlineWidth, borderTopColor: colors.borderLight },
  emptyComments: { color: colors.textMuted, fontSize: 13, marginBottom: 12 },
  comment: { flexDirection: 'row', gap: 8, marginBottom: 14 },
  commentBody: { flex: 1 },
  commentAuthor: { color: colors.textPrimary, fontSize: 12, fontWeight: '600' },
  commentText: { color: colors.textPrimary, fontSize: 14, lineHeight: 21, marginTop: 4 },
  commentComposer: { flexDirection: 'row', alignItems: 'center', borderRadius: 12, backgroundColor: colors.background },
  commentInput: { flex: 1, minWidth: 0, minHeight: 44, maxHeight: 100, paddingHorizontal: 12, paddingVertical: 10, color: colors.textPrimary, fontSize: 14 },
  commentSubmit: { width: 44, minHeight: 44, alignItems: 'center', justifyContent: 'center' },
});

export default PeachGirlsScreen;
