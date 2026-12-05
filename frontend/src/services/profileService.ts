import type { UserProfile } from '../types/user';
import { apiRequest, unsupported } from './apiClient';
import { id, imageUrl, invalidResponse, record, string } from './apiValidation';
import { multipartRequest } from './multipart';

export interface UpdateProfileParams {
  name?: string;
  statusMessage?: string;
  birthday?: string;
  avatarPlaceholderColor?: string;
  avatarBgColor?: string;
  avatarImageUri?: string | null;
  backgroundImageUri?: string | null;
}

export function parseMember(value: unknown): UserProfile {
  const data = record(value);
  if (!['FREE', 'PRO', 'MAX'].includes(string(data.planCode))) return invalidResponse();
  return {
    id: id(data.memberId), name: string(data.nickname), email: string(data.email),
    statusMessage: data.statusMessage == null ? '' : string(data.statusMessage),
    birthday: data.birthday == null ? undefined : string(data.birthday),
    avatarImageUri: imageUrl(data.profileImageUrl), backgroundImageUri: imageUrl(data.backgroundImageUrl),
    avatarPlaceholderColor: '#F7D1E3', membershipTier: data.planCode as UserProfile['membershipTier'],
    joinedAt: string(data.createdAt),
  };
}

export const profileService = {
  async getProfile(): Promise<UserProfile> {
    return parseMember(await apiRequest('/members/me'));
  },
  async updateProfile(params: UpdateProfileParams): Promise<UserProfile> {
    if (params.birthday !== undefined) unsupported('생일은 회원가입 시 입력하며 변경할 수 없습니다.');
    const request = {
      ...(params.name !== undefined ? { nickname: params.name } : {}),
      ...(params.statusMessage !== undefined ? { statusMessage: params.statusMessage } : {}),
      ...(params.avatarImageUri === null ? { removeProfileImage: true } : {}),
      ...(params.backgroundImageUri === null ? { removeBackgroundImage: true } : {}),
    };
    const local = (uri?: string | null) => uri && !/^https?:\/\//i.test(uri) ? uri : undefined;
    const body = await multipartRequest(request, {
      profileImage: local(params.avatarImageUri), backgroundImage: local(params.backgroundImageUri),
    });
    return parseMember(await apiRequest('/members/me', { method: 'PATCH', body }));
  },
};
