// Development-only rendering fixture. It exercises real timeline rendering without network or persistence.
import { createRoot } from 'react-dom/client';
import { createRuntime } from '../src/app/runtime';
import { RuntimeContext } from '../src/app/context';
import { Timeline } from '../src/features/chat/Timeline';
import { emptyConversation } from '../src/features/chat/model';
import { setLanguage } from '../src/shared/i18n';
import { QueryClientProvider } from '@tanstack/react-query';
import '../src/styles/index.css';
await setLanguage('en');
const runtime = createRuntime();
const room = emptyConversation();
room.loading = false;
for (let i = 1; i <= 1000; i++)
  room.messages[String(i)] = {
    id: String(i),
    seq: String(i),
    conversationId: '1',
    kind: 'user',
    status: 'normal',
    messageVersion: 1,
    sentAt: '2026-11-04 08:00:00',
    sender: { id: '2', type: 'human' },
    content: {
      format: 'markdown',
      text:
        'Message ' +
        i +
        '\n```typescript\n' +
        'const result = { name: "long code", value: 123 };\n'.repeat(30) +
        '```',
      mentions: [],
      attachments: [],
    },
  };
runtime.chat.store.setState({ rooms: { '1': room } });
createRoot(document.getElementById('root')!).render(
  <RuntimeContext.Provider value={runtime}>
    <QueryClientProvider client={runtime.queries}>
      <div style={{ height: '90vh', display: 'flex', flexDirection: 'column' }}>
        <Timeline id="1" members={[]} />
      </div>
    </QueryClientProvider>
  </RuntimeContext.Provider>,
);
