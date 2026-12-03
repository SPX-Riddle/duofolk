import styles from './AttachmentView.module.css';
import { cx } from '../../shared/cx';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import * as Dialog from '@radix-ui/react-dialog';
import type { Attachment } from '../../shared/protocol/common';
import { fileUrl } from '../../shared/operations';
import { Failure } from '../../shared/ui/Feedback';
import { parseUtc } from '../../shared/time';
import { Icon } from '../../shared/ui/Icon';
import { FileCard } from './FileCard';
import { PREVIEWABLE_IMAGES, fileSize, meaningfulName } from './files';
export function AttachmentView({
  attachment,
  refresh,
}: {
  attachment: Attachment;
  refresh: () => Promise<Attachment | undefined>;
}) {
  const { t } = useTranslation();
  const [renewed, setRenewed] = useState<Attachment>(),
    [error, setError] = useState<unknown>(),
    [busy, setBusy] = useState(false),
    [preview, setPreview] = useState(false),
    [broken, setBroken] = useState(false);
  const current = renewed ?? attachment;
  const image = PREVIEWABLE_IMAGES.includes(current.mimeType);
  const fresh = async () => {
    if (
      (current.expiresAt && parseUtc(current.expiresAt).getTime() <= Date.now()) ||
      !fileUrl(current.url)
    ) {
      const next = await refresh();
      if (!next) throw new Error('Attachment no longer available');
      setRenewed(next);
      return next;
    }
    return current;
  };
  const download = async () => {
    setBusy(true);
    setError(undefined);
    try {
      const next = await fresh();
      const url = fileUrl(next.url);
      if (next.status !== 'available' || !url) return;
      const a = document.createElement('a');
      a.href = url;
      a.download = next.name;
      a.rel = 'noopener noreferrer';
      a.click();
    } catch (error) {
      setError(error);
    } finally {
      setBusy(false);
    }
  };
  const available = current.status === 'available' && !!fileUrl(current.url);
  const detail =
    current.status === 'expired'
      ? t('Expired')
      : current.status === 'pending'
        ? t('Upload pending')
        : [fileSize(current.size), current.purpose === 'replyFullText' ? t('Full reply') : '']
            .filter(Boolean)
            .join(' · ');
  const openPreview = () => {
    void fresh()
      .then(() => setPreview(true))
      .catch(setError);
  };
  const renewOnError = () => {
    if (renewed) setBroken(true);
    else void refresh().then(setRenewed).catch(setError);
  };
  const caption = [meaningfulName(current.name), detail].filter(Boolean).join(' · ');
  return (
    <div className="attachment">
      {image && available && !broken ? (
        <button
          type="button"
          className={styles.imageAttachment}
          aria-label={`${t('Preview image')} ${current.name}`}
          title={caption}
          disabled={busy}
          onClick={openPreview}
        >
          <img src={fileUrl(current.url)} alt="" loading="lazy" onError={renewOnError} />
          <span className={styles.imageCaption}>{caption}</span>
        </button>
      ) : (
        <FileCard
          name={current.name}
          mimeType={current.mimeType}
          detail={detail}
          onOpen={
            !available || busy ? undefined : image && !broken ? openPreview : () => void download()
          }
          openLabel={`${t(image && !broken ? 'Preview image' : 'Download')} ${current.name}`}
        >
          {available && (!image || broken) && (
            <button
              type="button"
              className="file-card-action"
              aria-label={t('Download')}
              data-tooltip={t('Download')}
              disabled={busy}
              onClick={() => void download()}
            >
              <Icon name="download" />
            </button>
          )}
        </FileCard>
      )}
      <Dialog.Root open={preview} onOpenChange={setPreview}>
        <Dialog.Portal>
          <Dialog.Overlay className={cx('dialog-overlay', styles.imageLightboxOverlay)} />
          <Dialog.Content
            className={styles.imageLightbox}
            onClick={(event) => {
              // Clicking the backdrop or the image closes; only the header buttons stay put.
              if (!(event.target as HTMLElement).closest('header')) setPreview(false);
            }}
          >
            <header>
              <Dialog.Title>{meaningfulName(current.name) ?? t('Image preview')}</Dialog.Title>
              <Dialog.Description className="sr-only">{t('Image preview')}</Dialog.Description>
              <button
                type="button"
                className={styles.imageLightboxButton}
                aria-label={t('Download')}
                data-tooltip={t('Download')}
                disabled={busy}
                onClick={() => void download()}
              >
                <Icon name="download" />
              </button>
              <Dialog.Close asChild>
                <button
                  type="button"
                  className={styles.imageLightboxButton}
                  aria-label={t('Close')}
                >
                  <Icon name="close" />
                </button>
              </Dialog.Close>
            </header>
            <img src={fileUrl(current.url)} alt={current.name} />
          </Dialog.Content>
        </Dialog.Portal>
      </Dialog.Root>
      <Failure error={error} />
    </div>
  );
}
