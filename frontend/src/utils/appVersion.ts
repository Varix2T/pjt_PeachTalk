import { isRunningInExpoGo, requireOptionalNativeModule } from 'expo';
import appConfig from '../../app.json';

export function getAppVersion(): string {
  if (isRunningInExpoGo()) return appConfig.expo.version;
  const application = requireOptionalNativeModule<{
    nativeApplicationVersion?: string;
    nativeBuildVersion?: string;
  }>('ExpoApplication');
  const buildNumber = application?.nativeBuildVersion;
  if (buildNumber && /^\d+$/.test(buildNumber)) return `1.${buildNumber}.0`;
  return application?.nativeApplicationVersion || appConfig.expo.version;
}
