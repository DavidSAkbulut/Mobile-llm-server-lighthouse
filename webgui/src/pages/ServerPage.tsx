import { useEffect, useState } from 'react';
import { Check, Copy, Menu } from 'lucide-react';
import clsx from 'clsx';
import { fetchAdminModels, fetchStatus, loadModel, unloadModel, type AdminStatus, type ModelDescriptor } from '../api/client';
import { copyText } from '../lib/clipboard';

function formatBytes(bytes?: number): string {
  if (!bytes) return '—';
  const gb = bytes / 1024 ** 3;
  return gb >= 1 ? `${gb.toFixed(2)} GB` : `${(bytes / 1024 ** 2).toFixed(0)} MB`;
}

function formatUptime(s: number): string {
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  return h ? `${h}h ${m}m` : `${m}m ${s % 60}s`;
}

function Stat({ label, value }: { label: string; value: string | number }) {
  return (
    <div className="p-4 rounded-xl bg-lh-card border border-lh-border">
      <div className="text-xs text-lh-muted">{label}</div>
      <div className="mt-1 text-xl font-semibold">{value}</div>
    </div>
  );
}

function CopyRow({ text, copied, onCopy }: { text: string; copied: boolean; onCopy: (text: string) => void }) {
  return (
    <div className="flex items-center gap-2">
      <code className="flex-1 px-3 py-2 rounded-lg bg-lh-input border border-lh-border font-mono text-sm truncate">{text}</code>
      <button
        onClick={() => onCopy(text)}
        className="flex items-center gap-1.5 px-3 py-2 text-sm rounded-lg bg-lh-elevated hover:bg-lh-border"
      >
        {copied ? <Check size={14} /> : <Copy size={14} />} {copied ? 'Copied' : 'Copy'}
      </button>
    </div>
  );
}

export default function ServerPage({ onOpenSidebar }: { onOpenSidebar: () => void }) {
  const [status, setStatus] = useState<AdminStatus | null>(null);
  const [models, setModels] = useState<ModelDescriptor[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [copied, setCopied] = useState<string | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);
  const origin = status?.urls[0] ?? window.location.origin;
  const baseUrl = `${origin}/v1`;

  async function copy(text: string) {
    await copyText(text);
    setCopied(text);
    setTimeout(() => setCopied(null), 1500);
  }

  async function toggle(m: ModelDescriptor) {
    setBusy(m.id);
    setActionError(null);
    try {
      await (m.loaded ? unloadModel(m.id) : loadModel(m.id));
      setModels(await fetchAdminModels());
      setStatus(await fetchStatus());
    } catch (e) {
      setActionError((e as Error).message);
    } finally {
      setBusy(null);
    }
  }

  useEffect(() => {
    let alive = true;
    const refresh = () =>
      Promise.all([fetchStatus(), fetchAdminModels()])
        .then(([s, m]) => {
          if (!alive) return;
          setStatus(s);
          setModels(m);
          setError(null);
        })
        .catch((e: Error) => alive && setError(e.message));
    refresh();
    const timer = setInterval(refresh, 3000);
    return () => {
      alive = false;
      clearInterval(timer);
    };
  }, []);

  return (
    <div className="flex flex-col h-full">
      <header className="flex items-center gap-3 px-4 h-14 border-b border-lh-border bg-lh-header">
        <button className="md:hidden text-lh-muted hover:text-lh-text" onClick={onOpenSidebar} aria-label="Open sidebar">
          <Menu size={20} />
        </button>
        <h1 className="font-semibold">Server & models</h1>
        <span className={clsx('ml-auto flex items-center gap-2 text-xs', error ? 'text-red-400' : 'text-lh-accent')}>
          <span className={clsx('w-2 h-2 rounded-full', error ? 'bg-red-500' : 'bg-lh-accent')} />
          {error ?? 'Online'}
        </span>
      </header>

      <main className="flex-1 overflow-y-auto">
        <div className="max-w-4xl mx-auto p-4 space-y-6">
          <section className="grid grid-cols-2 sm:grid-cols-4 gap-3">
            <Stat label="Uptime" value={status ? formatUptime(status.uptimeSeconds) : '—'} />
            <Stat label="Active requests" value={status?.activeRequests.length ?? '—'} />
            <Stat label="Queued" value={status?.queueSize ?? '—'} />
            <Stat label="Engines ready" value={status ? `${status.engines.filter((e) => e.isReady).length}/${status.engines.length}` : '—'} />
          </section>

          <section className="p-4 rounded-xl bg-lh-card border border-lh-border space-y-4">
            <div>
              <h2 className="font-semibold">Open on another device</h2>
              <p className="text-sm text-lh-muted mt-1">Devices on the same Wi-Fi can open the WebGUI at:</p>
              <div className="mt-2 space-y-2">
                {status?.hostnameUrl && (
                  <>
                    <CopyRow text={status.hostnameUrl} copied={copied === status.hostnameUrl} onCopy={copy} />
                    <p className="text-xs text-lh-muted">Name works on computers, Macs and iPhones. On Android phones use the IP below.</p>
                  </>
                )}
                {(status?.urls.length ? status.urls : [window.location.origin]).map((url) => (
                  <CopyRow key={url} text={url} copied={copied === url} onCopy={copy} />
                ))}
              </div>
            </div>
            <div>
              <h2 className="font-semibold">Connect a client</h2>
              <p className="text-sm text-lh-muted mt-1">
                Any OpenAI-compatible tool (OpenCode, Continue, Cline) can use this base URL.
              </p>
              <div className="mt-2">
                <CopyRow text={baseUrl} copied={copied === baseUrl} onCopy={copy} />
              </div>
            </div>
          </section>

          <section>
            <h2 className="font-semibold mb-3">Engines</h2>
            <div className="grid sm:grid-cols-2 gap-3">
              {status?.engines.map((e) => (
                <div key={e.engineId} className="p-4 rounded-xl bg-lh-card border border-lh-border">
                  <div className="flex items-center justify-between">
                    <span className="font-mono text-sm">{e.engineId}</span>
                    <span className={clsx('text-xs px-2 py-0.5 rounded-full', e.isReady ? 'bg-lh-accent/15 text-lh-accent' : 'bg-lh-elevated text-lh-muted')}>
                      {e.isReady ? 'Ready' : 'Idle'}
                    </span>
                  </div>
                  <div className="mt-2 text-sm text-lh-muted">
                    Model: <span className="text-lh-text">{e.loadedModelId ?? 'none'}</span> · Memory: {formatBytes(e.memoryUsageBytes)}
                    {e.accelerator && (
                      <>
                        {' '}· Runs on: <span className="text-lh-text">{e.accelerator}</span>
                      </>
                    )}
                  </div>
                </div>
              ))}
            </div>
          </section>

          <section>
            <h2 className="font-semibold mb-3">Models</h2>
            {actionError && <p className="mb-3 text-sm text-red-400">{actionError}</p>}
            <div className="rounded-xl border border-lh-border overflow-x-auto">
              <table className="w-full text-sm">
                <thead className="bg-lh-card text-lh-muted text-left">
                  <tr>
                    <th className="px-4 py-2 font-medium">Model</th>
                    <th className="px-4 py-2 font-medium">Quant</th>
                    <th className="px-4 py-2 font-medium">Size</th>
                    <th className="px-4 py-2 font-medium">Engine</th>
                    <th className="px-4 py-2 font-medium">Status</th>
                    <th className="px-4 py-2 font-medium" />
                  </tr>
                </thead>
                <tbody>
                  {models.map((m) => (
                    <tr key={m.id} className="border-t border-lh-border">
                      <td className="px-4 py-2.5">
                        <div>{m.name}</div>
                        <div className="text-xs text-lh-muted font-mono">{m.id}</div>
                      </td>
                      <td className="px-4 py-2.5 font-mono text-xs">{m.quantization ?? '—'}</td>
                      <td className="px-4 py-2.5">{formatBytes(m.fileSizeBytes)}</td>
                      <td className="px-4 py-2.5 font-mono text-xs">{m.engineId}</td>
                      <td className="px-4 py-2.5">
                        <span
                          className={clsx(
                            'text-xs px-2 py-0.5 rounded-full',
                            m.loaded ? 'bg-lh-accent/15 text-lh-accent' : m.downloaded ? 'bg-lh-purple/15 text-lh-purple' : 'bg-lh-elevated text-lh-muted',
                          )}
                        >
                          {m.loaded ? 'Loaded' : m.downloaded ? 'Installed' : 'Available'}
                        </span>
                        {m.apiEnabled && <span className="ml-1.5 text-xs text-lh-muted">API</span>}
                      </td>
                      <td className="px-4 py-2.5 text-right">
                        {m.downloaded && (
                          <button
                            onClick={() => toggle(m)}
                            disabled={busy !== null}
                            className={clsx(
                              'px-3 py-1.5 text-xs rounded-lg disabled:opacity-50',
                              m.loaded ? 'bg-lh-elevated hover:bg-lh-border' : 'bg-lh-accent text-black font-medium hover:opacity-90',
                            )}
                          >
                            {busy === m.id ? (m.loaded ? 'Unloading…' : 'Loading…') : m.loaded ? 'Unload' : 'Load'}
                          </button>
                        )}
                      </td>
                    </tr>
                  ))}
                  {models.length === 0 && (
                    <tr>
                      <td colSpan={6} className="px-4 py-6 text-center text-lh-muted">
                        No models yet — download one from the Android app.
                      </td>
                    </tr>
                  )}
                </tbody>
              </table>
            </div>
          </section>
        </div>
      </main>
    </div>
  );
}
