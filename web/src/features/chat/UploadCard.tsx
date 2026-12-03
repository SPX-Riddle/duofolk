import styles from './UploadCard.module.css';
import { useEffect, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { Icon } from '../../shared/ui/Icon';
import { FileCard } from './FileCard';
import { PREVIEWABLE_IMAGES, fileSize } from './files';

export type Upload = {
  key: string;
  file: File;
  controller: AbortController;
  progress?: number;
  id?: string;
  error?: unknown;
};

/** Local preview of a draft attachment, in the same card used by sent messages. */
export function UploadCard({
  upload,
  onRetry,
  onRemove,
}: {
  upload: Upload;
  onRetry: () => void;
  onRemove: () => void;
}) {
  const { t } = useTranslation();
  const thumbnail = useRef<HTMLImageElement>(null);
  const image = PREVIEWABLE_IMAGES.includes(upload.file.type);
  useEffect(() => {
    if (!image || !thumbnail.current) return;
    // The object URL is created and revoked by the same effect so StrictMode re-runs stay valid.
    const value = URL.createObjectURL(upload.file);
    thumbnail.current.src = value;
    return () => URL.revokeObjectURL(value);
  }, [image, upload.file]);
  return (
    <li>
      <FileCard
        name={upload.file.name}
        mimeType={upload.file.type}
        detail={upload.error ? t('Upload failed') : fileSize(upload.file.size)}
        failed={!!upload.error}
        thumbnail={image ? <img ref={thumbnail} alt={upload.file.name} /> : undefined}
      >
        {!upload.id && !upload.error && (
          <span
            className={styles.uploadProgress}
            role="progressbar"
            aria-label={t('Uploading')}
            aria-valuemin={0}
            aria-valuemax={1}
            aria-valuenow={upload.progress}
          >
            <span style={{ width: `${Math.round((upload.progress ?? 0) * 100)}%` }} />
          </span>
        )}
        {!!upload.error && (
          <button type="button" className={styles.uploadRetry} onClick={onRetry}>
            {t('Retry')}
          </button>
        )}
        <button
          type="button"
          className="file-card-action"
          aria-label={`${t('Cancel')} ${upload.file.name}`}
          onClick={onRemove}
        >
          <Icon name="close" />
        </button>
      </FileCard>
    </li>
  );
}
