import React, { useEffect, useRef, useState } from 'react';
import { createRoot } from 'react-dom/client';
import { Button } from '@openuidev/react-ui/Button';
import '@openuidev/react-ui/defaults.css';
import './style.css';

const title = 'OpenMind Harness';
let port;
let state = { providers: [], selected: 0, messages: [], chats: [], activeChat: 0, busy: false, ready: false };
const listeners = new Set();
window.addEventListener('message', event => {
  if (event.data !== 'omh-home' || event.ports.length !== 1 || port) return;
  port = event.ports[0];
  port.onmessage = ({ data }) => {
    state = { ...JSON.parse(data), ready: true };
    for (const listener of listeners) listener(state);
  };
  action('state');
});
const action = (type, payload = {}) => port?.postMessage(JSON.stringify({ type, ...payload }));

function Icon({ name, size = 20 }) {
  const shapes = {
    menu: <><rect x="3" y="4" width="18" height="16" rx="2"/><path d="M9 4v16"/></>,
    collapse: <path d="m14 7-5 5 5 5m5-10-5 5 5 5"/>,
    plus: <path d="M12 5v14M5 12h14"/>,
    settings: <><path d="m10 3-.5 2.5-2 .9-2.2-1.1-2 2 1.1 2.2-.9 2L1 12l.5 2.7 2.5.5.9 2-1.1 2.2 2 2 2.2-1.1 2 .9.5 2.3h3l.5-2.3 2-.9 2.2 1.1 2-2-1.1-2.2.9-2 2.5-.5.5-2.7-2.5-.5-.9-2 1.1-2.2-2-2-2.2 1.1-2-.9L14 3z" transform="translate(2 1) scale(.84)"/><circle cx="12" cy="12" r="3"/></>,
    send: <path d="m3 10 18-7-7 18-3-8-8-3Zm8 3 5-5"/>,
    chat: <path d="M21 11.5a9 7.5 0 0 1-9 7.5 10 10 0 0 1-3.6-.7L4 20l1.5-4.1A6.8 6.8 0 0 1 3 11.5a9 7.5 0 0 1 18 0Z"/>,
    live: <path d="M3 10v4m4-7v10m5-13v16m5-13v10m4-7v4"/>,
    runtime: <><circle cx="12" cy="12" r="9"/><path d="m12 12 4-4m-9 4h1m4-5v1"/></>,
    person: <><circle cx="12" cy="12" r="9"/><circle cx="12" cy="9" r="2.8"/><path d="M6 18a6 5 0 0 1 12 0"/></>
  };
  return <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">{shapes[name]}</svg>;
}

function Brand() {
  return <svg className="brand" viewBox="0 0 40 40" aria-hidden="true" fill="none">
    <path d="M20 2 36 11v18l-16 9L4 29V11Z" fill="#230d33" stroke="#8f1ad1" strokeWidth="1.5"/>
    <path d="M20 5 33 12.5v15L20 35 7 27.5v-15Z" stroke="#bd47ff" strokeWidth="1.1"/>
    <path d="m10 24 5-7 4 5 4-8 7 10-5-2-2 5-4-3-3 3-2-4Z" fill="#d45cff"/>
    <path d="m7 16 4-2m17-4 4 3m-4 15 4-2m-19 5 5 3" stroke="#f0a8ff" strokeWidth="1.15"/>
  </svg>;
}

function App() {
  const [data, setData] = useState(state);
  const [draft, setDraft] = useState('');
  const [sidebar, setSidebar] = useState(true);
  const [menu, setMenu] = useState(false);
  const scroll = useRef(null);
  const input = useRef(null);
  useEffect(() => {
    const receive = next => {
      setData(next);
      if (next.clearDraft) setDraft('');
    };
    listeners.add(receive);
    if (state.ready) receive(state);
    return () => listeners.delete(receive);
  }, []);
  useEffect(() => {
    if (scroll.current) scroll.current.scrollTop = scroll.current.scrollHeight;
  }, [data.messages.length, data.activeChat, data.busy]);
  useEffect(() => {
    if (!input.current) return;
    input.current.style.height = 'auto';
    input.current.style.height = Math.min(input.current.scrollHeight, 120) + 'px';
  }, [draft]);
  function nav(type, payload) {
    setMenu(false);
    action(type, payload);
  }
  const controls = <>
    <Button className="new-chat" type="button" onClick={() => nav('newChat')} disabled={!data.ready || data.busy}><Icon name="plus"/>New chat</Button>
    <button className="nav current" onClick={() => setMenu(false)}><Icon name="chat"/>Chat</button>
    <button className="nav" onClick={() => nav('dashboard')}><Icon name="live"/>Live dashboard</button>
    <button className="nav" onClick={() => nav('runtime')}><Icon name="runtime"/>Check runtime</button>
    <button className="nav" onClick={() => nav('settings')}><Icon name="settings"/>Settings</button>
    {data.chats.some(Boolean) && <div className="recents"><p>Recent chats</p>{data.chats.map((chat, index) => chat &&
      <button key={index} className="nav recent" aria-current={index === data.activeChat ? 'true' : undefined}
        disabled={data.busy} onClick={() => { if (index !== data.activeChat) nav('chat', { index }); else setMenu(false); }}>
        <Icon name="chat"/><span>{chat}</span>
      </button>)}</div>}
  </>;
  return <div className={'shell' + (sidebar ? '' : ' collapsed')}>
    <aside id="desktop-nav" aria-label="Tablet navigation">
      <div className="side-brand"><Brand/><strong>OpenMind<br/>Harness</strong>
        <button className="icon" aria-label="Collapse sidebar" onClick={() => setSidebar(false)}><Icon name="collapse"/></button>
      </div>
      {controls}
    </aside>
    <main>
      <header>
        <button className="icon menu-trigger" aria-label="Navigation menu" aria-expanded={menu}
          onClick={() => { if (matchMedia('(min-width: 700px)').matches && !sidebar) setSidebar(true); else setMenu(!menu); }}>
          <Icon name="menu"/>
        </button>
        <Brand/><strong className="brand-title"><span>{title}</span><abbr title={title}>OMH</abbr></strong>
        <select id="provider" aria-label="Provider" disabled={!data.ready || data.busy} value={data.selected}
          onChange={event => action('provider', { index: Number(event.target.value) })}>
          {data.providers.map((name, index) => <option value={index} key={name}>{name}</option>)}
        </select>
        <button className="icon settings" aria-label="Settings" onClick={() => nav('settings')}><Icon name="settings"/></button>
      </header>
      {menu && <nav className="popover" aria-label="Chat navigation">{controls}</nav>}
      <section className="conversation" ref={scroll} aria-label="Conversation">
        {data.messages.length === 0 && <div className="hero">
          <div className="halo"><Brand/></div>
          <h1>How can OpenMind Harness<br className="wide-break"/> help today?</h1>
          <p>{data.ready ? 'Start a conversation or choose a provider in Settings.' : 'Starting OpenMind…'}</p>
        </div>}
        {data.messages.map((message, index) => <article key={index} className={message.role === 'user' ? 'user' : 'assistant'}>
          {message.role !== 'user' && <Brand/>}
          <p className="bubble">{message.content}</p>
          {message.role === 'user' && <Icon name="person" size={27}/>}
        </article>)}
        {data.busy && <p className="busy" role="status">Waiting for reply…</p>}
      </section>
      {data.status && <p className="status" role="status">{data.status}</p>}
      <form className="composer" onSubmit={event => { event.preventDefault(); if (draft.trim() && !data.busy) action('send', { text: draft }); }}>
        <textarea id="composer" ref={input} rows="1" maxLength={10000} aria-label={'Message ' + title} placeholder={'Message ' + title + '…'} value={draft}
          onChange={event => { event.target.style.height = ''; setDraft(event.target.value); }}/>
        <Button className="send" type="submit" aria-label="Send" disabled={!data.ready || data.busy || !draft.trim()}><Icon name="send"/></Button>
      </form>
    </main>
  </div>;
}

createRoot(document.getElementById('root')).render(<App/>);
