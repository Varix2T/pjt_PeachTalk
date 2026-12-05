import { Text } from './AppText';
import React, { useState } from 'react';
import { Image, ImageResizeMode, ImageSourcePropType, StyleProp, StyleSheet, View, ViewStyle } from 'react-native';
import { Image as RemoteImage, type ImageContentFit } from 'expo-image';
import type { Character } from '../../types/character';
import { colors } from '../../theme/colors';
import { useAuthImageSource } from '../../state/useAuthImageSource';

interface CharacterImageProps {
  character: Character;
  // 그릴 서버 사진 주소. 넘기지 않으면 대표 사진(profileImageUrl, 갤러리 1순위)을 쓴다
  // null을 넘기면 서버 사진 없이 fallbackSource(앱 안 사진)나 이름 첫 글자를 보여 준다
  imageUrl?: string | null;
  style?: StyleProp<ViewStyle>;
  resizeMode?: ImageResizeMode;
  imageScale?: number;
  accessibilityLabel?: string;
  fallbackSource?: ImageSourcePropType;
}

// react-native Image의 resizeMode를 expo-image의 contentFit으로 옮긴다
const CONTENT_FIT: Record<ImageResizeMode, ImageContentFit> = {
  cover: 'cover',
  contain: 'contain',
  stretch: 'fill',
  center: 'scale-down',
  repeat: 'cover',
  none: 'none',
};

// 프로필·채널·시네마 화면에서 공유한다.
// 캐릭터 사진은 비공개 S3에 있어 서버 이미지 조회 API(/api/images/...)로만 받는다 (S15P31C109-359·360)
// 그래서 Avatar와 같이 로그인 토큰을 붙이고(useAuthImageSource) expo-image로 그린다.
// react-native Image는 Expo Go Android에서 headers를 싣지 않아 401이 난다 (useAuthImageSource 설명 참고)
// 서버 사진이 실패하면 fallbackSource(앱 안 사진), 그것도 없으면 이름 첫 글자를 보여 준다
export const CharacterImage: React.FC<CharacterImageProps> = ({
  character, imageUrl, style, resizeMode = 'cover', imageScale = 1, accessibilityLabel, fallbackSource,
}) => {
  const remoteSource = useAuthImageSource(imageUrl === undefined ? character.profileImageUrl : imageUrl);
  // 실패한 source를 기억해 다음 후보로 넘어간다. 토큰이 재발급되면 remoteSource가 새 값이 되어 다시 시도한다
  const [failedRemote, setFailedRemote] = useState<typeof remoteSource>(undefined);
  const [failedFallback, setFailedFallback] = useState<ImageSourcePropType | null>(null);
  const showRemote = !!remoteSource && remoteSource !== failedRemote;
  const localSource = fallbackSource && fallbackSource !== failedFallback ? fallbackSource : undefined;
  const imageStyle = [StyleSheet.absoluteFill, { width: '100%' as const, height: '100%' as const, transform: [{ scale: imageScale }] }];

  return (
    <View style={[styles.container, style]} accessible accessibilityRole="image" accessibilityLabel={accessibilityLabel || `${character.name} 대표 사진`}>
      {showRemote ? (
        <RemoteImage source={remoteSource} style={imageStyle} contentFit={CONTENT_FIT[resizeMode]} accessible={false}
          onError={() => setFailedRemote(remoteSource)} />
      ) : localSource ? (
        <Image source={localSource} style={imageStyle} resizeMode={resizeMode} accessible={false}
          onError={() => setFailedFallback(localSource)} />
      ) : (
        <Text style={[styles.initial, { color: character.themeColor }]}>{character.name.trim().charAt(0)}</Text>
      )}
    </View>
  );
};

const styles = StyleSheet.create({
  container: { overflow: 'hidden', alignItems: 'center', justifyContent: 'center', backgroundColor: colors.backgroundTertiary },
  initial: { fontSize: 32, fontWeight: '700' },
});
