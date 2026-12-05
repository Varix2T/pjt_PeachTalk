import { Text } from './AppText';
import React from 'react';
import { Modal, Pressable, ScrollView, StyleSheet, TouchableOpacity, View, useWindowDimensions } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { colors } from '../../theme/colors';
import { Icon, type IconName } from './Icon';

interface PopupMenuOption {
  key: string;
  label: string;
  icon?: IconName;
  isDestructive?: boolean;
  onPress: () => void;
}

interface PopupMenuProps {
  visible: boolean;
  children?: React.ReactNode;
  top: number;
  options: PopupMenuOption[];
  onClose: () => void;
}

export const PopupMenu: React.FC<PopupMenuProps> = ({ visible, top, options, onClose, children }) => {
  const { width, height } = useWindowDimensions();
  const insets = useSafeAreaInsets();
  if (!visible) return null;
  const menuTop = Math.max(insets.top + 8, Math.min(top, height - insets.bottom - 100));

  return (
    <Modal visible={visible} transparent animationType="fade" statusBarTranslucent onRequestClose={onClose}>
      <View style={styles.overlay}>
        <Pressable style={StyleSheet.absoluteFill} onPress={onClose} accessibilityRole="button" accessibilityLabel="채팅방 메뉴 닫기" />
        <View
          style={[styles.menu, { top: menuTop, width: Math.min(236, width - 32), maxHeight: height - menuTop - insets.bottom - 12 }]}
          accessibilityRole="menu"
          accessibilityLabel="채팅방 더보기 메뉴"
          accessibilityViewIsModal
          onAccessibilityEscape={onClose}
        >
          <ScrollView keyboardShouldPersistTaps="handled" bounces={false}>
            {children}
            {options.map((option, index) => (
              <TouchableOpacity
                key={option.key}
                style={[styles.option, index > 0 && styles.optionBorder]}
                onPress={() => { onClose(); option.onPress(); }}
                accessibilityRole="menuitem"
                accessibilityLabel={option.label}
                activeOpacity={0.65}
              >
                {option.icon && <Icon name={option.icon} size={19} color={option.isDestructive ? colors.error : colors.textSecondary} />}
                <Text style={[styles.label, option.isDestructive && styles.destructive]}>{option.label}</Text>
              </TouchableOpacity>
            ))}
          </ScrollView>
        </View>
      </View>
    </Modal>
  );
};

const styles = StyleSheet.create({
  overlay: { flex: 1, backgroundColor: 'rgba(16, 36, 64, 0.06)' },
  menu: {
    position: 'absolute', right: 12, borderRadius: 16, paddingVertical: 5,
    backgroundColor: colors.cardSubtle, borderWidth: 1, borderColor: colors.borderLight,
    shadowColor: colors.charcoalDark, shadowOpacity: 0.14, shadowRadius: 16,
    shadowOffset: { width: 0, height: 6 }, elevation: 9, overflow: 'hidden',
  },
  option: { minHeight: 48, paddingHorizontal: 16, paddingVertical: 12, flexDirection: 'row', alignItems: 'center', gap: 12 },
  optionBorder: { borderTopWidth: StyleSheet.hairlineWidth, borderTopColor: colors.borderLight },
  label: { flex: 1, fontSize: 14, lineHeight: 20, color: colors.textPrimary, fontWeight: '500' },
  destructive: { color: colors.error },
});
