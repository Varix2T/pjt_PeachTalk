import { Text } from './AppText';
import React from 'react';
import { View, StyleSheet, type StyleProp, type ViewStyle } from 'react-native';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize } from '../../theme/typography';
import { Icon } from './Icon';

// 입력 칸 바로 아래에 보여 주는 오류 한 줄 (S15P31C109-300)
// message가 비어 있으면 아무것도 그리지 않는다. 문구는 utils/authValidation 또는 서버 오류(ApiError.message)를 그대로 넣는다
interface FieldErrorProps {
  message?: string | null;
  style?: StyleProp<ViewStyle>;
}

export const FieldError: React.FC<FieldErrorProps> = ({ message, style }) => {
  if (!message) return null;
  return (
    <View style={[styles.row, style]} accessibilityRole="alert" accessibilityLiveRegion="polite">
      <Icon name="alert" size={14} color={colors.error} />
      <Text style={styles.text}>{message}</Text>
    </View>
  );
};

const styles = StyleSheet.create({
  row: {
    flexDirection: 'row',
    alignItems: 'center',
    marginTop: spacing.sm,
  },
  text: {
    flexShrink: 1,
    color: colors.error,
    fontSize: fontSize.xs,
    marginLeft: 4,
  },
});

export default FieldError;
