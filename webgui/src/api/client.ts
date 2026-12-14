// API client for the LLM-Mobile-Lighthouse server. The WebGUI is served by the same Ktor
// server it talks to, so requests are same-origin; `npm run dev` proxies them (vite.config.ts).

export interface ModelDescriptor {
  id: string;
  name: string;
  repository: string;
  filename: string;
  format: 'GGUF' | 'MLC' | 'EXECUTORCH';
  engineId: string;
  quantization?: string;
  fileSizeBytes?: number;
  contextLength?: number;
  license?: string;
  downloaded: boolean;
  loaded: boolean;
  apiEnabled: boolean;
}

export interface EngineStatus {
  engineId: string;
  isReady: boolean;
  loadedModelId?: string;
  memoryUsageBytes: number;
  accelerator?: string;
}

export interface AdminStatus {
  name: string;
  hostnameUrl?: string;
  urls: string[];
  uptimeSeconds: number;
  queueSize: number;
  activeRequests: string[];
  engines: EngineStatus[];
  /** True when web search is on in the app. */
  webSearch?: boolean;
}

export interface SearchResult {
  title: string;
  url: string;
  snippet: string;
}

export interface ChatTurn {
  role: 'system' | 'user' | 'assistant';
  content: string;
}

export class ApiError extends Error {
  constructor(public status: number, message: string) {
    super(message);
  }
}

const API_KEY_STORAGE = 'lighthouse.apiKey';

/** Set by the Android app when the WebGUI runs inside it (Chat tab); it knows the current key. */
type AppBridge = { apiKey(): string };

function appBridge(): AppBridge | undefined {
  return (window as { LighthouseApp?: AppBridge }).LighthouseApp;
}

/** True inside the Android app's Chat tab, where the app supplies the key itself. */
export function inApp(): boolean {
  return appBridge() !== undefined;
}

export function getApiKey(): string {
  const app = appBridge();
  if (app) return app.apiKey();
  return localStorage.getItem(API_KEY_STORAGE) ?? '';
}

export function setApiKey(key: string) {
  if (key) localStorage.setItem(API_KEY_STORAGE, key);
  else localStorage.removeItem(API_KEY_STORAGE);
}

export function getBaseUrl(): string {
  return (window as { __SERVER_CONFIG__?: { baseUrl: string } }).__SERVER_CONFIG__?.baseUrl ?? '';
}

function headers(json = false): Record<string, string> {
  const h: Record<string, string> = {};
  if (json) h['Content-Type'] = 'application/json';
  const key = getApiKey();
  if (key) h.Authorization = `Bearer ${key}`;
  return h;
}

/** Fired on every 401 so the app can ask for the key (App.tsx shows the dialog). */
export const UNAUTHORIZED_EVENT = 'lighthouse:unauthorized';

async function toError(res: Response): Promise<ApiError> {
  if (res.status === 401) {
    window.dispatchEvent(new Event(UNAUTHORIZED_EVENT));
    return new ApiError(401, getApiKey() ? 'The API key is wrong or was changed on the phone.' : 'This server requires an API key.');
  }
  let message = `HTTP ${res.status}`;
  try {
    const body = await res.json();
    message = body?.error?.message ?? message;
  } catch {
    // non-JSON error body
  }
  return new ApiError(res.status, message);
}

async function getJson<T>(path: string): Promise<T> {
  const res = await fetch(getBaseUrl() + path, { headers: headers() });
  if (!res.ok) throw await toError(res);
  return res.json();
}

export const fetchModels = () => getJson<{ data: { id: string }[] }>('/v1/models').then((r) => r.data.map((m) => m.id));
export const fetchStatus = () => getJson<AdminStatus>('/admin/v1/status');
/** Searches the web through the phone: browsers cannot call search sites directly (CORS). */
export const searchWeb = (q: string, count = 5) =>
  getJson<{ query: string; results: SearchResult[] }>(`/admin/v1/search?q=${encodeURIComponent(q)}&count=${count}`).then((r) => r.results);
export const fetchAdminModels = () => getJson<ModelDescriptor[]>('/admin/v1/models');

async function postAction(path: string): Promise<void> {
  const res = await fetch(getBaseUrl() + path, { method: 'POST', headers: headers() });
  if (!res.ok) throw await toError(res);
}

/** Loads a model on the phone (replacing the loaded one). Takes seconds for large models. */
export const loadModel = (id: string) => postAction(`/admin/v1/models/${encodeURIComponent(id)}/load`);
export const unloadModel = (id: string) => postAction(`/admin/v1/models/${encodeURIComponent(id)}/unload`);

/** Yields content deltas from an OpenAI-style SSE stream. */
export async function* streamChatCompletion(params: {
  model: string;
  messages: ChatTurn[];
  temperature?: number;
  signal?: AbortSignal;
}): AsyncGenerator<string> {
  const res = await fetch(`${getBaseUrl()}/v1/chat/completions`, {
    method: 'POST',
    headers: headers(true),
    body: JSON.stringify({ model: params.model, messages: params.messages, temperature: params.temperature, stream: true }),
    signal: params.signal,
  });
  if (!res.ok) throw await toError(res);

  const reader = res.body!.getReader();
  const decoder = new TextDecoder();
  let buffer = '';

  while (true) {
    const { done, value } = await reader.read();
    if (done) return;
    buffer += decoder.decode(value, { stream: true });

    const lines = buffer.split(/\r?\n/);
    buffer = lines.pop() ?? '';

    for (const line of lines) {
      if (!line.startsWith('data: ')) continue;
      const data = line.slice(6).trim();
      if (data === '[DONE]') return;
      const event = JSON.parse(data);
      if (event.error) throw new ApiError(500, event.error.message);
      const delta: string | undefined = event.choices?.[0]?.delta?.content;
      if (delta) yield delta;
    }
  }
}
