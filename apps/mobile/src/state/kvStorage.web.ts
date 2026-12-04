/**
 * Settings storage for the web preview. expo-sqlite on web needs a WebAssembly worker and special
 * server headers, which the dev preview does not provide, so the browser's localStorage is used.
 * Every access is guarded: private windows or blocked storage just mean settings are not kept.
 */
export const kvStorage = {
  async getItem(key: string): Promise<string | null> {
    try {
      return globalThis.localStorage?.getItem(key) ?? null;
    } catch {
      return null;
    }
  },
  async setItem(key: string, value: string): Promise<void> {
    try {
      globalThis.localStorage?.setItem(key, value);
    } catch {
      // Storage blocked: the preview still works, settings just are not remembered.
    }
  },
  async removeItem(key: string): Promise<void> {
    try {
      globalThis.localStorage?.removeItem(key);
    } catch {
      // ignore
    }
  },
};
