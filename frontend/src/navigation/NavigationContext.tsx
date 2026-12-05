import { CommonActions, createNavigationContainerRef, type RouteProp, useRoute as useReactRoute } from '@react-navigation/native';
import type { MainTabParamList, RootStackParamList } from '../types/navigation';

export const navigationRef = createNavigationContainerRef<RootStackParamList>();

export const useNavigation = () => ({
  navigate: <K extends keyof RootStackParamList>(name: K, params?: RootStackParamList[K], options?: { pop?: boolean }) => {
    if (navigationRef.isReady()) {
      navigationRef.dispatch(CommonActions.navigate(name, params, options));
    }
  },
  goBack: () => {
    if (navigationRef.isReady() && navigationRef.canGoBack()) navigationRef.goBack();
  },
  canGoBack: () => navigationRef.isReady() && navigationRef.canGoBack(),
  switchTab: (tab: keyof MainTabParamList) => {
    if (navigationRef.isReady()) {
      navigationRef.resetRoot({
        index: 0,
        routes: [{ name: 'MainTabs', params: { screen: tab } }],
      });
    }
  },
});

export const useRoute = <T = unknown>() => {
  const route = useReactRoute<RouteProp<RootStackParamList, keyof RootStackParamList>>();
  return { name: route.name, params: route.params as T };
};
