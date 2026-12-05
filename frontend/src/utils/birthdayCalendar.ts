import { BIRTHDAY_MIN_DATE } from './authValidation';

// 생일 달력 창이 쓰는 날짜 계산 (S15P31C109-352)
// 날짜는 시간대 영향을 받지 않도록 Date 대신 연·월·일 숫자로 다룬다. 월은 1~12
// 고를 수 있는 범위는 서버 규칙과 같다: BIRTHDAY_MIN_DATE(1900-01-01) ~ 어제

export interface CalendarDate {
  year: number;
  month: number;
  day: number;
}

export interface CalendarMonth {
  year: number;
  month: number;
}

export interface BirthdayRange {
  min: CalendarDate;
  max: CalendarDate;
}

// 날짜 표 한 칸. 앞쪽 빈칸(지난달 자리)은 null
export interface CalendarDay {
  day: number;
  value: string;
  selectable: boolean;
}

export interface MonthOption {
  month: number;
  selectable: boolean;
}

// 처음 열 때 보여 줄 달 (고른 생일이 없을 때)
export const BIRTHDAY_DEFAULT_MONTH: CalendarMonth = { year: 2000, month: 1 };

const pad = (value: number) => String(value).padStart(2, '0');

export function formatDate(date: CalendarDate): string {
  return `${date.year}-${pad(date.month)}-${pad(date.day)}`;
}

export function daysInMonth(year: number, month: number): number {
  return new Date(Date.UTC(year, month, 0)).getUTCDate();
}

// 'YYYY-MM-DD' → 연·월·일. 형식이 틀리거나 없는 날짜(2월 30일 등)면 null
export function parseDate(value: string): CalendarDate | null {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(value);
  if (!match) return null;
  const year = Number(match[1]);
  const month = Number(match[2]);
  const day = Number(match[3]);
  if (month < 1 || month > 12 || day < 1 || day > daysInMonth(year, month)) return null;
  return { year, month, day };
}

export function compareDate(a: CalendarDate, b: CalendarDate): number {
  return a.year - b.year || a.month - b.month || a.day - b.day;
}

const compareMonth = (a: CalendarMonth, b: CalendarMonth) => a.year - b.year || a.month - b.month;

// 오늘(기기 날짜) 기준 고를 수 있는 범위. 최대는 어제
export function birthdayRange(today: Date = new Date()): BirthdayRange {
  const yesterday = new Date(today.getFullYear(), today.getMonth(), today.getDate() - 1);
  return {
    min: parseDate(BIRTHDAY_MIN_DATE)!,
    max: { year: yesterday.getFullYear(), month: yesterday.getMonth() + 1, day: yesterday.getDate() },
  };
}

export function isSelectable(date: CalendarDate, range: BirthdayRange): boolean {
  return compareDate(date, range.min) >= 0 && compareDate(date, range.max) <= 0;
}

// 달을 범위 안으로 맞춘다 (연도를 바꿨더니 범위 밖 달이 된 경우 등)
export function clampMonth(view: CalendarMonth, range: BirthdayRange): CalendarMonth {
  if (compareMonth(view, range.min) < 0) return { year: range.min.year, month: range.min.month };
  if (compareMonth(view, range.max) > 0) return { year: range.max.year, month: range.max.month };
  return view;
}

// 창을 열 때 보여 줄 달: 고른 생일이 있으면 그 달, 없으면 2000년 1월 (범위 안으로 맞춤)
export function initialMonth(selected: string, range: BirthdayRange): CalendarMonth {
  const date = parseDate(selected);
  return clampMonth(date ? { year: date.year, month: date.month } : BIRTHDAY_DEFAULT_MONTH, range);
}

// 이전·다음 달로 이동. 범위를 벗어나면 null (화살표를 막는 데 쓴다)
export function shiftMonth(view: CalendarMonth, delta: number, range: BirthdayRange): CalendarMonth | null {
  const index = view.year * 12 + (view.month - 1) + delta;
  const next = { year: Math.floor(index / 12), month: (index % 12) + 1 };
  return clampMonth(next, range) === next ? next : null;
}

// 날짜 표: 일요일부터 시작하는 7칸 줄. 1일 앞은 null로 채우고, 마지막 줄 뒤도 null로 7칸을 맞춘다
export function monthGrid(view: CalendarMonth, range: BirthdayRange): (CalendarDay | null)[] {
  const leading = new Date(Date.UTC(view.year, view.month - 1, 1)).getUTCDay();
  const total = daysInMonth(view.year, view.month);
  const cells: (CalendarDay | null)[] = Array.from({ length: leading }, () => null);
  for (let day = 1; day <= total; day += 1) {
    const date = { year: view.year, month: view.month, day };
    cells.push({ day, value: formatDate(date), selectable: isSelectable(date, range) });
  }
  while (cells.length % 7 !== 0) cells.push(null);
  return cells;
}

// 연도 목록: 최근 연도부터 (생일은 최근 연도를 고르는 경우가 많아 위쪽에 둔다)
export function yearOptions(range: BirthdayRange): number[] {
  const years: number[] = [];
  for (let year = range.max.year; year >= range.min.year; year -= 1) years.push(year);
  return years;
}

// 그 해의 1~12월과 고를 수 있는지 여부 (범위 밖 달은 흐리게 보여 준다)
export function monthOptions(year: number, range: BirthdayRange): MonthOption[] {
  return Array.from({ length: 12 }, (_, index) => {
    const view = { year, month: index + 1 };
    return { month: index + 1, selectable: clampMonth(view, range) === view };
  });
}
