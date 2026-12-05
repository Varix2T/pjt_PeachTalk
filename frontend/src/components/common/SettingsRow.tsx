import { Text } from './AppText';
import React from 'react';
import { View, StyleSheet, TouchableOpacity, Switch, ActivityIndicator, type ViewStyle, type TextStyle } from 'react-native';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize, fontWeight } from '../../theme/typography';
import { Icon, IconName } from './Icon';

interface SettingsRowProps {
  label: string;
  subLabel?: string;
  valueText?: string;
  icon?: IconName;
  onPress?: () => void;
  showChevron?: boolean;
  hasSwitch?: boolean;
  switchValue?: boolean;
  switchLoading?: boolean;
  onSwitchChange?: (val: boolean) => void;
  isDestructive?: boolean;
  borderBottom?: boolean;
  disabled?: boolean;
  style?: ViewStyle;
  labelStyle?: TextStyle;
  subLabelStyle?: TextStyle;
  valueTextStyle?: TextStyle;
}

export const SettingsRow: React.FC<SettingsRowProps> = ({
  label,
  subLabel,
  valueText,
  icon,
  onPress,
  showChevron = true,
  hasSwitch = false,
  switchValue = false,
  switchLoading = false,
  onSwitchChange,
  isDestructive = false,
  borderBottom = true,
  disabled = false,
  style,
  labelStyle,
  subLabelStyle,
  valueTextStyle,
}) => {
  const content = (
    <View style={[styles.container, borderBottom && styles.borderBottom, style]}>
      <View style={styles.left}>
        {icon && (
          <View style={styles.iconWrapper}>
            <Icon
              name={icon}
              size={18}
              color={isDestructive ? colors.error : colors.textSecondary}
            />
          </View>
        )}
        <View style={styles.labelWrapper}>
          <Text
            style={[
              styles.label,
              labelStyle,
              isDestructive && styles.destructiveText,
            ]}
          >
            {label}
          </Text>
          {subLabel && <Text style={[styles.subLabel, subLabelStyle]}>{subLabel}</Text>}
        </View>
      </View>

      <View style={[styles.right, hasSwitch && styles.switchControl]}>
        {valueText && <Text style={[styles.valueText, valueTextStyle]}>{valueText}</Text>}

        {hasSwitch ? switchLoading ? (
          <ActivityIndicator size="small" color={colors.peachPrimary}
            accessibilityLabel={`${label} 불러오는 중`} />
        ) : (
          <Switch
            value={switchValue}
            onValueChange={onSwitchChange}
            disabled={disabled}
            trackColor={{ false: colors.borderMedium, true: colors.peachPrimary }}
            thumbColor={'#FFFFFF'}
          />
        ) : showChevron ? (
          <Icon name="chevron-right" size={18} color={colors.textMuted} />
        ) : null}
      </View>
    </View>
  );

  if (onPress && !hasSwitch) {
    return (
      <TouchableOpacity
        onPress={onPress}
        disabled={disabled}
        activeOpacity={0.65}
        accessibilityRole="button"
        accessibilityLabel={label}
      >
        {content}
      </TouchableOpacity>
    );
  }

  return content;
};

const styles = StyleSheet.create({
  container: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingVertical: 14,
    paddingHorizontal: spacing.lg,
    backgroundColor: colors.card,
  },
  borderBottom: {
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: colors.borderLight,
  },
  left: {
    flexDirection: 'row',
    alignItems: 'center',
    flex: 1,
  },
  iconWrapper: {
    marginRight: spacing.md,
  },
  labelWrapper: {
    flex: 1,
  },
  label: {
    fontSize: fontSize.base,
    color: colors.textPrimary,
    fontWeight: fontWeight.medium,
  },
  subLabel: {
    fontSize: fontSize.xs,
    color: colors.textSecondary,
    marginTop: 2,
  },
  destructiveText: {
    color: colors.error,
  },
  right: {
    flexDirection: 'row',
    alignItems: 'center',
  },
  switchControl: { minWidth: 52, minHeight: 32, justifyContent: 'center' },
  valueText: {
    fontSize: fontSize.sm,
    color: colors.textSecondary,
    marginRight: spacing.xs,
  },
});

export default SettingsRow;
