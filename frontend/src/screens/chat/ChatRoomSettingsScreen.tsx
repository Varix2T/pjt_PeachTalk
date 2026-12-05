import { Text } from '../../components/common/AppText';
import { KeyboardScreen } from '../../components/common/KeyboardScreen';
import React, { useState } from 'react';
import { View, TextInput, Keyboard, Modal, Pressable, StyleSheet, ScrollView, TouchableOpacity } from 'react-native';
import * as ImagePicker from 'expo-image-picker';
import { Directory, File, Paths } from 'expo-file-system';
import { useApp } from '../../state/AppContext';
import { useNavigation, useRoute } from '../../navigation/NavigationContext';
import type { Character, CharacterId } from '../../types/character';
import { ErrorState } from '../../components/common/FeedbackStates';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize, fontWeight } from '../../theme/typography';
import { AppHeader } from '../../components/common/AppHeader';
import { Icon } from '../../components/common/Icon';
import { SettingsRow } from '../../components/common/SettingsRow';
import { SectionCard } from '../../components/common/SectionCard';
import { ConfirmDialog } from '../../components/common/ConfirmDialog';
import { showNotice } from '../../state/noticeStore';
import { BackgroundColorPicker } from '../../components/chat/BackgroundColorPicker';

// 숨긴 캐릭터(405)도 찾는다. 방 이름·배경·나가기는 기기에만 저장하는 설정이라 숨긴 캐릭터의 대화방에서도 바꿀 수 있다
export const ChatRoomSettingsScreen: React.FC = () => {
  const { findCharacter, chatRoomSettings, updateChatRoomSettings, leaveChatRoom,
    chatPreferences, chatPreferencesReady, updateChatPreferences } = useApp();
  const navigation = useNavigation();
  const route = useRoute<{ characterId: CharacterId }>();
  const found = findCharacter(route.params?.characterId);
  const foundSettings = found ? chatRoomSettings[found.id] : undefined;
  const [roomName, setRoomName] = useState(foundSettings?.roomName ?? '');
  const [leaveVisible, setLeaveVisible] = useState(false);
  const [backgroundVisible, setBackgroundVisible] = useState(false);
  const [colorPickerVisible, setColorPickerVisible] = useState(false);

  // 예전에는 못 찾으면 첫 캐릭터의 설정을 열었다. 이제는 안내만 보여 준다
  if (!found || !foundSettings) {
    return (
      <View style={styles.container}>
        <AppHeader title="채팅방 설정" onBack={() => navigation.goBack()} borderBottom={false} backgroundColor={colors.backgroundSecondary} />
        <ErrorState message="채팅방 설정을 열 수 없어요." />
      </View>
    );
  }
  const character: Character = found;
  const settings = foundSettings;
  const defaultRoomName = `${character.name}와의 대화방`;

  const changeTextSize = () => {
    const current = chatPreferences.textSize;
    updateChatPreferences({ textSize: current === '보통' ? '크게' : current === '크게' ? '작게' : '보통' });
  };

  const saveName = () => {
    const value = roomName.trim() || defaultRoomName;
    setRoomName(value);
    updateChatRoomSettings(character.id, { roomName: value });
    Keyboard.dismiss();
    showNotice('채팅방 이름이 저장되었습니다.', { kind: 'success' });
  };

  const chooseBackgroundImage = async () => {
    try {
      const result = await ImagePicker.launchImageLibraryAsync({
        mediaTypes: ['images'],
        allowsEditing: true,
        quality: 0.85,
      });
      if (result.canceled || !result.assets[0]) return;

      const source = result.assets[0];
      const directory = new Directory(Paths.document, 'chat-backgrounds');
      directory.create({ idempotent: true, intermediates: true });
      const extension = source.mimeType === 'image/png' ? 'png' : 'jpg';
      const saved = new File(directory, `${character.id}-${Date.now()}.${extension}`);
      await new File(source.uri).copy(saved);
      updateChatRoomSettings(character.id, { backgroundImageUri: saved.uri });
    } catch {
      showNotice('사진을 불러오지 못했습니다. 다시 시도해주세요.', { kind: 'error' });
    }
  };

  return (
    <KeyboardScreen style={styles.container}>
      <AppHeader title="채팅방 설정" onBack={() => navigation.goBack()} borderBottom={false} backgroundColor={colors.backgroundSecondary} />
      <ScrollView contentContainerStyle={styles.content} keyboardShouldPersistTaps="handled" keyboardDismissMode="on-drag">
        <SectionCard title="채팅방 이름" titleStyle={styles.sectionTitle} cardStyle={styles.settingsCard} bordered={false}>
          <View style={styles.nameRow}>
            <View style={styles.nameField}>
              <TextInput
                style={styles.nameInput}
                value={roomName}
                onChangeText={setRoomName}
                maxLength={30}
                placeholder={defaultRoomName}
                returnKeyType="done"
                onSubmitEditing={saveName}
                accessibilityLabel="채팅방 이름 입력"
              />
            </View>
            <TouchableOpacity style={styles.nameSave} onPress={saveName} accessibilityRole="button">
              <Text style={styles.nameSaveText}>저장</Text>
            </TouchableOpacity>
          </View>
        </SectionCard>

        <SectionCard title="채팅 화면" titleStyle={styles.sectionTitle} cardStyle={styles.settingsCard} bordered={false}>
          <SettingsRow label="글자 크기"
            style={styles.settingRow} labelStyle={styles.settingLabel} valueTextStyle={styles.settingValue}
            valueText={chatPreferences.textSize} onPress={changeTextSize}
            disabled={!chatPreferencesReady} borderBottom={false} />
          <SettingsRow label={chatPreferences.enterToSend ? 'Enter 키로 전송' : 'Enter 키로 줄바꿈'}
            style={styles.settingRow} labelStyle={styles.settingLabel}
            hasSwitch switchValue={chatPreferences.enterToSend}
            onSwitchChange={(enterToSend) => updateChatPreferences({ enterToSend })}
            disabled={!chatPreferencesReady} borderBottom={false} />
        </SectionCard>

        <SectionCard title="대화 설정" titleStyle={styles.sectionTitle} cardStyle={styles.settingsCard} bordered={false}>
          <SettingsRow label="배경 설정"
            showChevron={false}
            style={styles.settingRow}
            labelStyle={styles.settingLabel}
            valueTextStyle={styles.settingValue}
            valueText={settings.backgroundImageUri ? '사진' : settings.backgroundColor === colors.chatBackground ? '기본 배경' : '색상'}
            borderBottom={false} onPress={() => {
              Keyboard.dismiss();
              setColorPickerVisible(false);
              setBackgroundVisible(true);
            }} />
          <View style={styles.divider} />
          <SettingsRow
            label="채팅방 나가기"
            style={styles.settingRow}
            labelStyle={styles.settingLabel}
            isDestructive
            borderBottom={false}
            onPress={() => setLeaveVisible(true)}
          />
        </SectionCard>
      </ScrollView>
      {backgroundVisible && <Modal visible transparent animationType="fade" onRequestClose={() => setBackgroundVisible(false)}>
        <View style={styles.backgroundOverlay}>
          <Pressable style={StyleSheet.absoluteFill} onPress={() => setBackgroundVisible(false)}
            accessibilityRole="button" accessibilityLabel="배경 설정 창 닫기" />
          <View style={styles.backgroundDialog} accessibilityViewIsModal>
            <View style={styles.backgroundHeader}>
              <Text style={styles.backgroundTitle} accessibilityRole="header">배경 설정</Text>
              <TouchableOpacity style={styles.dialogCloseButton} onPress={() => setBackgroundVisible(false)}
                accessibilityRole="button" accessibilityLabel="배경 설정 닫기">
                <Icon name="close" size={20} color={colors.textSecondary} />
              </TouchableOpacity>
            </View>
            <ScrollView contentContainerStyle={styles.backgroundContent} style={styles.backgroundScroll}>
              <TouchableOpacity style={styles.backgroundOption} onPress={() => {
                updateChatRoomSettings(character.id, { backgroundColor: colors.chatBackground, backgroundImageUri: null });
                setBackgroundVisible(false);
              }} accessibilityRole="button" accessibilityLabel="기본 배경 선택"
                accessibilityState={{ selected: !settings.backgroundImageUri && settings.backgroundColor === colors.chatBackground }}>
                <Text style={styles.optionText}>기본 배경</Text>
                {!settings.backgroundImageUri && settings.backgroundColor === colors.chatBackground &&
                  <Icon name="check" size={20} color={colors.peachPrimary} />}
              </TouchableOpacity>
              <View style={styles.photoRow}>
                <TouchableOpacity style={styles.photoButton} onPress={() => {
                  setBackgroundVisible(false);
                  void chooseBackgroundImage();
                }} accessibilityRole="button" accessibilityLabel="사진 선택">
                  <Text style={styles.optionText}>사진 선택</Text>
                </TouchableOpacity>
              </View>
              <View>
                <TouchableOpacity style={styles.backgroundOption} onPress={() => setColorPickerVisible((visible) => !visible)}
                  accessibilityRole="button" accessibilityLabel="색상 선택" accessibilityState={{ expanded: colorPickerVisible }}>
                  <Text style={styles.optionText}>색상 선택</Text>
                </TouchableOpacity>
                {colorPickerVisible && <BackgroundColorPicker value={settings.backgroundColor} onApply={(color) => {
                  updateChatRoomSettings(character.id, { backgroundColor: color, backgroundImageUri: null });
                  setBackgroundVisible(false);
                }} />}
              </View>
            </ScrollView>
          </View>
        </View>
      </Modal>}
      <ConfirmDialog
        visible={leaveVisible}
        title="채팅방 나가기"
        message="이 채팅방을 목록에서 숨기시겠습니까? 캐릭터 프로필에서 다시 열 수 있습니다."
        confirmText="나가기"
        isDestructive
        onCancel={() => setLeaveVisible(false)}
        onConfirm={() => {
          setLeaveVisible(false);
          leaveChatRoom(character.id);
          navigation.switchTab('ChatTab');
        }}
      />
    </KeyboardScreen>
  );
};

const styles = StyleSheet.create({
  container: { flex: 1, backgroundColor: colors.backgroundSecondary },
  content: { paddingVertical: spacing.lg, paddingTop: spacing.sm, paddingBottom: spacing.xxl },
  sectionTitle: { fontSize: fontSize.sm, color: '#777777', marginBottom: spacing.xs },
  settingsCard: { borderRadius: 24 },
  settingRow: { minHeight: 56, paddingVertical: spacing.xs, backgroundColor: 'transparent' },
  settingLabel: { fontSize: fontSize.base, color: '#222222', fontWeight: fontWeight.regular },
  settingValue: { fontSize: fontSize.sm, color: '#777777' },
  divider: { height: StyleSheet.hairlineWidth, backgroundColor: '#ECECEC', marginHorizontal: spacing.lg },
  nameRow: { flexDirection: 'row', alignItems: 'center', minHeight: 56, paddingHorizontal: spacing.md, paddingVertical: spacing.xs, gap: spacing.xs },
  nameField: { flex: 1, flexDirection: 'row', alignItems: 'center' },
  nameInput: { flex: 1, minWidth: 0, minHeight: 44, padding: spacing.xs, color: '#222222', fontSize: fontSize.base },
  nameSave: { paddingHorizontal: spacing.md, paddingVertical: spacing.sm, minHeight: 44, justifyContent: 'center' },
  nameSaveText: { color: colors.peachPrimary, fontWeight: fontWeight.bold, fontSize: fontSize.base },
  backgroundOverlay: { flex: 1, alignItems: 'center', justifyContent: 'center', padding: spacing.xl, backgroundColor: 'rgba(0, 0, 0, 0.45)' },
  backgroundDialog: { width: '100%', maxWidth: 360, maxHeight: '80%', borderRadius: 20, backgroundColor: colors.card, overflow: 'hidden' },
  backgroundHeader: { flexDirection: 'row', alignItems: 'center', paddingLeft: spacing.lg, paddingRight: spacing.xs },
  backgroundTitle: { flex: 1, color: colors.textPrimary, fontSize: fontSize.title, fontWeight: fontWeight.bold },
  dialogCloseButton: { width: 44, height: 44, alignItems: 'center', justifyContent: 'center' },
  backgroundScroll: { flexShrink: 1 },
  backgroundContent: { paddingHorizontal: spacing.lg, paddingBottom: spacing.sm },
  backgroundOption: { flexDirection: 'row', alignItems: 'center', gap: spacing.sm, minHeight: 44 },
  optionText: { flex: 1, color: colors.textPrimary, fontSize: fontSize.base, fontWeight: fontWeight.medium },
  photoRow: { flexDirection: 'row', alignItems: 'center', gap: spacing.sm, minHeight: 44 },
  photoButton: { flex: 1, flexDirection: 'row', alignItems: 'center', gap: spacing.sm, minHeight: 44 },
});

export default ChatRoomSettingsScreen;
