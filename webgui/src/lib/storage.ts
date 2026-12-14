/**
 * Saved WebGUI data (chats, chosen model, settings).
 *
 * In a browser this is localStorage. Inside the Android app it is the app's own storage: the
 * browser keeps localStorage per origin, and the origin includes the port, so changing the port
 * would otherwise start the chat empty.
 */
type StorageBridge = {
  storageGet(key: string): string | null | undefined;
  storageSet(key: string, value: string): boolean;
  storageRemove(key: string): void;
};

function bridge(): StorageBridge | undefined {
  const app = (window as { LighthouseApp?: Partial<StorageBridge> }).LighthouseApp;
  // An app version without these methods keeps using localStorage.
  return app && typeof app.storageGet === 'function' ? (app as StorageBridge) : undefined;
}

export function getItem(key: string): string | null {
  const app = bridge();
  if (!app) return localStorage.getItem(key);
  const saved = app.storageGet(key);
  if (saved != null) return saved;
  // First run with app storage: bring over what this port's localStorage still holds.
  const local = localStorage.getItem(key);
  if (local != null && app.storageSet(key, local)) localStorage.removeItem(key);
  return local;
}

export function setItem(key: string, value: string): void {
  const app = bridge();
  if (app && app.storageSet(key, value)) return;
  try {
    localStorage.setItem(key, value);
  } catch (e) {
    console.warn('Could not save', key, e);
  }
}

export function removeItem(key: string): void {
  bridge()?.storageRemove(key);
  localStorage.removeItem(key);
}
