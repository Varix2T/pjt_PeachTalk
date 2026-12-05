import { Text } from './AppText';
import React from 'react';
import { View, StyleSheet, TouchableOpacity, type StyleProp, type ViewStyle } from 'react-native';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize, fontWeight } from '../../theme/typography';
import { Icon, IconName } from './Icon';

interface HeaderAction {
  icon?: IconName;
  text?: string;
  onPress: () => void;
  color?: string;
  accessibilityLabel?: string;
  // true면 누를 수 없고 흐리게 보인다 (예: 입력이 틀렸거나 저장 중일 때)
  disabled?: boolean;
}

interface AppHeaderProps {
  title?: string;
  titleAccessory?: React.ReactNode;
  subtitle?: string;
  subtitleColor?: string;
  leading?: React.ReactNode;
  onBack?: () => void;
  rightActions?: HeaderAction[];
  backgroundColor?: string;
  textColor?: string;
  transparent?: boolean;
  compact?: boolean;
  borderBottom?: boolean;
  style?: StyleProp<ViewStyle>;
}

export const AppHeader: React.FC<AppHeaderProps> = ({
  title,
  titleAccessory,
  subtitle,
  subtitleColor = colors.textSecondary,
  leading,
  onBack,
  rightActions = [],
  backgroundColor = colors.background,
  textColor = colors.textPrimary,
  transparent = false,
  compact = false,
  borderBottom = false,
  style,
}) => {
  return (
    <View
      style={[
        styles.container,
        compact && styles.containerCompact,
        {
          backgroundColor: transparent ? 'transparent' : backgroundColor,
          borderBottomColor: transparent ? 'transparent' : colors.borderLight,
          borderBottomWidth: borderBottom ? StyleSheet.hairlineWidth : 0,
        },
        style,
      ]}
    >
      <View style={styles.leftContainer}>
        {onBack && (
          <TouchableOpacity
            style={styles.iconButton}
            onPress={onBack}
            activeOpacity={0.7}
            accessibilityLabel="뒤로가기"
            accessibilityRole="button"
          >
            <Icon name="back" size={compact ? 22 : 26} color={colors.textSecondary} />
          </TouchableOpacity>
        )}
        {leading && <View style={styles.leading}>{leading}</View>}
        {title && (
          <View style={styles.titleContainer}>
            <View style={styles.titleRow}>
              <Text
                style={[styles.title, { color: textColor }]}
                numberOfLines={1}
              >
                {title}
              </Text>
              {titleAccessory}
            </View>
            {subtitle && (
              <Text style={[styles.subtitle, { color: subtitleColor }]} numberOfLines={1}>
                {subtitle}
              </Text>
            )}
          </View>
        )}
      </View>

      <View style={styles.rightContainer}>
        {rightActions.map((action, idx) => (
          <TouchableOpacity
            key={idx}
            style={[styles.actionButton, action.disabled && styles.actionDisabled]}
            onPress={action.onPress}
            disabled={action.disabled}
            activeOpacity={0.7}
            accessibilityLabel={action.accessibilityLabel || action.text || '동작'}
            accessibilityRole="button"
            accessibilityState={{ disabled: !!action.disabled }}
          >
            {action.icon && (
              <Icon
                name={action.icon}
                size={compact ? 20 : 22}
                color={action.color || textColor}
              />
            )}
            {action.text && (
              <Text
                style={[
                  styles.actionText,
                  compact && styles.actionTextCompact,
                  { color: action.color || colors.peachPrimary },
                ]}
              >
                {action.text}
              </Text>
            )}
          </TouchableOpacity>
        ))}
      </View>
    </View>
  );
};

const styles = StyleSheet.create({
  container: {
    minHeight: 52,
    paddingVertical: spacing.xs,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: spacing.lg,
  },
  containerCompact: { minHeight: 48, paddingVertical: spacing.xxs },
  leftContainer: {
    flexDirection: 'row',
    alignItems: 'center',
    flex: 1,
    minWidth: 0,
  },
  iconButton: {
    width: 40,
    minHeight: 44,
    alignItems: 'center',
    justifyContent: 'center',
    marginRight: spacing.sm,
    marginLeft: -spacing.xs,
  },
  titleContainer: {
    flex: 1,
    minWidth: 0,
    justifyContent: 'center',
  },
  leading: { marginRight: spacing.sm },
  titleRow: { flexDirection: 'row', alignItems: 'center' },
  title: {
    textAlign: 'left',
    flexShrink: 1,
    fontSize: fontSize.title,
    fontWeight: fontWeight.bold,
    letterSpacing: -0.3,
  },
  subtitle: {
    textAlign: 'left',
    fontSize: fontSize.caption,
    color: colors.textSecondary,
    marginTop: 1,
  },
  rightContainer: {
    flexDirection: 'row',
    alignItems: 'center',
  },
  actionButton: {
    minWidth: 36,
    minHeight: 44,
    alignItems: 'center',
    justifyContent: 'center',
    flexDirection: 'row',
    gap: 4,
    marginLeft: spacing.sm,
  },
  actionDisabled: { opacity: 0.45 },
  actionText: {
    fontSize: fontSize.base,
    fontWeight: fontWeight.semibold,
  },
  actionTextCompact: { fontSize: fontSize.sm },
});

export default AppHeader;
