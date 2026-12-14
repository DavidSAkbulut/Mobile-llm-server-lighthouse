import { useCallback, useEffect, useState } from 'react';
import type { SearchResult } from '../api/client';
import * as storage from '../lib/storage';

/** A text file attached to a user message; its text is sent to the model with the message. */
export interface Attachment {
  name: string;
  text: string;
  /** Set when the file was too big for the model and only the parts matching the question were sent. */
  excerpt?: { shown: number; total: number };
}

export interface Message {
  role: 'user' | 'assistant';
  content: string;
  files?: Attachment[];
  /** Web results found for this user message; sent to the model with it and shown as sources. */
  web?: { query: string; results: SearchResult[] };
  error?: boolean;
}

export interface Chat {
  id: string;
  title: string;
  messages: Message[];
  updatedAt: number;
}

const STORAGE_KEY = 'lighthouse.chats';

function load(): Chat[] {
  try {
    return JSON.parse(storage.getItem(STORAGE_KEY) ?? '[]');
  } catch {
    return [];
  }
}

// crypto.randomUUID only exists in secure contexts; phones on the LAN are plain http://.
function newId(): string {
  return Date.now().toString(36) + Math.random().toString(36).slice(2, 10);
}

function titleFrom(messages: Message[]): string {
  const user = messages.find((m) => m.role === 'user');
  const first = user?.content.trim() || user?.files?.map((f) => f.name).join(', ') || '';
  return first ? first.slice(0, 48) : 'New chat';
}

/** Conversations live on the device (localStorage, or the app's own storage in the Chat tab), like Open WebUI's local mode. */
export function useChats() {
  const [chats, setChats] = useState<Chat[]>(load);
  const [activeId, setActiveId] = useState<string | null>(() => load()[0]?.id ?? null);

  useEffect(() => {
    storage.setItem(STORAGE_KEY, JSON.stringify(chats));
  }, [chats]);

  const newChat = useCallback(() => setActiveId(null), []);

  const deleteChat = useCallback((id: string) => {
    setChats((cs) => cs.filter((c) => c.id !== id));
    setActiveId((current) => (current === id ? null : current));
  }, []);

  /** Updates a chat's messages, creating the chat on first use. Returns the chat id. */
  const updateMessages = useCallback((id: string | null, fn: (messages: Message[]) => Message[]): string => {
    const chatId = id ?? newId();
    setChats((cs) => {
      const existing = cs.find((c) => c.id === chatId);
      const messages = fn(existing?.messages ?? []);
      const updated: Chat = { id: chatId, title: titleFrom(messages), messages, updatedAt: Date.now() };
      return [updated, ...cs.filter((c) => c.id !== chatId)];
    });
    if (id === null) setActiveId(chatId);
    return chatId;
  }, []);

  const active = chats.find((c) => c.id === activeId) ?? null;
  return { chats, active, activeId, setActiveId, newChat, deleteChat, updateMessages };
}
