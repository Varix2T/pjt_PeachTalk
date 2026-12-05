/**
 * 캐릭터가 먼저 말을 거는 중(409 CHAT_PROACTIVE_IN_PROGRESS)이면 기다렸다가 같은 메시지를 다시 보낸다 (S15P31C109-279·280).
 *
 * 배치 서버가 선제발화를 만드는 동안(최대 30초) 대화방이 잠겨 사용자 메시지는 저장되지 않고 409로 거절된다.
 * 사용자가 재전송을 누르게 하는 대신, 화면에는 캐릭터 "입력 중" 표시를 그대로 두고 잠시 뒤 자동으로 다시 보낸다.
 * 다시 보낼 때는 같은 clientMessageId를 써야 서버가 같은 메시지로 알아본다 (attempt 번호로 구분해 호출한 쪽이 고른다).
 * 다른 오류나 횟수 초과는 그대로 던져서 기존 실패 처리(재전송 버튼)를 탄다.
 */
export const PROACTIVE_IN_PROGRESS = 'CHAT_PROACTIVE_IN_PROGRESS';

export interface ProactiveRetryOptions {
  /** 다시 보내기 전 기다리는 시간. 선제발화 생성은 보통 몇 초, 길어야 30초다 */
  delayMs?: number;
  /** 처음 전송을 포함한 최대 시도 횟수. 기본 12회 × 3초 ≈ 33초로 FastAPI 읽기 제한(30초)을 넘긴다 */
  maxAttempts?: number;
  /** 화면을 떠났으면 false. 더 기다리지 않고 마지막 오류를 던진다 */
  isActive?: () => boolean;
  sleep?: (ms: number) => Promise<void>;
}

const defaultSleep = (ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms));

export function isProactiveInProgress(error: unknown): boolean {
  return typeof error === 'object' && error !== null && (error as { code?: unknown }).code === PROACTIVE_IN_PROGRESS;
}

export async function sendWaitingForProactive<T>(
  attempt: (attemptIndex: number) => Promise<T>,
  { delayMs = 3000, maxAttempts = 12, isActive = () => true, sleep = defaultSleep }: ProactiveRetryOptions = {},
): Promise<T> {
  for (let attemptIndex = 0; ; attemptIndex++) {
    let waitingError: unknown;
    try {
      return await attempt(attemptIndex);
    } catch (error) {
      if (!isProactiveInProgress(error) || attemptIndex >= maxAttempts - 1 || !isActive()) throw error;
      waitingError = error;
    }
    await sleep(delayMs);
    if (!isActive()) throw waitingError;
  }
}
