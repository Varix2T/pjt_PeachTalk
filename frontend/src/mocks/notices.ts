// 이 데이터는 API 연결 필수 — 해당 화면의 기존 임시 콘텐츠를 유지한다.
export interface NoticeItem {
  id: string;
  title: string;
  date: string;
  content: string;
  important?: boolean;
}

export interface FaqItem {
  id: string;
  category: string;
  question: string;
  answer: string;
}

export const MOCK_NOTICES: NoticeItem[] = [
  {
    id: 'notice-1',
    title: '[안내] 피치톡(PeachTalk) 오픈 및 환영 인사',
    date: '2026.11.18',
    content: '피치파이브 피치걸스(아야, 코미, 니아)와 팬 여러분의 특별한 소통 공간, 피치톡에 오신 것을 환영합니다! 1:1 팬채팅과 음성 메시지를 통해 피치걸스와 매일 특별한 순간을 만들어보세요.',
    important: true,
  },
];

export const MOCK_FAQS: FaqItem[] = [
  {
    id: 'faq-1',
    category: '대화',
    question: '피치걸스와의 대화는 어떻게 진행되나요?',
    answer: '목록 탭에서 대화하고 싶은 아티스트를 선택한 뒤 [1:1 대화하기]를 누르면 채팅을 시작할 수 있습니다. 답변은 캐릭터 설정과 대화 맥락을 바탕으로 AI가 생성합니다. 채팅방 상단의 버전 전환 버튼으로 일반 채팅과 시네마 모드를 전환할 수 있으며, 두 모드는 같은 대화 내역을 사용합니다.',
  },
  {
    id: 'faq-2',
    category: '음성',
    question: '음성 메시지는 어떻게 듣나요?',
    answer: '각 대화창에 있는 음량 버튼을 누르면 캐릭터의 답변을 음성으로 들을 수 있습니다.',
  },
  {
    id: 'faq-4',
    category: '계정',
    question: '프로필 닉네임 변경은 어디서 하나요?',
    answer: '더보기 탭의 [마이페이지] 또는 환경 설정의 [프로필 수정]에서 프로필 편집 화면으로 이동할 수 있습니다. 닉네임을 수정한 뒤 상단의 [저장]을 눌러주세요. 프로필 사진과 배경 사진도 이 화면에서 변경할 수 있습니다. 이메일 계정과 생일은 수정할 수 없습니다.',
  },
];
