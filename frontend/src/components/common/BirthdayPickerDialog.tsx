import React, { useEffect, useMemo, useState } from 'react';
import { FlatList, Modal, Pressable, StyleSheet, TouchableOpacity, View } from 'react-native';
import { Text } from './AppText';
import { Icon } from './Icon';
import { PrimaryButton } from './PrimaryButton';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize, fontWeight } from '../../theme/typography';
import {
  type CalendarMonth, birthdayRange, clampMonth, initialMonth, monthGrid, monthOptions, parseDate, shiftMonth,
  yearOptions,
} from '../../utils/birthdayCalendar';

// 생일 고르기 창 (S15P31C109-352)
// 시스템 달력 대신 앱 테마로 화면 가운데에 띄운다. 기존 ConfirmDialog와 같은 창 모양
// "선택"을 눌러야 값이 바뀌고, "취소"·바깥 누르기·뒤로가기는 바꾸지 않고 닫는다
// 고를 수 있는 범위는 서버 규칙과 같다 (1900-01-01 ~ 어제, utils/birthdayCalendar)

interface BirthdayPickerDialogProps {
  visible: boolean;
  // 지금 고른 생일 'YYYY-MM-DD'. 없으면 ''
  value: string;
  onSelect: (value: string) => void;
  onCancel: () => void;
}

const WEEKDAYS = ['일', '월', '화', '수', '목', '금', '토'];

// 창 안에서 보여 줄 화면: 날짜 표, 연도 목록, 월 표(3×4)
type PickerMode = 'day' | 'year' | 'month';

// 연도 목록은 한 줄에 4개. 줄 높이를 고정해 처음 열 때 고른 연도 줄로 바로 스크롤한다
const YEAR_COLUMNS = 4;
const YEAR_ROW_HEIGHT = 48;
const YEAR_VISIBLE_ROWS = 6;

const describeDate = (value: string) => {
  const date = parseDate(value);
  return date ? `${date.year}년 ${date.month}월 ${date.day}일` : '';
};

export const BirthdayPickerDialog: React.FC<BirthdayPickerDialogProps> = ({
  visible,
  value,
  onSelect,
  onCancel,
}) => {
  // 창을 열 때마다 오늘 기준으로 범위를 다시 잡는다 (자정을 넘겨 열어 둔 화면 대비)
  const range = useMemo(() => birthdayRange(), [visible]);
  const [view, setView] = useState<CalendarMonth>(() => initialMonth(value, range));
  const [draft, setDraft] = useState(value);
  const [mode, setMode] = useState<PickerMode>('day');
  const years = useMemo(() => yearOptions(range), [range]);

  // 열 때마다 지금 값으로 다시 시작한다 (취소한 선택은 남기지 않는다)
  useEffect(() => {
    if (!visible) return;
    setView(initialMonth(value, range));
    setDraft(value);
    setMode('day');
  }, [visible]);

  if (!visible) return null;

  const cells = monthGrid(view, range);
  const weeks = Array.from({ length: cells.length / 7 }, (_, index) => cells.slice(index * 7, index * 7 + 7));
  const previous = shiftMonth(view, -1, range);
  const next = shiftMonth(view, 1, range);
  const draftLabel = describeDate(draft);
  const months = monthOptions(view.year, range);
  const monthRows = [0, 1, 2, 3].map((row) => months.slice(row * 3, row * 3 + 3));
  // 고른 연도 줄이 가운데쯤 오도록 두 줄 위에서 시작한다
  const yearRow = Math.floor(Math.max(0, years.indexOf(view.year)) / YEAR_COLUMNS);
  const yearScrollRow = Math.max(0, yearRow - 2);

  // 연도·월 버튼을 다시 누르면 날짜 표로 돌아간다
  const toggleMode = (target: PickerMode) => setMode((current) => current === target ? 'day' : target);
  // 연도를 바꿨더니 범위 밖 달이 되면(올해의 다음 달 등) 범위 끝 달로 맞춘다
  const pickYear = (year: number) => {
    setView((current) => clampMonth({ year, month: current.month }, range));
    setMode('day');
  };
  const pickMonth = (month: number) => {
    setView((current) => ({ year: current.year, month }));
    setMode('day');
  };
  // Android 뒤로가기: 연도·월 화면이면 날짜 표로, 날짜 표면 닫는다
  const handleBack = () => {
    if (mode !== 'day') setMode('day');
    else onCancel();
  };

  return (
    <Modal visible={visible} transparent animationType="fade" onRequestClose={handleBack}>
      <View style={styles.overlay}>
        <Pressable style={StyleSheet.absoluteFill} onPress={onCancel} accessibilityLabel="생일 선택 닫기" />
        <View style={styles.dialog} accessibilityViewIsModal>
          <Text style={styles.title} accessibilityRole="header">생일 선택</Text>
          <Text style={[styles.selected, !draftLabel && styles.selectedEmpty]} accessibilityLiveRegion="polite">
            {draftLabel || '날짜를 골라 주세요'}
          </Text>

          <View style={styles.monthHeader}>
            {/* 화살표는 날짜 표에서만 쓴다. 다른 화면에서는 자리만 남겨 버튼 위치가 흔들리지 않게 한다 */}
            {mode === 'day' ? (
              <TouchableOpacity
                style={styles.arrowButton}
                onPress={() => previous && setView(previous)}
                disabled={!previous}
                accessibilityRole="button"
                accessibilityLabel="이전 달"
                accessibilityState={{ disabled: !previous }}
              >
                <Icon name="back" size={20} color={previous ? colors.textPrimary : colors.textDisabled} />
              </TouchableOpacity>
            ) : <View style={styles.arrowButton} />}

            <View style={styles.monthLabels}>
              <TouchableOpacity
                style={[styles.monthLabel, mode === 'year' && styles.monthLabelActive]}
                onPress={() => toggleMode('year')}
                accessibilityRole="button"
                accessibilityLabel={`${view.year}년, 눌러서 연도 고르기`}
                accessibilityState={{ expanded: mode === 'year' }}
              >
                <Text style={[styles.monthLabelText, mode === 'year' && styles.monthLabelTextActive]}>{view.year}년</Text>
                <Icon
                  name={mode === 'year' ? 'chevron-up' : 'chevron-down'}
                  size={16}
                  color={mode === 'year' ? colors.peachPrimary : colors.textSecondary}
                />
              </TouchableOpacity>
              <TouchableOpacity
                style={[styles.monthLabel, mode === 'month' && styles.monthLabelActive]}
                onPress={() => toggleMode('month')}
                accessibilityRole="button"
                accessibilityLabel={`${view.month}월, 눌러서 월 고르기`}
                accessibilityState={{ expanded: mode === 'month' }}
              >
                <Text style={[styles.monthLabelText, mode === 'month' && styles.monthLabelTextActive]}>{view.month}월</Text>
                <Icon
                  name={mode === 'month' ? 'chevron-up' : 'chevron-down'}
                  size={16}
                  color={mode === 'month' ? colors.peachPrimary : colors.textSecondary}
                />
              </TouchableOpacity>
            </View>

            {mode === 'day' ? (
              <TouchableOpacity
                style={styles.arrowButton}
                onPress={() => next && setView(next)}
                disabled={!next}
                accessibilityRole="button"
                accessibilityLabel="다음 달"
                accessibilityState={{ disabled: !next }}
              >
                <Icon name="chevron-right" size={20} color={next ? colors.textPrimary : colors.textDisabled} />
              </TouchableOpacity>
            ) : <View style={styles.arrowButton} />}
          </View>

          {mode === 'year' && (
            <FlatList
              style={styles.yearList}
              data={years}
              keyExtractor={(year) => String(year)}
              numColumns={YEAR_COLUMNS}
              initialScrollIndex={yearScrollRow}
              getItemLayout={(_, index) => ({ length: YEAR_ROW_HEIGHT, offset: YEAR_ROW_HEIGHT * index, index })}
              showsVerticalScrollIndicator
              renderItem={({ item: year }) => {
                const selected = year === view.year;
                return (
                  <View style={styles.yearCell}>
                    <TouchableOpacity
                      style={[styles.option, selected && styles.optionSelected]}
                      onPress={() => pickYear(year)}
                      accessibilityRole="button"
                      accessibilityLabel={`${year}년`}
                      accessibilityState={{ selected }}
                    >
                      <Text style={[styles.optionText, selected && styles.optionTextSelected]}>{year}</Text>
                    </TouchableOpacity>
                  </View>
                );
              }}
            />
          )}

          {mode === 'month' && (
            <View style={styles.monthGrid}>
              {monthRows.map((row, rowIndex) => (
                <View key={rowIndex} style={styles.monthRow}>
                  {row.map((option) => {
                    const selected = option.month === view.month;
                    return (
                      <View key={option.month} style={styles.monthCell}>
                        <TouchableOpacity
                          style={[styles.option, selected && styles.optionSelected]}
                          onPress={() => pickMonth(option.month)}
                          disabled={!option.selectable}
                          accessibilityRole="button"
                          accessibilityLabel={`${option.month}월`}
                          accessibilityState={{ selected, disabled: !option.selectable }}
                        >
                          <Text
                            style={[
                              styles.optionText,
                              !option.selectable && styles.dayTextDisabled,
                              selected && styles.optionTextSelected,
                            ]}
                          >
                            {option.month}월
                          </Text>
                        </TouchableOpacity>
                      </View>
                    );
                  })}
                </View>
              ))}
            </View>
          )}

          {mode === 'day' && (
          <View style={styles.week}>
            {WEEKDAYS.map((weekday, index) => (
              <View key={weekday} style={styles.cell}>
                <Text style={[styles.weekday, index === 0 && styles.sunday]}>{weekday}</Text>
              </View>
            ))}
          </View>

          )}

          {mode === 'day' && weeks.map((week, row) => (
            <View key={row} style={styles.week}>
              {week.map((cell, column) => {
                if (!cell) return <View key={column} style={styles.cell} />;
                const selected = cell.value === draft;
                return (
                  <View key={column} style={styles.cell}>
                    <TouchableOpacity
                      style={[styles.day, selected && styles.daySelected]}
                      onPress={() => setDraft(cell.value)}
                      disabled={!cell.selectable}
                      accessibilityRole="button"
                      accessibilityLabel={describeDate(cell.value)}
                      accessibilityState={{ selected, disabled: !cell.selectable }}
                    >
                      <Text
                        style={[
                          styles.dayText,
                          column === 0 && styles.sunday,
                          !cell.selectable && styles.dayTextDisabled,
                          selected && styles.dayTextSelected,
                        ]}
                      >
                        {cell.day}
                      </Text>
                    </TouchableOpacity>
                  </View>
                );
              })}
            </View>
          ))}

          <View style={styles.buttonRow}>
            <PrimaryButton
              title="취소"
              variant="secondary"
              size="sm"
              onPress={onCancel}
              style={styles.cancelButton}
            />
            <PrimaryButton
              title="선택"
              size="sm"
              onPress={() => draft && onSelect(draft)}
              disabled={!draft}
              style={styles.confirmButton}
            />
          </View>
        </View>
      </View>
    </Modal>
  );
};

const styles = StyleSheet.create({
  overlay: {
    flex: 1,
    backgroundColor: 'rgba(0, 0, 0, 0.5)',
    justifyContent: 'center',
    alignItems: 'center',
    padding: spacing.xl,
  },
  dialog: {
    backgroundColor: colors.white,
    borderRadius: 18,
    padding: spacing.xl,
    width: '100%',
    maxWidth: 340,
  },
  title: {
    fontSize: fontSize.title,
    fontWeight: fontWeight.bold,
    color: colors.textPrimary,
    textAlign: 'center',
  },
  selected: {
    fontSize: fontSize.sm,
    fontWeight: fontWeight.semibold,
    color: colors.peachPrimary,
    textAlign: 'center',
    marginTop: spacing.xs,
    marginBottom: spacing.md,
  },
  selectedEmpty: {
    color: colors.textMuted,
    fontWeight: fontWeight.medium,
  },
  monthHeader: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    marginBottom: spacing.sm,
  },
  arrowButton: {
    minWidth: 44,
    minHeight: 44,
    alignItems: 'center',
    justifyContent: 'center',
  },
  monthLabels: {
    flexDirection: 'row',
    gap: spacing.sm,
  },
  monthLabel: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: spacing.xxs,
    minHeight: 36,
    paddingHorizontal: spacing.md,
    borderRadius: 12,
    backgroundColor: colors.backgroundSecondary,
  },
  monthLabelText: {
    fontSize: fontSize.base,
    fontWeight: fontWeight.semibold,
    color: colors.textPrimary,
  },
  // 연도·월 화면을 연 버튼은 강조해서 지금 무엇을 고르는지 보여 준다
  monthLabelActive: {
    backgroundColor: colors.peachLight,
    borderWidth: 1,
    borderColor: colors.peachBorder,
  },
  monthLabelTextActive: {
    color: colors.peachPrimary,
  },
  yearList: {
    height: YEAR_ROW_HEIGHT * YEAR_VISIBLE_ROWS,
  },
  yearCell: {
    flex: 1 / YEAR_COLUMNS,
    height: YEAR_ROW_HEIGHT,
    padding: spacing.xs,
  },
  monthGrid: {
    paddingVertical: spacing.xs,
  },
  monthRow: {
    flexDirection: 'row',
  },
  monthCell: {
    flex: 1,
    height: 56,
    padding: spacing.xs,
  },
  // 연도·월 칸 공통 모양. 고른 칸은 날짜 표처럼 피치색으로 채운다
  option: {
    flex: 1,
    borderRadius: 12,
    alignItems: 'center',
    justifyContent: 'center',
  },
  optionSelected: {
    backgroundColor: colors.peachPrimary,
  },
  optionText: {
    fontSize: fontSize.base,
    fontWeight: fontWeight.medium,
    color: colors.textPrimary,
  },
  optionTextSelected: {
    color: colors.white,
    fontWeight: fontWeight.bold,
  },
  week: {
    flexDirection: 'row',
  },
  cell: {
    flex: 1,
    aspectRatio: 1,
    alignItems: 'center',
    justifyContent: 'center',
  },
  weekday: {
    fontSize: fontSize.xs,
    fontWeight: fontWeight.semibold,
    color: colors.textMuted,
  },
  sunday: {
    color: colors.peachPrimary,
  },
  day: {
    width: '88%',
    aspectRatio: 1,
    borderRadius: 999,
    alignItems: 'center',
    justifyContent: 'center',
  },
  daySelected: {
    backgroundColor: colors.peachPrimary,
  },
  dayText: {
    fontSize: fontSize.sm,
    fontWeight: fontWeight.medium,
    color: colors.textPrimary,
  },
  dayTextDisabled: {
    color: colors.textDisabled,
  },
  dayTextSelected: {
    color: colors.white,
    fontWeight: fontWeight.bold,
  },
  buttonRow: {
    flexDirection: 'row',
    marginTop: spacing.lg,
  },
  cancelButton: {
    flex: 1,
    marginRight: spacing.sm,
  },
  confirmButton: {
    flex: 1,
  },
});

export default BirthdayPickerDialog;
