import * as ImagePicker from 'expo-image-picker';
import { Directory, File, Paths } from 'expo-file-system';

export type ProfileImageKind = 'avatar' | 'background';

export async function pickProfileImage(kind: ProfileImageKind): Promise<string | null> {
  const result = await ImagePicker.launchImageLibraryAsync({
    mediaTypes: ['images'],
    allowsEditing: true,
    ...(kind === 'avatar' ? { aspect: [1, 1] as [number, number] } : { aspect: [16, 9] as [number, number] }),
    quality: 0.85,
  });

  if (result.canceled || !result.assets[0]) return null;

  const asset = result.assets[0];
  const directory = new Directory(Paths.document, 'profile-images');
  directory.create({ idempotent: true, intermediates: true });
  const extension = asset.mimeType === 'image/png' ? 'png' : 'jpg';
  const destination = new File(directory, `${kind}-${Date.now()}.${extension}`);
  await new File(asset.uri).copy(destination);
  return destination.uri;
}
