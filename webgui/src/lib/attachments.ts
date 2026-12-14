import type { Attachment, Message } from '../store/chats';

/**
 * Local models read text only. Files bigger than the model's context are cut to the parts that
 * match the question when sent (lib/excerpts.ts), so this only guards the phone's memory.
 */
export const MAX_FILE_BYTES = 20 * 1024 * 1024;

const LANG: Record<string, string> = {
  ts: 'ts', tsx: 'tsx', js: 'js', jsx: 'jsx', kt: 'kotlin', kts: 'kotlin', java: 'java', py: 'python',
  rs: 'rust', go: 'go', c: 'c', h: 'c', cpp: 'cpp', hpp: 'cpp', cs: 'csharp', swift: 'swift', rb: 'ruby',
  php: 'php', sh: 'bash', ps1: 'powershell', json: 'json', yaml: 'yaml', yml: 'yaml', toml: 'toml',
  xml: 'xml', html: 'html', css: 'css', sql: 'sql', md: 'markdown', csv: 'csv',
};

/** Reads a text file, or returns why it cannot be attached. */
export async function readTextFile(file: File): Promise<Attachment | string> {
  if (file.size > MAX_FILE_BYTES) {
    return `${file.name} is ${Math.round(file.size / 1024 / 1024)} MB; text files up to ${MAX_FILE_BYTES / 1024 / 1024} MB can be attached.`;
  }
  const text = await file.text();
  // NUL bytes or many undecodable characters mean a binary file (image, PDF, archive...).
  const bad = (text.match(/�/g)?.length ?? 0) + (text.includes('\u0000') ? 100 : 0);
  if (bad > Math.max(8, text.length / 100)) {
    return `${file.name} is not a text file. Local models read text only: attach code, notes, CSV, JSON and similar files.`;
  }
  return { name: file.name, text };
}

/** Web results as the model sees them, numbered so it can cite [1], [2]... */
function webBlock(web: NonNullable<Message['web']>): string {
  const today = new Date().toISOString().slice(0, 10);
  if (web.results.length === 0) return `A web search for "${web.query}" (today is ${today}) found nothing. Say so if the question needs current information.`;
  const list = web.results.map((r, i) => `[${i + 1}] ${r.title}\n${r.url}\n${r.snippet}`).join('\n\n');
  return `Web search results for "${web.query}" (today is ${today}):\n\n${list}\n\nAnswer the question below using these results where they help, and cite them like [1]. If they do not answer it, say so.`;
}

/**
 * What the model receives for a user message: web results, attached files, then the typed text.
 * Only the newest message carries its web results; older answers already used theirs.
 */
export function messageForModel(m: Message, withWeb = false): string {
  const parts: string[] = [];
  if (withWeb && m.web) parts.push(webBlock(m.web));
  parts.push(filesAndText(m));
  return parts.filter(Boolean).join('\n\n');
}

function filesAndText(m: Message): string {
  if (!m.files?.length) return m.content;
  const blocks = m.files.map((f) => {
    const lang = LANG[f.name.split('.').pop()?.toLowerCase() ?? ''] ?? '';
    const note = f.excerpt
      ? ` (too long to read whole: ${f.excerpt.shown} of ${f.excerpt.total} parts, the ones matching the question; […] marks skipped text)`
      : '';
    return `File: ${f.name}${note}\n\`\`\`${lang}\n${f.text.replace(/\s+$/, '')}\n\`\`\``;
  });
  return [...blocks, m.content].filter(Boolean).join('\n\n');
}
