import React, { createContext, useCallback, useContext, useMemo, useReducer, useRef } from 'react';
import { ConfirmDialog } from '../components/common/ConfirmDialog';

// 확인 버튼 하나짜리 앱 테마 안내창 (기본 alert 대신, S15P31C109-307)
// 결제 성공처럼 사용자가 꼭 확인해야 하는 안내에 쓴다. 확인을 누를 때까지 떠 있고, 여러 개면 들어온 순서대로 하나씩 보여 준다
// 앱 맨 위(App.tsx)에 두므로 안내 직후 화면을 이동해도 사라지지 않는다
// 위에서 내려왔다 사라지는 짧은 안내는 state/noticeStore의 showNotice를 쓴다

export interface NoticeAlertOptions {
  title?: string;
  confirmText?: string;
}

export interface NoticeApi {
  // 확인(또는 Android 뒤로가기)으로 닫히면 끝나는 Promise. 닫힌 뒤에 할 일이 있으면 await 한다
  alert: (message: string, options?: NoticeAlertOptions) => Promise<void>;
}

interface NoticeDialog extends NoticeAlertOptions {
  id: number;
  message: string;
}

export interface NoticeState {
  dialogs: NoticeDialog[];
}

type NoticeAction =
  | { type: 'alert'; dialog: NoticeDialog }
  | { type: 'close'; id: number };

export const initialNoticeState: NoticeState = { dialogs: [] };

export function noticeReducer(state: NoticeState, action: NoticeAction): NoticeState {
  switch (action.type) {
    case 'alert':
      return { dialogs: [...state.dialogs, action.dialog] };
    case 'close':
      return { dialogs: state.dialogs.filter((dialog) => dialog.id !== action.id) };
    default:
      return state;
  }
}

const NoticeContext = createContext<NoticeApi | null>(null);

export const NoticeProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const [state, dispatch] = useReducer(noticeReducer, initialNoticeState);
  const nextId = useRef(0);
  const resolvers = useRef(new Map<number, () => void>());

  const alert = useCallback((message: string, options?: NoticeAlertOptions) => {
    if (!message) return Promise.resolve();
    const id = ++nextId.current;
    return new Promise<void>((resolve) => {
      resolvers.current.set(id, resolve);
      dispatch({ type: 'alert', dialog: { id, message, ...options } });
    });
  }, []);

  const value = useMemo(() => ({ alert }), [alert]);

  const current = state.dialogs[0];
  const closeCurrent = () => {
    if (!current) return;
    dispatch({ type: 'close', id: current.id });
    resolvers.current.get(current.id)?.();
    resolvers.current.delete(current.id);
  };

  return (
    <NoticeContext.Provider value={value}>
      {children}
      <ConfirmDialog
        visible={!!current}
        title={current?.title}
        message={current?.message ?? ''}
        confirmText={current?.confirmText}
        cancelText={null}
        onConfirm={closeCurrent}
        onCancel={closeCurrent}
      />
    </NoticeContext.Provider>
  );
};

export function useNotice(): NoticeApi {
  const notice = useContext(NoticeContext);
  if (!notice) throw new Error('useNotice는 NoticeProvider 안에서만 쓸 수 있습니다.');
  return notice;
}
