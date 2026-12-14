import { useEffect, useRef, useState } from 'react';
import { ArrowUp, FileText, Menu, Paperclip, Square, X } from 'lucide-react';
import clsx from 'clsx';
import Markdown from '../components/Markdown';
import { fetchModels, streamChatCompletion } from '../api/client';
import type { Attachment, Chat, Message } from '../store/chats';
import { messageForModel, readTextFile } from '../lib/attachments';

const MODEL_STORAGE = 'lighthouse.model';
const SUGGESTIONS = [
  'Explain how this server runs an LLM on my phone',
  'Write a Kotlin coroutine that retries a request',
  'Summarize the pros and cons of Q4_K_M quantization',
];

interface Props {
  chat: Chat | null;
  updateMessages: (id: string | null, fn: (messages: Message[]) => Message[]) => string;
  onOpenSidebar: () => void;
}

export default function ChatPage({ chat, updateMessages, onOpenSidebar }: Props) {
  const [models, setModels] = useState<string[]>([]);
  const [model, setModel] = useState(() => localStorage.getItem(MODEL_STORAGE) ?? '');
  const [modelsError, setModelsError] = useState<string | null>(null);
  const [input, setInput] = useState('');
  const [files, setFiles] = useState<Attachment[]>([]);
  const [fileError, setFileError] = useState<string | null>(null);
  const fileInputRef = useRef<HTMLInputElement>(null);
  const [streaming, setStreaming] = useState(false);
  const abortRef = useRef<AbortController | null>(null);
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
    const refresh = () =>
      fetchModels()
        .then((ids) => {
          if (!alive) return;
          setModels(ids);
          setModelsError(ids.length ? null : 'No model is loaded — load one in the app or on the Server page.');
          setModel((current) => (ids.includes(current) ? current : ids[0] ?? ''));
        })
        .catch((e: Error) => alive && setModelsError(e.message));
    refresh();
    const timer = setInterval(refresh, 5000);
    return () => {
      alive = false;
      clearInterval(timer);
    };
  }, []);

  useEffect(() => {
    if (model) localStorage.setItem(MODEL_STORAGE, model);
  }, [model]);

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
    if ((!content && files.length === 0) || streaming || !model) return;
    setInput('');
    const attached = files;
    setFiles([]);
    setFileError(null);

    const history: Message[] = [...messages, { role: 'user', content, ...(attached.length ? { files: attached } : {}) }];
    const chatId = updateMessages(chat?.id ?? null, () => [...history, { role: 'assistant', content: '' }]);
    const setLast = (fn: (m: Message) => Message) =>
      updateMessages(chatId, (ms) => [...ms.slice(0, -1), fn(ms[ms.length - 1])]);

    const controller = new AbortController();
    abortRef.current = controller;
    setStreaming(true);
    try {
      const turns = history.filter((m) => !m.error).map((m) => ({ role: m.role, content: messageForModel(m) }));
      for await (const delta of streamChatCompletion({ model, messages: turns, signal: controller.signal })) {
        setLast((m) => ({ ...m, content: m.content + delta }));
      }
    } catch (e) {
      if (!controller.signal.aborted) {
        setLast((m) => ({ ...m, content: (e as Error).message, error: true }));
      }
    } finally {
      setStreaming(false);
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
                    ) : (
                      <span className="inline-block w-2 h-5 mt-1 bg-lh-accent animate-pulse" />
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
