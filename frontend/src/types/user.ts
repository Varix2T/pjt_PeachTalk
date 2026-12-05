export interface UserProfile {
  id: string;
  name: string;             // 대화명 (기본: USER)
  email: string;            // 이메일 (user@example.com)
  statusMessage: string;    // 상태메시지
  birthday?: string;        // YYYY-MM-DD, 개인화 대화 연동용
  avatarPlaceholderColor: string; // 아바타 배경색
  avatarBgColor?: string;   // 프로필 배경 영역 색상
  avatarImageUri?: string | null;
  backgroundImageUri?: string | null;
  membershipTier: 'FREE' | 'PRO' | 'MAX';
  joinedAt: string;
}

export interface AuthSession {
  token: string | null;     // JWT 토큰 자리 (Spring Boot /api/auth 연동용)
  isAuthenticated: boolean;
  user: UserProfile | null;
}

export interface TermsAgreement {
  termsType: 'TERMS_OF_SERVICE' | 'PRIVACY_POLICY';
  version: string;
  agreed: boolean;
}

export interface RegistrationDetails {
  birthday: string;
  agreements: TermsAgreement[];
}

export const EMPTY_USER_PROFILE: UserProfile = {
  id: '', name: '', email: '', statusMessage: '', avatarPlaceholderColor: '#F7D1E3',
  membershipTier: 'FREE', joinedAt: '',
};
