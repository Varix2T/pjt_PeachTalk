import { Text } from './AppText';
import React, { useState } from 'react';
import { View, StyleSheet, Image, ImageSourcePropType } from 'react-native';
import { Image as RemoteImage } from 'expo-image';
import { colors } from '../../theme/colors';
import { useAuthImageSource } from '../../state/useAuthImageSource';
import { Icon } from './Icon';

interface AvatarProps {
  size?: number;
  name?: string;
  imageUrl?: string | null;
  imageSource?: ImageSourcePropType;
  backgroundColor?: string;
  textColor?: string;
  showBadge?: boolean;
  badgeCount?: number;
  isUserPlaceholder?: boolean;
}

export const Avatar: React.FC<AvatarProps> = ({
  size = 48,
  name = '',
  imageUrl = null,
  imageSource,
  backgroundColor = colors.backgroundTertiary,
  textColor = colors.textPrimary,
  showBadge = false,
  badgeCount = 0,
  isUserPlaceholder = false,
}) => {
  const borderRadius = size / 2;
  const initial = name ? name.trim().charAt(0).toUpperCase() : '';
  // 서버 회원 이미지(/api/images/...)면 로그인 토큰이 붙는다 (S15P31C109-319). imageSource가 있으면 그쪽이 우선
  const remoteSource = useAuthImageSource(imageSource ? null : imageUrl);
  const source = imageSource || remoteSource;
  // 실패한 source를 기억해 기본 이미지로 바꾼다. 토큰이 재발급되면 source가 새 값이 되어 다시 시도한다
  const [failedSource, setFailedSource] = useState<typeof source>(undefined);
  const imageStyle = { width: size, height: size, borderRadius };

  return (
    <View style={[styles.container, { width: size, height: size }]}>
      <View
        style={[
          styles.circle,
          {
            width: size,
            height: size,
            borderRadius,
            backgroundColor: backgroundColor || colors.backgroundTertiary,
          },
        ]}
      >
        {imageSource && imageSource !== failedSource ? (
          <Image
            source={imageSource}
            style={imageStyle}
            resizeMode="cover"
            onError={() => setFailedSource(imageSource)}
          />
        ) : remoteSource && remoteSource !== failedSource ? (
          // 서버 주소 이미지는 expo-image로 그린다. react-native Image는 Expo Go Android에서 headers를 싣지 않는다
          <RemoteImage
            source={remoteSource}
            style={imageStyle}
            contentFit="cover"
            onError={() => setFailedSource(remoteSource)}
          />
        ) : isUserPlaceholder ? (
          <Icon name="user" size={size * 0.52} color="#FFFFFF" strokeWidth={1.8} />
        ) : (
          <Text
            style={[
              styles.initialText,
              {
                fontSize: size * 0.4,
                color: textColor || colors.textPrimary,
              },
            ]}
          >
            {initial}
          </Text>
        )}
      </View>

      {showBadge && badgeCount > 0 && (
        <View style={styles.badge}>
          <Text style={styles.badgeText}>
            {badgeCount > 99 ? '99+' : badgeCount}
          </Text>
        </View>
      )}
    </View>
  );
};

const styles = StyleSheet.create({
  container: {
    position: 'relative',
  },
  circle: {
    justifyContent: 'center',
    alignItems: 'center',
    overflow: 'hidden',
  },
  initialText: {
    fontWeight: '700',
  },
  badge: {
    position: 'absolute',
    top: -2,
    right: -2,
    backgroundColor: colors.peachPrimary,
    minWidth: 18,
    height: 18,
    borderRadius: 9,
    justifyContent: 'center',
    alignItems: 'center',
    paddingHorizontal: 4,
    borderWidth: 1.5,
    borderColor: '#FFFFFF',
  },
  badgeText: {
    color: '#FFFFFF',
    fontSize: 10,
    fontWeight: '700',
  },
});

export default Avatar;
