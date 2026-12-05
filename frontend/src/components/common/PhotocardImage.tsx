import React, { useState } from 'react';
import { StyleProp, StyleSheet, View, ViewStyle } from 'react-native';
import { Image as RemoteImage, type ImageContentFit } from 'expo-image';
import type { Photocard } from '../../types/photocard';
import { colors } from '../../theme/colors';
import { useAuthImageSource } from '../../state/useAuthImageSource';
import { Icon } from './Icon';

interface PhotocardImageProps {
  card: Photocard;
  style?: StyleProp<ViewStyle>;
  contentFit?: ImageContentFit;
}

// 포토카드 사진 한 장 (S15P31C109-382)
// 포토카드는 비공개 S3에 있어 서버 이미지 조회 API(/api/images/photocards/...)로만 받는다.
// 캐릭터 사진처럼 로그인 토큰을 붙이고(useAuthImageSource) expo-image로 그린다 (CharacterImage 설명 참고)
// 불러오지 못하면 사진 아이콘을 보여 준다. 토큰이 재발급되면 source가 새 값이 되어 다시 시도한다
export const PhotocardImage: React.FC<PhotocardImageProps> = ({ card, style, contentFit = 'cover' }) => {
  const source = useAuthImageSource(card.imageUrl);
  const [failed, setFailed] = useState<typeof source>(undefined);
  const show = !!source && source !== failed;

  return (
    <View style={[styles.container, style]} accessible accessibilityRole="image" accessibilityLabel={`${card.gradeName} 포토카드`}>
      {show ? (
        <RemoteImage source={source} style={StyleSheet.absoluteFill} contentFit={contentFit} accessible={false}
          onError={() => setFailed(source)} />
      ) : (
        <Icon name="image" size={28} color={colors.textDisabled} />
      )}
    </View>
  );
};

const styles = StyleSheet.create({
  container: {
    overflow: 'hidden',
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: colors.backgroundSecondary,
  },
});
