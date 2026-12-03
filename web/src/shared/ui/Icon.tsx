import type { SVGProps } from 'react';

export function Icon({
  name,
  ...props
}: SVGProps<SVGSVGElement> & {
  name:
    | 'chat'
    | 'contacts'
    | 'agents'
    | 'settings'
    | 'bell'
    | 'search'
    | 'plus'
    | 'smile'
    | 'reply'
    | 'forward'
    | 'more'
    | 'chevron-down'
    | 'check'
    | 'close'
    | 'switch'
    | 'profile'
    | 'logout'
    | 'chevron-right'
    | 'pencil'
    | 'user-plus'
    | 'users'
    | 'plug'
    | 'paperclip'
    | 'at-sign'
    | 'user-check'
    | 'shield'
    | 'minus'
    | 'copy'
    | 'square-check'
    | 'undo'
    | 'trash'
    | 'user-minus'
    | 'eye'
    | 'eye-off'
    | 'sparkle'
    | 'check-circle'
    | 'stop-circle'
    | 'alert-circle'
    | 'person'
    | 'messages'
    | 'rotate-ccw'
    | 'arrow-left'
    | 'quote'
    | 'download'
    | 'arrow-up'
    | 'arrow-down'
    | 'layers'
    | 'globe'
    | 'robot'
    | 'image'
    | 'send';
}) {
  return (
    <svg
      width="20"
      height="20"
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="1.6"
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
      {...props}
    >
      {name === 'chat' && (
        <path d="M12 3.5a8.5 8.5 0 0 0-7.5 12.5L3.5 20.5l4.6-1a8.5 8.5 0 1 0 3.9-16Z" />
      )}
      {name === 'contacts' && (
        <>
          <circle cx="9" cy="8" r="3.5" />
          <path d="M2.5 20c.6-3.6 3.1-5.5 6.5-5.5s5.9 1.9 6.5 5.5M15.5 4.6a3.5 3.5 0 0 1 0 6.8M18 14.8c2 .7 3.2 2.4 3.5 5.2" />
        </>
      )}
      {name === 'agents' && (
        <>
          <rect x="4" y="8" width="16" height="12" rx="3" />
          <path d="M12 8V4.5M9.5 4h5M2 13v3M22 13v3M9 13v1.5M15 13v1.5" />
        </>
      )}
      {name === 'settings' && (
        <>
          <circle cx="12" cy="8" r="4" />
          <path d="M4 21v-2c0-8 16-8 16 0v2" />
        </>
      )}
      {name === 'bell' && (
        <>
          <path d="M6 10c0-8 12-8 12 0v5l2 3H4l2-3v-5ZM10 21h4" />
        </>
      )}
      {name === 'search' && (
        <>
          <circle cx="10" cy="10" r="6" />
          <path d="m15 15 6 6" />
        </>
      )}
      {name === 'plus' && <path d="M12 4v16M4 12h16" />}
      {name === 'smile' && (
        <>
          <circle cx="12" cy="12" r="9.25" />
          <path d="M8.2 14.2a4.6 4.6 0 0 0 7.6 0" />
          <circle cx="9" cy="9.6" r="1.15" fill="currentColor" stroke="none" />
          <circle cx="15" cy="9.6" r="1.15" fill="currentColor" stroke="none" />
        </>
      )}
      {name === 'quote' && (
        <>
          <path d="M5 4.5h14A1.5 1.5 0 0 1 20.5 6v9a1.5 1.5 0 0 1-1.5 1.5h-9L5.5 20v-3.5H5A1.5 1.5 0 0 1 3.5 15V6A1.5 1.5 0 0 1 5 4.5Z" />
          <path d="M8.6 8.4h2v2c0 1.2-.6 2-1.6 2.4M13.4 8.4h2v2c0 1.2-.6 2-1.6 2.4" />
        </>
      )}
      {name === 'reply' && (
        <>
          <path d="m9 6-6 6 6 6M3 12h10c5 0 8 3 8 7" />
        </>
      )}
      {name === 'forward' && (
        <>
          <path d="m15 5 6 6-6 6M21 11H11c-5 0-8 3-8 8" />
        </>
      )}
      {name === 'more' && (
        <>
          <circle cx="5" cy="12" r="1" />
          <circle cx="12" cy="12" r="1" />
          <circle cx="19" cy="12" r="1" />
        </>
      )}
      {name === 'chevron-down' && <path d="m6 9 6 6 6-6" />}
      {name === 'check' && <path d="m5 12.5 4.5 4.5L19 7" />}
      {name === 'close' && <path d="M6 6l12 12M18 6 6 18" />}
      {name === 'switch' && <path d="m8 3-4 4 4 4M4 7h16M16 13l4 4-4 4M20 17H4" />}
      {name === 'profile' && (
        <>
          <circle cx="12" cy="12" r="9.5" />
          <circle cx="12" cy="10" r="3.2" />
          <path d="M6.6 18.6c1.3-2.1 3.1-3.2 5.4-3.2s4.1 1.1 5.4 3.2" />
        </>
      )}
      {name === 'logout' && (
        <path d="M10 4H6a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h4M15 16l4-4-4-4M19 12H9" />
      )}
      {name === 'chevron-right' && <path d="m9 6 6 6-6 6" />}
      {name === 'pencil' && <path d="M4 20h4L19 9l-4-4L4 16v4ZM13.5 6.5l4 4" />}
      {name === 'user-plus' && (
        <>
          <circle cx="9" cy="8" r="3.5" />
          <path d="M2.5 20c.6-3.6 3.1-5.5 6.5-5.5s5.9 1.9 6.5 5.5M19 8v6M16 11h6" />
        </>
      )}
      {name === 'users' && (
        <>
          <circle cx="9" cy="8" r="3.5" />
          <path d="M2.5 20c.6-3.6 3.1-5.5 6.5-5.5s5.9 1.9 6.5 5.5M15.5 4.6a3.5 3.5 0 0 1 0 6.8M18 14.8c2 .7 3.2 2.4 3.5 5.2" />
        </>
      )}
      {name === 'plug' && <path d="M9 3v5M15 3v5M6 8h12v3a6 6 0 0 1-12 0V8ZM12 17v4" />}
      {name === 'download' && <path d="M12 4v11M7 10.5l5 5 5-5M5 19.5h14" />}
      {name === 'paperclip' && (
        <path d="m20 11.5-8.2 8.2a5 5 0 0 1-7.1-7.1l8.6-8.6a3.4 3.4 0 0 1 4.8 4.8l-8.6 8.6a1.7 1.7 0 0 1-2.4-2.4l7.9-7.9" />
      )}
      {name === 'at-sign' && (
        <>
          <circle cx="12" cy="12" r="4" />
          <path d="M16 8v5a3 3 0 0 0 6 0v-1a10 10 0 1 0-4 8" />
        </>
      )}
      {name === 'user-check' && (
        <>
          <circle cx="9" cy="8" r="3.5" />
          <path d="M2.5 20c.6-3.6 3.1-5.5 6.5-5.5s5.9 1.9 6.5 5.5M16 11l2 2 4-4" />
        </>
      )}
      {name === 'shield' && (
        <path d="M12 3 5 6v5c0 4.5 3 8.3 7 10 4-1.7 7-5.5 7-10V6l-7-3ZM12 8v5M12 16h.01" />
      )}
      {name === 'minus' && <path d="M6 12h12" />}
      {name === 'copy' && (
        <>
          <rect x="8" y="8" width="12" height="12" rx="2" />
          <path d="M16 8V6a2 2 0 0 0-2-2H6a2 2 0 0 0-2 2v8a2 2 0 0 0 2 2h2" />
        </>
      )}
      {name === 'square-check' && (
        <>
          <rect x="4" y="4" width="16" height="16" rx="3" />
          <path d="m8.5 12 2.5 2.5 4.5-5" />
        </>
      )}
      {name === 'undo' && <path d="M9 14 4 9l5-5M4 9h10.5a5.5 5.5 0 0 1 0 11H11" />}
      {name === 'trash' && (
        <path d="M4 7h16M10 11v6M14 11v6M6 7l1 12a2 2 0 0 0 2 2h6a2 2 0 0 0 2-2l1-12M9 7V4h6v3" />
      )}
      {name === 'user-minus' && (
        <>
          <circle cx="9" cy="8" r="3.5" />
          <path d="M2.5 20c.6-3.6 3.1-5.5 6.5-5.5s5.9 1.9 6.5 5.5M16 11h6" />
        </>
      )}
      {name === 'eye' && (
        <>
          <path d="M2.5 12c1-2.5 4.5-7 9.5-7s8.5 4.5 9.5 7c-1 2.5-4.5 7-9.5 7s-8.5-4.5-9.5-7Z" />
          <circle cx="12" cy="12" r="3" />
        </>
      )}
      {name === 'sparkle' && (
        <>
          <path d="m12 3 2.5 6.5L21 12l-6.5 2.5L12 21l-2.5-6.5L3 12l6.5-2.5L12 3Z" />
          <path d="M20 2v4M18 4h4" />
        </>
      )}
      {name === 'check-circle' && (
        <>
          <circle cx="12" cy="12" r="9" />
          <path d="m8.5 12.2 2.4 2.4 4.6-5" />
        </>
      )}
      {name === 'stop-circle' && (
        <>
          <circle cx="12" cy="12" r="9" />
          <rect x="9" y="9" width="6" height="6" rx="1" />
        </>
      )}
      {name === 'alert-circle' && (
        <>
          <circle cx="12" cy="12" r="9" />
          <path d="M12 7.5v5.5M12 16.4v.1" />
        </>
      )}
      {name === 'person' && (
        <>
          <circle cx="12" cy="8" r="4.5" />
          <path d="M4 21a8 8 0 0 1 16 0" />
        </>
      )}
      {name === 'messages' && (
        <>
          <path d="M3.5 5.5a2 2 0 0 1 2-2h8a2 2 0 0 1 2 2v5a2 2 0 0 1-2 2H8.5l-3 2.5v-2.5a2 2 0 0 1-2-2v-5Z" />
          <path d="M18.5 8.5a2 2 0 0 1 2 2v5a2 2 0 0 1-2 2V20l-3-2.5h-5a2 2 0 0 1-2-2v-.5" />
        </>
      )}
      {name === 'eye-off' && (
        <>
          <path d="M10.6 5.2A9.6 9.6 0 0 1 12 5c5 0 8.5 4.5 9.5 7a13 13 0 0 1-2.4 3.5M6.4 6.6C4.4 7.9 3.1 10 2.5 12c1 2.5 4.5 7 9.5 7 1.8 0 3.4-.6 4.7-1.4" />
          <path d="M9.9 9.9a3 3 0 0 0 4.2 4.2M3 3l18 18" />
        </>
      )}
      {name === 'rotate-ccw' && (
        <>
          <path d="M3.5 12a8.5 8.5 0 1 0 2.5-6" />
          <path d="M3 3.5V8h4.5" />
        </>
      )}
      {name === 'arrow-left' && <path d="M19 12H5M11 6l-6 6 6 6" />}
      {name === 'arrow-up' && <path d="M12 19V5M6 11l6-6 6 6" />}
      {name === 'arrow-down' && <path d="M12 5v14M6 13l6 6 6-6" />}
      {name === 'layers' && (
        <>
          <path d="m12 3 9 5-9 5-9-5 9-5Z" />
          <path d="m3 13 9 5 9-5" />
        </>
      )}
      {name === 'globe' && (
        <>
          <circle cx="12" cy="12" r="9" />
          <path d="M3.5 9h17M3.5 15h17M12 3c2.5 2.5 3.5 5.5 3.5 9S14.5 18.5 12 21M12 3C9.5 5.5 8.5 8.5 8.5 12s1 6.5 3.5 9" />
        </>
      )}
      {name === 'robot' && (
        <>
          <rect x="5" y="7" width="14" height="11" rx="3" />
          <path d="M12 3v4M8.5 12h.01M15.5 12h.01M9 15h6M3 11v4M21 11v4" />
        </>
      )}
      {name === 'image' && (
        <>
          <rect x="3" y="4" width="18" height="16" rx="3" />
          <circle cx="8.5" cy="9" r="1.5" />
          <path d="m5 17 5-5 3 3 2-2 4 4" />
        </>
      )}
      {name === 'send' && <path d="M4 5l16 7-16 7 3-7-3-7Zm3 7h13" />}
    </svg>
  );
}
