// API client — connects the React WebGUI to the Android LLM server.
// Base URL is injected at runtime from the server config (served as window.__SERVER_CONFIG__).

export interface ServerConfig {
  baseUrl: string;
  apiKey: string;
}

export function getBaseUrl(): string {
  if (typeof window !== 'undefined' && (window as any).__SERVER_CONFIG__) {
    return (window as any).__SERVER_CONFIG__.baseUrl;
  }
  // Dev fallback
  return 'http://localhost:8080';
}

export async function fetchModels() {
  const res = await fetch(`${getBaseUrl()}/v1/models`);
  return res.json();
}

export async function* streamChatCompletion(params: {
  model: string;
  messages: { role: string; content: string }[];
  temperature?: number;
  apiKey?: string;
}) {
  const res = await fetch(`${getBaseUrl()}/v1/chat/completions`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Authorization: `Bearer ${params.apiKey ?? 'local'}`,
    },
    body: JSON.stringify({ ...params, stream: true }),
  });

  if (!res.ok) throw new Error(`HTTP ${res.status}`);

  const reader = res.body!.getReader();
  const decoder = new TextDecoder();
  let buffer = '';

  while (true) {
    const { done, value } = await reader.read();
    if (done) break;
    buffer += decoder.decode(value, { stream: true });

    const lines = buffer.split('\n');
    buffer = lines.pop() ?? '';

    for (const line of lines) {
      if (!line.startsWith('data: ')) continue;
      const data = line.slice(6).trim();
      if (data === '[DONE]') return;
      yield JSON.parse(data);
    }
  }
}
