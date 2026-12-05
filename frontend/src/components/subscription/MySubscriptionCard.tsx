import { Text } from '../common/AppText';
import React, { useRef, useState } from 'react';
import { View, StyleSheet } from 'react-native';
import type { MySubscription, PlanTier, TerminatePreview, TerminateResult } from '../../types/subscription';
import { describeCancelError, describeTerminateError, formatServerDate, subscriptionService } from '../../services/subscriptionService';
import { useNotice } from '../../state/NoticeContext';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize, fontWeight } from '../../theme/typography';
import { PrimaryButton } from '../common/PrimaryButton';
import { ConfirmDialog } from '../common/ConfirmDialog';

// 내 구독 정보의 한 줄 (이름 · 값)
const InfoRow: React.FC<{ label: string; value: string }> = ({ label, value }) => (
  <View style={styles.infoRow}>
    <Text style={styles.infoLabel}>{label}</Text>
    <Text style={styles.infoValue}>{value}</Text>
  </View>
);

interface Props {
  subscription: MySubscription;
  // 플랜 코드 → 표시 이름 (플랜 목록을 못 불러오면 코드를 그대로 쓴다)
  planName: (code: PlanTier) => string;
  // 해지 성공 시 서버가 돌려준 구독 정보
  onChanged: (subscription: MySubscription) => void;
  // 서버 상태가 화면과 달라졌을 때 다시 불러온다
  onReload: () => Promise<void>;
  // 즉시 해지가 끝난 뒤 (결제 내역 목록을 다시 불러와 환불 표시를 보여 준다)
  onTerminated?: () => void;
}

// 즉시 해지 확인 창 문구 (S15P31C109-388). 미리보기(SUB-7) 금액은 지금 기준이고, 실제 환불액은 해지 응답이 기준이다
export function terminateConfirmMessage(preview: TerminatePreview): string {
  const refund = preview.refundAmount > 0
    ? `남은 ${preview.remainingDays}일(전체 ${preview.totalDays}일)만큼 ${preview.refundAmount.toLocaleString('ko-KR')}원을 결제한 카드로 환불해 드려요.`
    : '남은 이용 기간이 없어 환불 금액은 없어요.';
  return `${refund}\n\n해지하면 바로 Free 플랜으로 바뀌고 남은 이용 기간은 사라져요. 해지한 뒤에는 되돌릴 수 없어요.`;
}

// 즉시 해지 결과 안내 (S15P31C109-388). 해지는 어느 경우든 끝났고, 환불 상태만 다르다
// - DONE: 환불 완료 / REQUESTED: 서버가 토스 결과를 확인하는 중(386 복구가 마무리) / FAILED: 관리자 확인 / null: 환불 없음
export function terminateResultMessage(result: TerminateResult): string {
  const done = '구독을 해지했어요. 지금부터 Free 플랜으로 이용해요.';
  const refund = result.refund;
  if (!refund) return `${done}\n남은 이용 기간이 없어 환불 금액은 없어요.`;
  const amount = `${refund.amount.toLocaleString('ko-KR')}원`;
  switch (refund.status) {
    case 'DONE':
      return `${done}\n${amount}을 결제한 카드로 환불했어요. 카드사에 따라 반영까지 며칠 걸릴 수 있어요.`;
    case 'REQUESTED':
      return `${done}\n${amount} 환불은 처리 중이에요. 완료되면 결제 내역에 '환불 완료'로 표시돼요.`;
    case 'FAILED':
      return `${done}\n${amount} 환불이 처리되지 않았어요. 관리자가 확인한 뒤 처리해 드릴게요.`;
  }
}

// 내 구독 정보와 해지 버튼 (S15P31C109-290·388). 결제 내역 화면 상단에 둔다
// 상태별로 안내 문구를 정하고, 해지는 두 가지다
// - 자동 갱신 해지(SUB-5): 다음 결제만 막고 이번 기간은 끝까지 쓴다. 자동 결제가 살아 있을 때(ACTIVE)만
// - 지금 해지(SUB-6): 바로 Free로 바꾸고 남은 기간을 환불한다. 자동 갱신 중·해지 예약 중 모두 (서버 허용 범위와 같다)
export const MySubscriptionCard: React.FC<Props> = ({ subscription: current, planName, onChanged, onReload, onTerminated }) => {
  const [isConfirmVisible, setIsConfirmVisible] = useState(false);
  const [isProcessing, setIsProcessing] = useState(false);
  const cancelLock = useRef(false);
  // 즉시 해지: 미리보기를 불러오면 확인 창을 연다 (null이면 닫힘)
  const [terminatePreview, setTerminatePreview] = useState<TerminatePreview | null>(null);
  const [isPreviewLoading, setIsPreviewLoading] = useState(false);
  const [isTerminating, setIsTerminating] = useState(false);
  // 미리보기 불러오기·해지 요청을 한 번에 하나만 (연타 방지)
  const terminateLock = useRef(false);
  // 해지 결과는 앱 테마 안내창으로 띄운다 (S15P31C109-307). 아래 notice(카드 안내 문구)와 이름이 겹치지 않게 appNotice
  const appNotice = useNotice();

  const handleOpenTerminate = async () => {
    if (terminateLock.current) return;
    terminateLock.current = true;
    setIsPreviewLoading(true);
    try {
      setTerminatePreview(await subscriptionService.getTerminatePreview());
    } catch (failure) {
      const { message, shouldReload } = describeTerminateError(failure);
      void appNotice.alert(message);
      if (shouldReload) await onReload().catch(() => {});
    } finally {
      terminateLock.current = false;
      setIsPreviewLoading(false);
    }
  };

  const handleConfirmTerminate = async () => {
    if (terminateLock.current) return;
    terminateLock.current = true;
    setIsTerminating(true);
    try {
      const result = await subscriptionService.terminateSubscription();
      onChanged(result.subscription);
      setTerminatePreview(null);
      void appNotice.alert(terminateResultMessage(result));
      // 결제 내역에 환불 표시가 바로 보이도록 (실패해도 해지 결과는 이미 반영됐다)
      onTerminated?.();
    } catch (failure) {
      const { message, shouldReload } = describeTerminateError(failure);
      setTerminatePreview(null);
      void appNotice.alert(message);
      if (shouldReload) {
        await onReload().catch(() => {});
        // 시간 초과 등은 서버에서 해지·환불이 끝났을 수 있다 → 결제 내역도 다시 불러온다
        onTerminated?.();
      }
    } finally {
      terminateLock.current = false;
      setIsTerminating(false);
    }
  };

  const handleConfirmCancel = async () => {
    if (cancelLock.current) return;
    cancelLock.current = true;
    setIsProcessing(true);
    try {
      const cancelled = await subscriptionService.cancelSubscription();
      onChanged(cancelled);
      setIsConfirmVisible(false);
      void appNotice.alert(cancelled.planCode === 'FREE'
        ? '자동 갱신을 해지했어요.'
        : `자동 갱신을 해지했어요. ${formatServerDate(cancelled.expiresAt)}까지 ${planName(cancelled.planCode)} 플랜을 이용할 수 있어요.`);
    } catch (failure) {
      const { message, shouldReload } = describeCancelError(failure);
      setIsConfirmVisible(false);
      void appNotice.alert(message);
      if (shouldReload) await onReload().catch(() => {});
    } finally {
      cancelLock.current = false;
      setIsProcessing(false);
    }
  };

  const name = planName(current.planCode);
  const period = `${formatServerDate(current.startedAt)} ~ ${formatServerDate(current.expiresAt)}`;
  const card = current.card ? `${current.card.company} ${current.card.maskedNumber}` : '카드 정보 없음';
  // 갱신 대기 중이어도 ACTIVE면 해지로 다음 결제를 막을 수 있다
  const canCancel = current.status === 'ACTIVE';
  // 즉시 해지는 자동 결제 계약이 살아 있으면(ACTIVE·CANCEL_SCHEDULED) 할 수 있다
  const canTerminate = current.status === 'ACTIVE' || current.status === 'CANCEL_SCHEDULED';
  const isBusy = isProcessing || isPreviewLoading || isTerminating;

  let title: string;
  let notice: string | null = null;
  let badge: string | null = null;   // 제목 오른쪽 상태 표시
  let subNote: string | null = null; // 안내 아래 작은 보조 문구
  const rows: { label: string; value: string }[] = [];
  if (current.renewalPending) {
    title = '갱신 결제를 확인하고 있어요';
    notice = current.planCode === 'FREE'
      ? `${formatServerDate(current.expiresAt)}에 끝난 이용 기간의 갱신 결제가 아직 반영되지 않았어요. 결제가 확인되면 자동으로 이어져요.`
      : `${formatServerDate(current.expiresAt)}에 끝난 이용 기간의 갱신 결제가 아직 반영되지 않았어요. 확인되는 동안 ${name} 플랜을 그대로 이용할 수 있어요.`;
    rows.push({ label: '지난 이용 기간', value: period }, { label: '결제 카드', value: card });
  } else if (current.status === 'ACTIVE') {
    title = `${name} 플랜 이용 중`;
    rows.push({ label: '이용 기간', value: period }, { label: '다음 결제일', value: formatServerDate(current.nextBillingAt) },
      { label: '결제 카드', value: card });
  } else if (current.status === 'CANCEL_SCHEDULED') {
    // 해지 여부가 먼저 보이도록 배지로 표시하고, 남은 기간과 이후 변화만 짧게 안내한다
    title = `${name} 플랜`;
    badge = '해지 예약';
    notice = `${formatServerDate(current.expiresAt)}까지 이용 가능`;
    subNote = '종료 후 Free 전환 · 추가 결제 없음';
  } else if (current.planCode !== 'FREE') {
    // 자동 결제 계약 없이 남은 유료 기간만 있는 경우
    title = `${name} 플랜 이용 중`;
    notice = `${formatServerDate(current.expiresAt)}까지 이용할 수 있고, 이후 Free 플랜으로 바뀌어요.`;
    rows.push({ label: '이용 기간', value: period });
  } else {
    title = 'Free 플랜 이용 중';
    notice = '유료 플랜을 고르면 결제일부터 한 달 단위로 자동 결제돼요.';
  }

  return (
    <View style={styles.myBox}>
      <View style={styles.titleRow}>
        <Text style={styles.myTitle}>{title}</Text>
        {badge && <Text style={styles.badge}>{badge}</Text>}
      </View>
      {notice && <Text style={styles.myNotice}>{notice}</Text>}
      {subNote && <Text style={styles.subNote}>{subNote}</Text>}
      {rows.map((row) => <InfoRow key={row.label} label={row.label} value={row.value} />)}
      {(canCancel || canTerminate) && (
        <View style={styles.buttonRow}>
          {canCancel && (
            <PrimaryButton title="자동 갱신 해지" variant="secondary" size="sm" onPress={() => setIsConfirmVisible(true)}
              disabled={isBusy} style={styles.cancelButton} />
          )}
          {canTerminate && (
            <PrimaryButton title="지금 해지" variant="secondary" size="sm" onPress={handleOpenTerminate}
              isLoading={isPreviewLoading} disabled={isBusy} style={styles.cancelButton} />
          )}
        </View>
      )}

      <ConfirmDialog
        visible={terminatePreview !== null}
        title="지금 해지"
        message={terminatePreview ? terminateConfirmMessage(terminatePreview) : ''}
        confirmText="지금 해지하기"
        isDestructive
        cancelText="취소"
        onConfirm={handleConfirmTerminate}
        isLoading={isTerminating}
        onCancel={() => { if (!isTerminating) setTerminatePreview(null); }}
      />

      <ConfirmDialog
        visible={isConfirmVisible}
        title="자동 갱신 해지"
        message={current.planCode !== 'FREE' && !current.renewalPending
          ? `자동 갱신을 해지할까요? ${formatServerDate(current.expiresAt)}까지 ${name} 플랜을 이용할 수 있고, 이후 Free 플랜으로 바뀌어요.`
          : '자동 갱신을 해지할까요? 다음 자동 결제가 진행되지 않아요.'}
        confirmText="해지하기"
        isDestructive
        cancelText="취소"
        onConfirm={handleConfirmCancel}
        isLoading={isProcessing}
        onCancel={() => { if (!isProcessing) setIsConfirmVisible(false); }}
      />
    </View>
  );
};

const styles = StyleSheet.create({
  myBox: {
    backgroundColor: '#FFFFFF',
    borderRadius: 18,
    padding: spacing.lg,
    marginBottom: spacing.lg,
  },
  titleRow: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
  },
  myTitle: {
    flexShrink: 1,
    fontSize: fontSize.title,
    fontWeight: fontWeight.bold,
    color: colors.textPrimary,
  },
  badge: {
    fontSize: fontSize.xs,
    fontWeight: fontWeight.semibold,
    color: '#9A3412',
    backgroundColor: '#FCE9DF',
    paddingHorizontal: 10,
    paddingVertical: 3,
    borderRadius: 12,
    overflow: 'hidden',
    marginLeft: spacing.sm,
  },
  subNote: {
    fontSize: fontSize.xs,
    color: colors.textSecondary,
    marginTop: spacing.xs,
  },
  myNotice: {
    fontSize: fontSize.sm,
    color: colors.textSecondary,
    marginTop: spacing.xs,
    lineHeight: 19,
  },
  infoRow: {
    flexDirection: 'row',
    justifyContent: 'space-between',
    marginTop: spacing.sm,
  },
  infoLabel: {
    fontSize: fontSize.sm,
    color: colors.textSecondary,
  },
  infoValue: {
    fontSize: fontSize.sm,
    color: colors.textPrimary,
    flexShrink: 1,
    textAlign: 'right',
    marginLeft: spacing.md,
  },
  // 자동 갱신 해지·지금 해지를 나란히 둔다
  buttonRow: {
    flexDirection: 'row',
    gap: spacing.sm,
    marginTop: spacing.md,
  },
  cancelButton: {
    flex: 1,
  },
});
