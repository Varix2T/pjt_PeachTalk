export type CharacterId = string;

export interface CharacterGalleryImage {
  id: string;
  imageUrl: string;
  sortOrder: number;
  width?: number;
  height?: number;
}

export interface CharacterIntroductionSection {
  id: string;
  title: string;
  paragraphs: string[];
  facts: { label: string; value: string }[];
  tags?: string[];
}

export interface CharacterIntroduction {
  headline: string;
  tags: string[];
  quote?: string;
  description?: string;
  details: { label: string; value: string }[];
  sections?: CharacterIntroductionSection[];
}

export interface Character {
  id: CharacterId;
  code?: string;
  // 소속 그룹 코드 (예: peachgirls). 그룹별 화면(공식 채널)을 그 그룹 캐릭터에게만 보여 줄 때 쓴다.
  // groupCode를 보내지 않는 예전 서버면 undefined
  groupCode?: string;
  name: string;                // 한국어 이름: 아야, 코미, 니아
  englishName: string;         // AYAA, KOMI, NIAH
  role: string;                // 리더/메인보컬 등
  shortBio: string;            // 목록에 표시할 짧은 소개 (1줄)
  bio: string;                 // 프로필 상세 소개
  introduction?: CharacterIntroduction; // 소개 페이지의 문구·태그·상세 항목
  themeColor: string;          // 캐릭터 대표 색상
  profileImageUrl?: string | null;            // 대표(아바타) 사진. 서버 규칙상 갤러리 1순위 사진 (S15P31C109-359)
  backgroundImageUrl?: string | null;         // 프로필 화면 배경 사진. 관리자가 따로 지정, 없으면 null (S15P31C109-359·360)
  galleryImages?: CharacterGalleryImage[];
  bgmAvailable?: boolean;      // 서버에 등록된 비공개 BGM이 있을 때만 재생 메뉴 제공
  miniImageUrl?: string | null;
  placeholderText: string;     // 이미지 부재 시 표시할 약칭
  unreadCount: number;         // 읽지 않은 메시지 수
  personaPromptStub: string;   // [FastAPI/LLM 연동용] 캐릭터 페르소나 및 세계관 프롬프트 자리
  initialMessage: string;      // 대화 시작 시 첫 환영 메시지
  channelPreviewText?: string; // 프로필의 미니 캐릭터 말풍선에 표시할 채널 안내
  // 관리자가 숨긴 캐릭터 (S15P31C109-404·405). 캐릭터 목록에는 없고 대화 목록 응답으로만 만든다.
  // true면 기존 대화는 읽기만 되고 메시지·새 음성·BGM·프로필은 쓸 수 없다
  hidden?: boolean;
}
