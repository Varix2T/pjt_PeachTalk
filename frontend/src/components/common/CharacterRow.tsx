import { Text } from './AppText';
import React from 'react';
import { View, StyleSheet, TouchableOpacity } from 'react-native';
import { Character } from '../../types/character';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize, fontWeight } from '../../theme/typography';
import { Avatar } from './Avatar';
import { Icon } from './Icon';

interface CharacterRowProps {
  character: Character;
  onPress: () => void;
}

export const CharacterRow: React.FC<CharacterRowProps> = ({
  character,
  onPress,
}) => {
  return (
    <TouchableOpacity
      style={styles.container}
      onPress={onPress}
      activeOpacity={0.7}
      accessibilityRole="button"
      accessibilityLabel={`${character.name} 프로필 보기`}
    >
      <Avatar
        size={64}
        name={character.name}
        imageUrl={character.profileImageUrl}
        backgroundColor={colors.backgroundTertiary}
        textColor={character.themeColor}
      />

      <View style={styles.infoContainer}>
        <View style={styles.nameRow}>
          <Text style={styles.name}>{character.name}</Text>
          <Text style={styles.englishName}>{character.englishName}</Text>
        </View>
        <Text style={styles.shortBio} numberOfLines={1}>
          {character.shortBio}
        </Text>
      </View>

      <View style={styles.rightContainer}>
        <Icon name="chevron-right" size={18} color={colors.textMuted} />
      </View>
    </TouchableOpacity>
  );
};

const styles = StyleSheet.create({
  container: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingVertical: spacing.lg,
    paddingHorizontal: spacing.lg,
    backgroundColor: colors.background,
  },
  infoContainer: {
    flex: 1,
    marginLeft: spacing.md,
    justifyContent: 'center',
  },
  nameRow: {
    flexDirection: 'row',
    alignItems: 'center',
    flexWrap: 'wrap',
    marginBottom: spacing.xs,
  },
  name: {
    fontSize: fontSize.title,
    fontWeight: fontWeight.bold,
    color: colors.textPrimary,
  },
  englishName: {
    fontSize: fontSize.sm,
    color: colors.textSecondary,
    marginLeft: spacing.xs,
    fontWeight: fontWeight.medium,
  },
  shortBio: {
    fontSize: fontSize.sm,
    color: colors.textSecondary,
  },
  rightContainer: {
    marginLeft: spacing.sm,
  },
});

export default CharacterRow;
