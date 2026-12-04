/** Settings storage on Android/iOS: expo-sqlite's key-value store. The web build uses kvStorage.web.ts. */
import Storage from 'expo-sqlite/kv-store';

export const kvStorage = {
  getItem: (key: string): Promise<string | null> => Storage.getItemAsync(key),
  setItem: (key: string, value: string): Promise<void> => Storage.setItemAsync(key, value),
  removeItem: (key: string): Promise<void> => Storage.removeItemAsync(key).then(() => undefined),
};
