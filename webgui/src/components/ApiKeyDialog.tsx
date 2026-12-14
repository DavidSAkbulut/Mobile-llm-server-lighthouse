import { useState } from 'react';
import { KeyRound } from 'lucide-react';
import { getApiKey, setApiKey } from '../api/client';

/** Shown when the server answers 401: the key is set on the phone's Server tab. */
export default function ApiKeyDialog({ onClose }: { onClose: () => void }) {
  const hadKey = getApiKey() !== '';
  const [key, setKey] = useState('');

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/70 p-4">
      <form
        className="w-full max-w-sm rounded-2xl border border-lh-border bg-lh-card p-5 space-y-4"
        onSubmit={(e) => {
          e.preventDefault();
          if (!key.trim()) return;
          setApiKey(key.trim());
          // Every page polls the API; reloading retries them all with the new key.
          window.location.reload();
        }}
      >
        <div className="flex items-center gap-2 text-base font-semibold">
          <KeyRound size={18} className="text-lh-accent" />
          {hadKey ? 'API key not accepted' : 'API key required'}
        </div>
        <p className="text-sm text-lh-muted">
          {hadKey
            ? 'The key saved in this browser is wrong, or a new one was made on the phone.'
            : 'This server only answers requests with its API key.'}{' '}
          Find it in the Lighthouse app on the phone, on the <b>Server</b> tab under <b>API key</b>.
        </p>
        <input
          autoFocus
          type="password"
          value={key}
          onChange={(e) => setKey(e.target.value)}
          placeholder="lh-…"
          autoComplete="off"
          className="w-full px-3 py-2 text-sm rounded-md bg-lh-input border border-lh-border focus:outline-none focus:border-lh-accent"
        />
        <div className="flex justify-end gap-2">
          <button type="button" onClick={onClose} className="px-3 py-1.5 text-sm rounded-md text-lh-muted hover:text-lh-text">
            Later
          </button>
          <button
            type="submit"
            disabled={!key.trim()}
            className="px-3 py-1.5 text-sm font-medium rounded-md bg-lh-accent text-black disabled:opacity-40"
          >
            Save key
          </button>
        </div>
      </form>
    </div>
  );
}
