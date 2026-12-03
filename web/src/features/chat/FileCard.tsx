import styles from './FileCard.module.css';
import type { ReactNode } from 'react';
import { meaningfulName } from './files';

const extension = (name: string, mimeType: string) =>
  (name.includes('.') ? name.split('.').pop()! : (mimeType.split('/')[1] ?? 'file'))
    .slice(0, 4)
    .toUpperCase();

/**
 * One card for every attachment, in the composer and in messages: a 40px thumbnail or file-type
 * badge, then the name and a short detail line. `children` holds the trailing actions.
 */
export function FileCard({
  name,
  mimeType,
  detail,
  thumbnail,
  failed = false,
  onOpen,
  openLabel,
  children,
}: {
  name: string;
  mimeType: string;
  detail: string;
  thumbnail?: ReactNode;
  failed?: boolean;
  onOpen?: () => void;
  openLabel?: string;
  children?: ReactNode;
}) {
  const shown = meaningfulName(name);
  const body = (
    <>
      <span className={styles.fileCardThumb}>
        {thumbnail ?? <span className={styles.fileCardType}>{extension(name, mimeType)}</span>}
      </span>
      <span className={styles.fileCardText}>
        {shown && <span className={styles.fileCardName}>{shown}</span>}
        <small>{detail}</small>
      </span>
    </>
  );
  return (
    <div className={`file-card ${failed ? 'failed' : ''}`} title={shown}>
      {onOpen ? (
        <button
          type="button"
          className={styles.fileCardMain}
          aria-label={openLabel}
          onClick={onOpen}
        >
          {body}
        </button>
      ) : (
        <span className={styles.fileCardMain}>{body}</span>
      )}
      {children}
    </div>
  );
}
