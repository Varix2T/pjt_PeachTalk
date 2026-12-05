import { Text } from './AppText';
import React from 'react';
import {
  TouchableOpacity,
  StyleSheet,
  ActivityIndicator,
  ViewStyle,
  TextStyle,
  View,
} from 'react-native';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize, fontWeight } from '../../theme/typography';
import { Icon, IconName } from './Icon';

interface PrimaryButtonProps {
  title: string;
  onPress: () => void;
  variant?: 'primary' | 'outline' | 'secondary' | 'danger';
  size?: 'sm' | 'md' | 'lg';
  isLoading?: boolean;
  disabled?: boolean;
  icon?: IconName;
  style?: ViewStyle;
  textStyle?: TextStyle;
}

export const PrimaryButton: React.FC<PrimaryButtonProps> = ({
  title,
  onPress,
  variant = 'primary',
  size = 'md',
  isLoading = false,
  disabled = false,
  icon,
  style,
  textStyle,
}) => {
  const getContainerStyle = () => {
    switch (variant) {
      case 'outline':
        return styles.btnOutline;
      case 'secondary':
        return styles.btnSecondary;
      case 'danger':
        return styles.btnDanger;
      default:
        return styles.btnPrimary;
    }
  };

  const getTextStyle = () => {
    switch (variant) {
      case 'outline':
        return styles.textOutline;
      case 'secondary':
        return styles.textSecondary;
      case 'danger':
        return styles.textDanger;
      default:
        return styles.textPrimary;
    }
  };

  const getSizeStyle = () => {
    switch (size) {
      case 'sm':
        return styles.sizeSm;
      case 'lg':
        return styles.sizeLg;
      default:
        return styles.sizeMd;
    }
  };

  const iconColor =
    variant === 'primary' || variant === 'danger'
      ? '#FFFFFF'
      : variant === 'outline'
      ? colors.peachPrimary
      : colors.textPrimary;

  return (
    <TouchableOpacity
      style={[
        styles.baseButton,
        getContainerStyle(),
        getSizeStyle(),
        disabled && styles.btnDisabled,
        style,
      ]}
      onPress={onPress}
      disabled={disabled || isLoading}
      activeOpacity={0.8}
      accessibilityRole="button"
      accessibilityLabel={title}
    >
      {isLoading ? (
        <ActivityIndicator
          size="small"
          color={variant === 'primary' ? '#FFFFFF' : colors.peachPrimary}
        />
      ) : (
        <View style={styles.contentRow}>
          {icon && (
            <View style={styles.iconWrapper}>
              <Icon name={icon} size={18} color={iconColor} />
            </View>
          )}
          <Text style={[styles.baseText, getTextStyle(), textStyle]}>
            {title}
          </Text>
        </View>
      )}
    </TouchableOpacity>
  );
};

const styles = StyleSheet.create({
  baseButton: {
    borderRadius: 14,
    justifyContent: 'center',
    alignItems: 'center',
  },
  contentRow: {
    flexDirection: 'row',
    alignItems: 'center',
  },
  iconWrapper: {
    marginRight: spacing.xs + 2,
  },
  sizeSm: {
    paddingVertical: 8,
    paddingHorizontal: spacing.md,
  },
  sizeMd: {
    paddingVertical: 12,
    paddingHorizontal: spacing.xl,
  },
  sizeLg: {
    paddingVertical: 15,
    paddingHorizontal: spacing.xxl,
  },
  btnPrimary: {
    backgroundColor: colors.peachPrimary,
  },
  btnOutline: {
    backgroundColor: colors.background,
    borderWidth: 1,
    borderColor: colors.peachBorder,
  },
  btnSecondary: {
    backgroundColor: colors.backgroundSecondary,
  },
  btnDanger: {
    backgroundColor: colors.error,
  },
  btnDisabled: {
    opacity: 0.45,
  },
  baseText: {
    fontSize: fontSize.base,
    fontWeight: fontWeight.bold,
  },
  textPrimary: {
    color: '#FFFFFF',
  },
  textOutline: {
    color: colors.peachPrimary,
  },
  textSecondary: {
    color: colors.textPrimary,
  },
  textDanger: {
    color: '#FFFFFF',
  },
});

export default PrimaryButton;
