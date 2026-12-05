import type { NavigatorScreenParams } from '@react-navigation/native';
import type { CharacterId } from './character';
import type { PlanTier } from './subscription';

export type CharacterStackParamList = {
  CharacterList: undefined;
  PeachGirls: undefined;
};

export type MainTabParamList = {
  CharactersTab: NavigatorScreenParams<CharacterStackParamList> | undefined;
  ChatTab: undefined;
  MoreTab: undefined;
};

export type RootStackParamList = {
  // email: 비밀번호 재설정을 마치고 돌아올 때 이메일 칸을 채운다 (S15P31C109-344)
  Login: { email?: string } | undefined;
  Register: undefined;
  // 비밀번호 재설정 1단계(이메일 입력). email: 로그인 화면에 입력해 둔 이메일
  PasswordResetRequest: { email?: string } | undefined;
  // 비밀번호 재설정 2단계(코드·새 비밀번호 입력). email: 코드를 요청한 이메일
  PasswordResetConfirm: { email: string };
  MainTabs: NavigatorScreenParams<MainTabParamList> | undefined;
  Subscription: undefined;
  // 결제 수단 선택. 유료 플랜(PRO·MAX)만 넘긴다
  SubscriptionCheckout: { planCode: Exclude<PlanTier, 'FREE'> };
  CharacterProfile: { characterId: CharacterId };
  CharacterChannel: { characterId: CharacterId };
  ChatRoom: { characterId: CharacterId };
  ChatRoomSettings: { characterId: CharacterId };
  Settings: undefined;
  ProfileEdit: undefined;
  PaymentHistory: undefined;
  // 사용자 사진첩: 얻은 포토카드 모아 보기 (S15P31C109-382)
  PhotocardAlbum: undefined;
  Notices: undefined;
  CustomerSupport: undefined;
  PrivacyPolicy: undefined;
};

declare global {
  namespace ReactNavigation {
    interface RootParamList extends RootStackParamList {}
  }
}
