import { useState } from 'react';
import { NavLink } from 'react-router-dom';
import clsx from 'clsx';
import { KeyRound, MessageSquare, Plus, Server, Trash2, X } from 'lucide-react';
import type { Chat } from '../store/chats';
import { getApiKey, inApp, setApiKey } from '../api/client';

interface Props {
  chats: Chat[];
  activeId: string | null;
  onSelect: (id: string) => void;
  onNew: () => void;
  onDelete: (id: string) => void;
  onClose: () => void;
}

export default function Sidebar({ chats, activeId, onSelect, onNew, onDelete, onClose }: Props) {
  const [key, setKey] = useState(getApiKey);
  const [saved, setSaved] = useState(false);

  const navClass = ({ isActive }: { isActive: boolean }) =>
    clsx(
      'flex items-center gap-2 px-3 py-2 rounded-lg text-sm',
      isActive ? 'bg-lh-elevated text-lh-text' : 'text-lh-muted hover:bg-lh-card hover:text-lh-text',
    );

  return (
    <aside className="flex flex-col w-72 h-full bg-lh-sidebar border-r border-lh-border">
      <div className="flex items-center gap-3 px-4 h-14 border-b border-lh-border">
        <img src="/emblem.png" alt="" className="w-8 h-8 rounded-full" />
        <div className="flex-1 min-w-0">
          <div className="text-sm font-semibold truncate">LLM-Mobile-Lighthouse</div>
          <div className="text-[11px] text-lh-muted">Local AI on your network</div>
        </div>
        <button className="md:hidden text-lh-muted hover:text-lh-text" onClick={onClose} aria-label="Close sidebar">
          <X size={18} />
        </button>
      </div>

      <div className="p-3 space-y-1">
        <NavLink
          to="/"
          onClick={onNew}
          className="flex items-center justify-center gap-2 w-full px-3 py-2 rounded-lg text-sm font-medium bg-lh-accent text-black hover:brightness-110"
        >
          <Plus size={16} /> New chat
        </NavLink>
        <NavLink to="/" end className={navClass}>
          <MessageSquare size={16} /> Chat
        </NavLink>
        <NavLink to="/server" className={navClass}>
          <Server size={16} /> Server & models
        </NavLink>
      </div>

      <div className="px-4 pt-2 pb-1 text-[11px] uppercase tracking-wider text-lh-muted">History</div>
      <nav className="flex-1 overflow-y-auto px-2 pb-2 space-y-0.5">
        {chats.length === 0 && <div className="px-3 py-2 text-xs text-lh-muted">No conversations yet</div>}
        {chats.map((chat) => (
          <div
            key={chat.id}
            className={clsx(
              'group flex items-center gap-2 px-3 py-2 rounded-lg text-sm cursor-pointer',
              chat.id === activeId ? 'bg-lh-elevated' : 'hover:bg-lh-card',
            )}
            onClick={() => onSelect(chat.id)}
          >
            <span className="flex-1 truncate">{chat.title}</span>
            <button
              className="opacity-0 group-hover:opacity-100 text-lh-muted hover:text-red-400"
              onClick={(e) => {
                e.stopPropagation();
                onDelete(chat.id);
              }}
              aria-label="Delete chat"
            >
              <Trash2 size={14} />
            </button>
          </div>
        ))}
      </nav>

      {/* In the phone's own app the key comes from the app, so there is nothing to type. */}
      {!inApp() && <form
        className="p-3 border-t border-lh-border space-y-2"
        onSubmit={(e) => {
          e.preventDefault();
          setApiKey(key.trim());
          setSaved(true);
          setTimeout(() => setSaved(false), 1500);
        }}
      >
        <label className="flex items-center gap-1.5 text-[11px] uppercase tracking-wider text-lh-muted">
          <KeyRound size={12} /> API key
        </label>
        <div className="flex gap-2">
          <input
            type="password"
            value={key}
            onChange={(e) => setKey(e.target.value)}
            placeholder="Only if the server requires one"
            className="flex-1 min-w-0 px-2.5 py-1.5 text-sm rounded-md bg-lh-input border border-lh-border focus:outline-none focus:border-lh-accent"
          />
          <button type="submit" className="px-3 text-sm rounded-md bg-lh-elevated hover:bg-lh-border">
            {saved ? 'Saved' : 'Save'}
          </button>
        </div>
      </form>}
    </aside>
  );
}
