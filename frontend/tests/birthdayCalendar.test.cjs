// 생일 달력 창의 날짜 계산 (S15P31C109-352)
// 고를 수 있는 범위(1900-01-01 ~ 어제), 날짜 표, 연도·월 목록, 달 이동을 확인한다
const assert = require('node:assert/strict');
const test = require('node:test');
const { createServices } = require('./helpers/loadServices.cjs');

const load = () => createServices().load('src/utils/birthdayCalendar.ts');
// 기기 시각 기준 "오늘" (월은 0부터인 Date 규칙)
const today = (year, month, day) => new Date(year, month - 1, day, 15, 30);

test('범위: 최소는 1900-01-01, 최대는 어제 (월·연 경계 포함)', () => {
  const c = load();

  assert.deepEqual({ ...c.birthdayRange(today(2026, 11, 11)).min }, { year: 1900, month: 1, day: 1 });
  assert.deepEqual({ ...c.birthdayRange(today(2026, 11, 11)).max }, { year: 2026, month: 11, day: 10 });
  assert.deepEqual({ ...c.birthdayRange(today(2026, 3, 1)).max }, { year: 2026, month: 2, day: 28 });
  assert.deepEqual({ ...c.birthdayRange(today(2027, 1, 1)).max }, { year: 2026, month: 12, day: 31 });
});

test('달의 일수: 윤년 2월은 29일, 100년 단위는 평년, 400년 단위는 윤년', () => {
  const c = load();

  assert.equal(c.daysInMonth(2024, 2), 29);
  assert.equal(c.daysInMonth(2026, 2), 28);
  assert.equal(c.daysInMonth(1900, 2), 28);
  assert.equal(c.daysInMonth(2000, 2), 29);
  assert.equal(c.daysInMonth(2026, 4), 30);
  assert.equal(c.daysInMonth(2026, 12), 31);
});

test('날짜 문자열 읽기: 없는 날짜·형식 오류는 null', () => {
  const c = load();

  assert.deepEqual({ ...c.parseDate('2000-02-29') }, { year: 2000, month: 2, day: 29 });
  assert.equal(c.parseDate('2026-02-29'), null);
  assert.equal(c.parseDate('2026-13-01'), null);
  assert.equal(c.parseDate('2026-1-01'), null);
  assert.equal(c.parseDate(''), null);
  assert.equal(c.formatDate({ year: 2000, month: 1, day: 5 }), '2000-01-05');
});

test('날짜 표: 일요일부터 시작하고 1일 앞뒤는 빈칸으로 7칸 줄을 맞춘다', () => {
  const c = load();
  const range = c.birthdayRange(today(2026, 11, 11));

  // 2026-11-01은 일요일 → 앞 빈칸 없음, 30일 + 뒤 빈칸 5개
  const november = c.monthGrid({ year: 2026, month: 11 }, range);
  assert.equal(november[0].value, '2026-11-01');
  assert.equal(november.length, 35);
  assert.equal(november.filter(Boolean).length, 30);

  // 2000-02-01은 화요일 → 앞 빈칸 2개, 윤년이라 29일
  const february = c.monthGrid({ year: 2000, month: 2 }, range);
  assert.equal(february[0], null);
  assert.equal(february[1], null);
  assert.equal(february[2].value, '2000-02-01');
  assert.equal(february.filter(Boolean).length, 29);
  assert.equal(february.length % 7, 0);
});

test('날짜 표: 어제까지만 고를 수 있고 오늘·이후는 고를 수 없다', () => {
  const c = load();
  const range = c.birthdayRange(today(2026, 11, 11));
  const days = c.monthGrid({ year: 2026, month: 11 }, range).filter(Boolean);

  assert.equal(days.find((d) => d.day === 10).selectable, true);
  assert.equal(days.find((d) => d.day === 11).selectable, false);
  assert.equal(days.find((d) => d.day === 30).selectable, false);
  assert.ok(c.monthGrid({ year: 1900, month: 1 }, range).filter(Boolean).every((d) => d.selectable));
});

test('연도 목록: 올해부터 1900년까지 최근 연도 먼저', () => {
  const c = load();
  const years = c.yearOptions(c.birthdayRange(today(2026, 11, 11)));

  assert.equal(years[0], 2026);
  assert.equal(years[years.length - 1], 1900);
  assert.equal(years.length, 127);
  // 1월 1일이면 어제가 작년이므로 올해는 목록에 없다
  assert.equal(c.yearOptions(c.birthdayRange(today(2027, 1, 1)))[0], 2026);
});

test('월 목록: 올해는 이번 달까지만 고를 수 있고 다른 해는 12달 모두', () => {
  const c = load();
  const range = c.birthdayRange(today(2026, 11, 11));

  const thisYear = c.monthOptions(2026, range);
  assert.equal(thisYear.length, 12);
  assert.deepEqual(thisYear.filter((m) => m.selectable).map((m) => m.month), [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11]);
  assert.ok(c.monthOptions(1900, range).every((m) => m.selectable));
  // 11월 1일이면 어제가 10월 31일 → 11월은 고를 수 없다
  const firstDay = c.monthOptions(2026, c.birthdayRange(today(2026, 11, 1)));
  assert.equal(firstDay.find((m) => m.month === 11).selectable, false);
});

test('처음 보여 줄 달: 고른 생일이 있으면 그 달, 없으면 2000년 1월', () => {
  const c = load();
  const range = c.birthdayRange(today(2026, 11, 11));

  assert.deepEqual({ ...c.initialMonth('', range) }, { year: 2000, month: 1 });
  assert.deepEqual({ ...c.initialMonth('1995-07-23', range) }, { year: 1995, month: 7 });
  assert.deepEqual({ ...c.initialMonth('잘못된 값', range) }, { year: 2000, month: 1 });
});

test('달 맞추기: 연도를 바꿔 범위 밖 달이 되면 범위 끝 달로 맞춘다', () => {
  const c = load();
  const range = c.birthdayRange(today(2026, 3, 15));

  // 2025년 12월을 보다가 2026년으로 바꾸면 12월은 범위 밖 → 3월
  assert.deepEqual({ ...c.clampMonth({ year: 2026, month: 12 }, range) }, { year: 2026, month: 3 });
  assert.deepEqual({ ...c.clampMonth({ year: 1899, month: 5 }, range) }, { year: 1900, month: 1 });
  assert.deepEqual({ ...c.clampMonth({ year: 2026, month: 2 }, range) }, { year: 2026, month: 2 });
});

test('달 이동: 연도를 넘어 이동하고, 범위 밖이면 null', () => {
  const c = load();
  const range = c.birthdayRange(today(2026, 11, 11));

  assert.deepEqual({ ...c.shiftMonth({ year: 2000, month: 1 }, -1, range) }, { year: 1999, month: 12 });
  assert.deepEqual({ ...c.shiftMonth({ year: 1999, month: 12 }, 1, range) }, { year: 2000, month: 1 });
  assert.equal(c.shiftMonth({ year: 1900, month: 1 }, -1, range), null);
  assert.equal(c.shiftMonth({ year: 2026, month: 11 }, 1, range), null);
  assert.deepEqual({ ...c.shiftMonth({ year: 2026, month: 10 }, 1, range) }, { year: 2026, month: 11 });
});
