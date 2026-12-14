import { useEffect, useState } from 'react';
import { Route, Routes, useNavigate } from 'react-router-dom';
import clsx from 'clsx';
import Sidebar from './components/Sidebar';
import ChatPage from './pages/ChatPage';
import ServerPage from './pages/ServerPage';
import ApiKeyDialog from './components/ApiKeyDialog';
import { UNAUTHORIZED_EVENT } from './api/client';
import { useChats } from './store/chats';

export default function App() {
  const { chats, active, activeId, setActiveId, newChat, deleteChat, updateMessages } = useChats();
  const [sidebarOpen, setSidebarOpen] = useState(false);
  const navigate = useNavigate();
  const openSidebar = () => setSidebarOpen(true);
  const [askKey, setAskKey] = useState(false);

  useEffect(() => {
    const onUnauthorized = () => setAskKey(true);
    window.addEventListener(UNAUTHORIZED_EVENT, onUnauthorized);
    return () => window.removeEventListener(UNAUTHORIZED_EVENT, onUnauthorized);
  }, []);

  return (
    <div className="flex h-full">
      <div
        className={clsx(
          'fixed inset-y-0 left-0 z-30 md:static md:z-auto transition-transform',
          sidebarOpen ? 'translate-x-0' : '-translate-x-full md:translate-x-0',
        )}
      >
        <Sidebar
          chats={chats}
          activeId={activeId}
          onSelect={(id) => {
            setActiveId(id);
            setSidebarOpen(false);
            navigate('/');
          }}
          onNew={() => {
            newChat();
            setSidebarOpen(false);
          }}
          onDelete={deleteChat}
          onClose={() => setSidebarOpen(false)}
        />
      </div>
      {sidebarOpen && <div className="fixed inset-0 z-20 bg-black/60 md:hidden" onClick={() => setSidebarOpen(false)} />}

      <div className="flex-1 min-w-0">
        <Routes>
          <Route path="/server" element={<ServerPage onOpenSidebar={openSidebar} />} />
          <Route path="*" element={<ChatPage chat={active} updateMessages={updateMessages} onOpenSidebar={openSidebar} />} />
        </Routes>
      </div>
      {askKey && <ApiKeyDialog onClose={() => setAskKey(false)} />}
    </div>
  );
}
