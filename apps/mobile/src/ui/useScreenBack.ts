import { useCallback } from 'react';
import { BackHandler, Keyboard } from 'react-native';
import { router, useFocusEffect, type Href } from 'expo-router';

export function useScreenBack(fallback: Href | null, onPrevious?: () => boolean) {
  const goBack = useCallback(() => {
    if (Keyboard.isVisible()) {
      Keyboard.dismiss();
      return true;
    }
    if (onPrevious?.()) return true;
    if (fallback === null) return false;
    if (router.canGoBack()) router.back();
    else router.replace(fallback);
    return true;
  }, [fallback, onPrevious]);

  useFocusEffect(useCallback(() => {
    if (fallback === null) return;
    const subscription = BackHandler.addEventListener('hardwareBackPress', goBack);
    return () => subscription.remove();
  }, [fallback, goBack]));

  return goBack;
}
