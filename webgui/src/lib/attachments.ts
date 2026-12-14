import type { Attachment, Message } from '../store/chats';

/** Local models read text only. Larger files are refused: they would not fit the context anyway. */
export const MAX_FILE_BYTES = 256 * 1024;

const LANG: Record<string, string> = {
  ts: 'ts', tsx: 'tsx', js: 'js', jsx: 'jsx', kt: 'kotlin', kts: 'kotlin', java: 'java', py: 'python',
  rs: 'rust', go: 'go', c: 'c', h: 'c', cpp: 'cpp', hpp: 'cpp', cs: 'csharp', swift: 'swift', rb: 'ruby',
  php: 'php', sh: 'bash', ps1: 'powershell', json: 'json', yaml: 'yaml', yml: 'yaml', toml: 'toml',
  xml: 'xml', html: 'html', css: 'css', sql: 'sql', md: 'markdown', csv: 'csv',
};

/** Reads a text file, or returns why it cannot be attached. */
export async function readTextFile(file: File): Promise<Attachment | string> {
  if (file.size > MAX_FILE_BYTES) {
    return `${file.name} is ${Math.round(file.size / 1024)} KB; files up to ${MAX_FILE_BYTES / 1024} KB can be attached.`;
  }
  const text = await file.text();
  // NUL bytes or many undecodable characters mean a binary file (image, PDF, archive...).
  const bad = (text.match(/�/g)?.length ?? 0) + (text.includes('\u0000') ? 100 : 0);
  if (bad > Math.max(8, text.length / 100)) {
    return `${file.name} is not a text file. Local models read text only: attach code, notes, CSV, JSON and similar files.`;
  }
  return { name: file.name, text };
}

/** What the model receives for a user message: attached files first, then the typed text. */
export function messageForModel(m: Message): string {
  if (!m.files?.length) return m.content;
  const blocks = m.files.map((f) => {
    const lang = LANG[f.name.split('.').pop()?.toLowerCase() ?? ''] ?? '';
    return `File: ${f.name}\n\`\`\`${lang}\n${f.text.replace(/\s+$/, '')}\n\`\`\``;
  });
  return [...blocks, m.content].filter(Boolean).join('\n\n');
}
