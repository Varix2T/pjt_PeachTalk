import { Image, type ImageSourcePropType } from 'react-native';

/** Warm network images only. APK drawables are local resources, not remote URLs.
 * Cache warming is optional and must never control facial visibility or blinking.
 */
export async function prefetchRemoteFaceImages(sources: Iterable<ImageSourcePropType | undefined>): Promise<void> {
  await Promise.allSettled([...new Set(sources)].map(async source => {
    if (source == null) return;
    const resolved = Image.resolveAssetSource(source);
    if (resolved && /^https?:\/\//i.test(resolved.uri)) {
      await Image.prefetch(resolved.uri);
    }
  }));
}
