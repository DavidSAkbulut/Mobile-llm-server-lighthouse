import type { Attachment } from '../store/chats';

/**
 * Files larger than what the model can read at once are cut to the parts that best match the
 * question (BM25 keyword ranking, no model needed), so big files can be attached and asked about.
 */

/** First guess of characters per token (Turkish, code and digits tokenize worse than English); the server corrects it. */
export const CHARS_PER_TOKEN = 2;
/** Tokens kept free for the answer. */
const ANSWER_TOKENS = 1024;
/**
 * At most this many tokens of file text per message, even with a large context: a phone reads
 * the prompt at tens to hundreds of tokens a second, so more means minutes of waiting.
 */
export const MAX_FILE_TOKENS = 4000;
const CHUNK_CHARS = 1200;

/** Characters of file text that fit, given the model's context and what the chat already holds. */
export function fileBudget(contextLength: number, otherChars: number): number {
  const tokens = contextLength - ANSWER_TOKENS - Math.ceil(otherChars / CHARS_PER_TOKEN);
  return Math.max(2000, Math.floor(Math.min(tokens, MAX_FILE_TOKENS) * CHARS_PER_TOKEN));
}

function words(text: string): string[] {
  return text.toLocaleLowerCase('tr').match(/[\p{L}\p{N}_]{2,}/gu) ?? [];
}

/** Splits on line ends near [CHUNK_CHARS] so rows and paragraphs stay whole. */
export function chunk(text: string): string[] {
  const parts: string[] = [];
  let start = 0;
  while (start < text.length) {
    let end = Math.min(text.length, start + CHUNK_CHARS);
    if (end < text.length) {
      const nl = text.lastIndexOf('\n', end);
      if (nl > start + CHUNK_CHARS / 2) end = nl + 1;
    }
    parts.push(text.slice(start, end));
    start = end;
  }
  return parts;
}

/** BM25 score of each chunk for the question's words. */
function scores(chunks: string[], question: string): number[] {
  const terms = [...new Set(words(question))];
  const docs = chunks.map((c) => {
    const counts = new Map<string, number>();
    const ws = words(c);
    for (const w of ws) counts.set(w, (counts.get(w) ?? 0) + 1);
    return { counts, len: ws.length };
  });
  const avg = docs.reduce((s, d) => s + d.len, 0) / Math.max(1, docs.length);
  const idf = new Map(terms.map((t) => {
    const n = docs.filter((d) => d.counts.has(t)).length;
    return [t, Math.log(1 + (docs.length - n + 0.5) / (n + 0.5))];
  }));
  return docs.map((d) => terms.reduce((s, t) => {
    const f = d.counts.get(t) ?? 0;
    return s + (idf.get(t) ?? 0) * (f * 2.2) / (f + 1.2 * (0.25 + 0.75 * d.len / Math.max(1, avg)));
  }, 0));
}

/** The file cut to [budget] characters: its start (headers, titles) plus the best-matching parts, in file order. */
export function excerpt(file: Attachment, question: string, budget: number): Attachment {
  if (file.text.length <= budget) return file;
  const chunks = chunk(file.text);
  const ranked = scores(chunks, question)
    .map((score, i) => ({ score, i }))
    .sort((a, b) => b.score - a.score || a.i - b.i);
  // The start (headers, titles) first, when it fits.
  const keep = new Set<number>(chunks[0].length <= budget ? [0] : []);
  let used = keep.size ? chunks[0].length : 0;
  for (const { i } of ranked) {
    if (keep.has(i)) continue;
    if (used + chunks[i].length > budget) continue;
    keep.add(i);
    used += chunks[i].length;
  }
  const order = [...keep].sort((a, b) => a - b);
  const text = order.map((i, n) => (n > 0 && order[n - 1] !== i - 1 ? '[…]\n' : '') + chunks[i]).join('');
  return { name: file.name, text, excerpt: { shown: order.length, total: chunks.length } };
}

/** Fits all attachments into [budget], sharing it in proportion to their sizes. */
export function fitFiles(files: Attachment[], question: string, budget: number): Attachment[] {
  const total = files.reduce((s, f) => s + f.text.length, 0);
  if (total <= budget) return files;
  return files.map((f) => excerpt(f, question, Math.floor(budget * (f.text.length / total))));
}
