import { useEffect, useRef, useState } from 'react';
import { ArrowUp, FileText, Globe, Menu, Paperclip, Square, X } from 'lucide-react';
import clsx from 'clsx';
import Markdown from '../components/Markdown';
import { fetchAdminModels, fetchModels, fetchStatus, searchWeb, streamChatCompletion } from '../api/client';
import type { Attachment, Chat, Message } from '../store/chats';
import { messageForModel, readTextFile } from '../lib/attachments';
import { fileBudget, fitFiles } from '../lib/excerpts';
import * as storage from '../lib/storage';

const MODEL_STORAGE = 'lighthouse.model';
const WEB_STORAGE = 'lighthouse.web';
const SUGGESTIONS = [
  'Explain how this server runs an LLM on my phone',
  'Write a Kotlin coroutine that retries a request',
  'Summarize the pros and cons of Q4_K_M quantization',
];

function hostOf(url: string): string {
  try {
    return new URL(url).hostname.replace(/^www\./, '');
  } catch {
    return '';
  }
}

/**
 * From "The request is N tokens, but this model on this phone accepts at most M", the file
 * characters that should fit (leaving room for the answer), or null for any other error.
 */
function shrunkBudget(error: string, turns: { content: string }[], fileChars: number): number | null {
  const match = /request is (\d+) tokens.*at most (\d+)/.exec(error);
  if (!match || fileChars === 0) return null;
  const [asked, limit] = [Number(match[1]), Number(match[2])];
  const charsPerToken = turns.reduce((n, t) => n + t.content.length, 0) / asked;
  const budget = Math.floor(fileChars - (asked - (limit - 1024)) * charsPerToken * 1.15);
  return budget >= 500 ? budget : null;
}

interface Props {
  chat: Chat | null;
  updateMessages: (id: string | null, fn: (messages: Message[]) => Message[]) => string;
  onOpenSidebar: () => void;
}

export default function ChatPage({ chat, updateMessages, onOpenSidebar }: Props) {
  const [models, setModels] = useState<string[]>([]);
  const [model, setModel] = useState(() => storage.getItem(MODEL_STORAGE) ?? '');
  const [modelsError, setModelsError] = useState<string | null>(null);
  const [input, setInput] = useState('');
  const [files, setFiles] = useState<Attachment[]>([]);
  const [fileError, setFileError] = useState<string | null>(null);
  const fileInputRef = useRef<HTMLInputElement>(null);
  const [webAvailable, setWebAvailable] = useState(false);
  const [webOn, setWebOn] = useState(() => storage.getItem(WEB_STORAGE) === '1');
  const [searching, setSearching] = useState(false);
  const useWeb = webOn && webAvailable;
  const [streaming, setStreaming] = useState(false);
  const abortRef = useRef<AbortController | null>(null);
  // Set at once on send, before any await, so a double tap cannot send the same message twice.
  const sendingRef = useRef(false);
  const bottomRef = useRef<HTMLDivElement>(null);
  const textareaRef = useRef<HTMLTextAreaElement>(null);
  const messages = chat?.messages ?? [];

  useEffect(() => {
    const el = textareaRef.current;
    if (!el) return;
    el.style.height = 'auto';
    el.style.height = `${Math.min(el.scrollHeight, 192)}px`;
  }, [input]);

  // Poll so a model loaded on the phone (or on the Server page) shows up without a reload.
  useEffect(() => {
    let alive = true;
    const refresh = () => {
      fetchModels()
        .then((ids) => {
          if (!alive) return;
          setModels(ids);
          setModelsError(ids.length ? null : 'No model is loaded - load one in the app or on the Server page.');
          setModel((current) => (ids.includes(current) ? current : ids[0] ?? ''));
        })
        .catch((e: Error) => alive && setModelsError(e.message));
      fetchStatus()
        .then((s) => alive && setWebAvailable(!!s.webSearch))
        .catch(() => alive && setWebAvailable(false));
    };
    refresh();
    const timer = setInterval(refresh, 5000);
    return () => {
      alive = false;
      clearInterval(timer);
    };
  }, []);

  useEffect(() => {
    if (model) storage.setItem(MODEL_STORAGE, model);
  }, [model]);

  useEffect(() => {
    storage.setItem(WEB_STORAGE, webOn ? '1' : '0');
  }, [webOn]);

  useEffect(() => {
    bottomRef.current?.scrollIntoView({ block: 'end' });
  }, [messages]);

  useEffect(() => () => abortRef.current?.abort(), []);

  async function addFiles(list: FileList | File[]) {
    const errors: string[] = [];
    const added: Attachment[] = [];
    for (const file of Array.from(list)) {
      const result = await readTextFile(file);
      if (typeof result === 'string') errors.push(result);
      else added.push(result);
    }
    setFiles((current) => [...current, ...added]);
    setFileError(errors.length ? errors.join(' ') : null);
  }

  async function send(text: string) {
    const content = text.trim();
    if ((!content && files.length === 0) || streaming || sendingRef.current || !model) return;
    sendingRef.current = true;
    setInput('');
    const picked = files;
    setFiles([]);
    setFileError(null);
    // Big files are cut to the parts matching the question so they fit the model's context.
    const contextLength = await fetchAdminModels()
      .then((ms) => ms.find((m) => m.id === model)?.contextLength)
      .catch(() => undefined);
    const priorChars = messages.reduce((s, m) => s + messageForModel(m).length, 0) + content.length;
    let attached = fitFiles(picked, content, fileBudget(contextLength ?? 4096, priorChars));

    const history: Message[] = [...messages, { role: 'user', content, ...(attached.length ? { files: attached } : {}) }];
    const chatId = updateMessages(chat?.id ?? null, () => [...history, { role: 'assistant', content: '' }]);
    const setLast = (fn: (m: Message) => Message) =>
      updateMessages(chatId, (ms) => [...ms.slice(0, -1), fn(ms[ms.length - 1])]);

    const controller = new AbortController();
    abortRef.current = controller;
    setStreaming(true);
    try {
      if (useWeb && content) {
        setSearching(true);
        try {
          const query = content.slice(0, 400);
          const web = { query, results: await searchWeb(query) };
          // The results take room too: fit the files again with them counted.
          const webChars = messageForModel({ role: 'user', content: '', web }, true).length;
          attached = fitFiles(picked, content, fileBudget(contextLength ?? 4096, priorChars + webChars));
          const withWeb = { ...history[history.length - 1], web, ...(attached.length ? { files: attached } : {}) };
          history[history.length - 1] = withWeb;
          updateMessages(chatId, (ms) => ms.map((m, i) => (i === ms.length - 2 ? withWeb : m)));
        } catch (e) {
          throw new Error(`Web search failed: ${(e as Error).message}`);
        } finally {
          setSearching(false);
        }
        if (controller.signal.aborted) return;
      }
      for (let attempt = 0; ; attempt++) {
        const usable = history.filter((m) => !m.error);
        const turns = usable.map((m, i) => ({ role: m.role, content: messageForModel(m, i === usable.length - 1) }));
        try {
          for await (const delta of streamChatCompletion({ model, messages: turns, signal: controller.signal })) {
            setLast((m) => ({ ...m, content: m.content + delta }));
          }
          break;
        } catch (e) {
          // The server counts real tokens; when the files still do not fit, cut them by its count and retry.
          const fileChars = attached.reduce((n, f) => n + f.text.length, 0);
          const budget = shrunkBudget((e as Error).message, turns, fileChars);
          if (budget === null || attempt >= 2 || controller.signal.aborted) throw e;
          attached = fitFiles(picked, content, budget);
          const last = { ...history[history.length - 1], files: attached };
          history[history.length - 1] = last;
          updateMessages(chatId, (ms) => ms.map((m, i) => (i === ms.length - 2 ? last : m)));
        }
      }
    } catch (e) {
      if (!controller.signal.aborted) {
        setLast((m) => ({ ...m, content: (e as Error).message, error: true }));
      }
    } finally {
      setStreaming(false);
      sendingRef.current = false;
      abortRef.current = null;
    }
  }

  return (
    <div className="flex flex-col h-full">
      <header className="flex items-center gap-3 px-4 h-14 border-b border-lh-border bg-lh-header">
        <button className="md:hidden text-lh-muted hover:text-lh-text" onClick={onOpenSidebar} aria-label="Open sidebar">
          <Menu size={20} />
        </button>
        <select
          value={model}
          onChange={(e) => setModel(e.target.value)}
          disabled={models.length === 0}
          className="max-w-[60vw] px-3 py-1.5 text-sm rounded-lg bg-lh-card border border-lh-border focus:outline-none focus:border-lh-accent"
        >
          {models.length === 0 && <option value="">No models</option>}
          {models.map((id) => (
            <option key={id} value={id}>
              {id}
            </option>
          ))}
        </select>
        <span className={clsx('w-2 h-2 rounded-full', modelsError ? 'bg-red-500' : 'bg-lh-accent')} />
        {modelsError && <span className="text-xs text-red-400 truncate">{modelsError}</span>}
      </header>

      <main className="flex-1 overflow-y-auto">
        {messages.length === 0 ? (
          <div className="h-full flex flex-col items-center justify-center gap-6 px-4 text-center">
            <img src="/emblem.png" alt="" className="w-16 h-16 rounded-full" />
            <div>
              <h1 className="text-2xl font-semibold">How can I help?</h1>
              <p className="text-sm text-lh-muted mt-1">Running locally on your device - nothing leaves your network.</p>
            </div>
            <div className="grid gap-2 w-full max-w-xl sm:grid-cols-3">
              {SUGGESTIONS.map((s) => (
                <button
                  key={s}
                  onClick={() => send(s)}
                  disabled={!model}
                  className="p-3 text-left text-sm rounded-xl bg-lh-card border border-lh-border hover:border-lh-accent disabled:opacity-50"
                >
                  {s}
                </button>
              ))}
            </div>
          </div>
        ) : (
          <div className="max-w-3xl mx-auto px-4 py-6 space-y-6">
            {messages.map((m, i) =>
              m.role === 'user' ? (
                <div key={i} className="flex justify-end">
                  <div className="max-w-[85%] px-4 py-2.5 rounded-2xl bg-lh-elevated whitespace-pre-wrap text-[15px] leading-7">
                    {m.files?.map((f, j) => (
                      <div key={j} className="flex items-center gap-1.5 text-sm text-lh-muted">
                        <FileText size={14} /> {f.name}
                        {f.excerpt && (
                          <span title="Too long for the model: only the parts matching the question were sent.">
                            · {f.excerpt.shown}/{f.excerpt.total} parts
                          </span>
                        )}
                      </div>
                    ))}
                    {m.content}
                  </div>
                </div>
              ) : (
                <div key={i} className="flex gap-3">
                  <img src="/emblem.png" alt="" className="w-7 h-7 rounded-full mt-1 shrink-0" />
                  <div className={clsx('flex-1 min-w-0', m.error && 'text-red-400')}>
                    {m.content ? (
                      <Markdown text={m.content} />
                    ) : searching && i === messages.length - 1 ? (
                      <span className="flex items-center gap-2 text-sm text-lh-muted">
                        <Globe size={15} className="animate-pulse text-lh-accent" /> Searching the web...
                      </span>
                    ) : (
                      <span className="inline-block w-2 h-5 mt-1 bg-lh-accent animate-pulse" />
                    )}
                    {!m.error && messages[i - 1]?.web && messages[i - 1].web!.results.length > 0 && (
                      <div className="mt-3 pt-2 border-t border-lh-border">
                        <div className="text-xs text-lh-muted mb-1">Sources</div>
                        <ol className="space-y-0.5 text-sm">
                          {messages[i - 1].web!.results.map((r, j) => (
                            <li key={j} className="truncate">
                              <span className="text-lh-muted">[{j + 1}]</span>{' '}
                              <a href={r.url} target="_blank" rel="noopener noreferrer" className="text-lh-accent hover:underline">
                                {r.title}
                              </a>{' '}
                              <span className="text-lh-muted text-xs">{hostOf(r.url)}</span>
                            </li>
                          ))}
                        </ol>
                      </div>
                    )}
                  </div>
                </div>
              ),
            )}
            <div ref={bottomRef} />
          </div>
        )}
      </main>

      <footer className="px-4 pb-4 pt-2">
        {(files.length > 0 || fileError) && (
          <div className="max-w-3xl mx-auto mb-2 space-y-1.5">
            {files.length > 0 && (
              <div className="flex flex-wrap gap-1.5">
                {files.map((f, i) => (
                  <span key={i} className="flex items-center gap-1.5 pl-2.5 pr-1.5 py-1 text-xs rounded-lg bg-lh-card border border-lh-border">
                    <FileText size={13} className="text-lh-accent" />
                    {f.name}
                    <span className="text-lh-muted">{Math.max(1, Math.round(f.text.length / 1024))} KB</span>
                    <button
                      type="button"
                      onClick={() => setFiles((fs) => fs.filter((_, j) => j !== i))}
                      aria-label={`Remove ${f.name}`}
                      className="text-lh-muted hover:text-lh-text"
                    >
                      <X size={13} />
                    </button>
                  </span>
                ))}
              </div>
            )}
            {fileError && <p className="text-xs text-red-400">{fileError}</p>}
          </div>
        )}
        <form
          className="max-w-3xl mx-auto flex items-end gap-2 p-2 rounded-2xl bg-lh-card border border-lh-border focus-within:border-lh-accent"
          onSubmit={(e) => {
            e.preventDefault();
            send(input);
          }}
          onDragOver={(e) => e.preventDefault()}
          onDrop={(e) => {
            e.preventDefault();
            if (e.dataTransfer.files.length) addFiles(e.dataTransfer.files);
          }}
        >
          <input
            ref={fileInputRef}
            type="file"
            multiple
            className="hidden"
            onChange={(e) => {
              if (e.target.files) addFiles(e.target.files);
              e.target.value = '';
            }}
          />
          <button
            type="button"
            onClick={() => fileInputRef.current?.click()}
            className="p-2 rounded-xl text-lh-muted hover:text-lh-text hover:bg-lh-elevated"
            aria-label="Attach text files"
            title="Attach text files (code, notes, CSV, JSON). The model reads their text."
          >
            <Paperclip size={18} />
          </button>
          <button
            type="button"
            onClick={() => webAvailable && setWebOn((on) => !on)}
            aria-pressed={useWeb}
            className={clsx(
              'flex items-center gap-1 px-2 py-2 rounded-xl text-sm',
              useWeb ? 'bg-lh-accent/15 text-lh-accent' : 'text-lh-muted hover:text-lh-text hover:bg-lh-elevated',
              !webAvailable && 'opacity-40 cursor-not-allowed',
            )}
            title={
              webAvailable
                ? useWeb
                  ? 'Web search is on: the phone searches the internet and the model answers from the results.'
                  : 'Search the web before answering'
                : 'Web search is off. Turn it on in the app (Server tab).'
            }
          >
            <Globe size={18} />
            <span className="hidden sm:inline">Web</span>
          </button>
          <textarea
            ref={textareaRef}
            value={input}
            onChange={(e) => setInput(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) {
                e.preventDefault();
                send(input);
              }
            }}
            rows={1}
            placeholder={model ? `Message ${model}` : 'Load a model on the server to start'}
            className="flex-1 max-h-48 px-2 py-1.5 bg-transparent resize-none text-[15px] focus:outline-none"
          />
          {streaming ? (
            <button
              type="button"
              onClick={() => abortRef.current?.abort()}
              className="p-2 rounded-xl bg-lh-elevated hover:bg-lh-border"
              aria-label="Stop generating"
            >
              <Square size={18} />
            </button>
          ) : (
            <button
              type="submit"
              disabled={(!input.trim() && files.length === 0) || !model}
              className="p-2 rounded-xl bg-lh-accent text-black disabled:opacity-40"
              aria-label="Send"
            >
              <ArrowUp size={18} />
            </button>
          )}
        </form>
        <p className="mt-2 text-center text-[11px] text-lh-muted">Answers come from a local model and can be wrong.</p>
      </footer>
    </div>
  );
}
