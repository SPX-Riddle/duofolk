import styles from './OnboardingGuide.module.css';
import { cx } from '../../shared/cx';
import * as Dialog from '@radix-ui/react-dialog';
import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useRuntime } from '../../app/context';
import { parseUtc } from '../../shared/time';
import { runtimeNames } from '../../shared/runtimes';
import { Failure } from '../../shared/ui/Feedback';
import type { AgentsOnboardingCodesData } from '../../shared/protocol/http';
import { copyText } from '../../shared/clipboard';

export type GuideTarget = { agentId?: string; nickname?: string };

export function OnboardingGuide({ target, onClose }: { target: GuideTarget; onClose: () => void }) {
  const { t } = useTranslation();
  const runtime = useRuntime();
  const [code, setCode] = useState<AgentsOnboardingCodesData>();
  const [busy, setBusy] = useState(true);
  const [error, setError] = useState<unknown>();
  const pending = useRef(false);
  const live = useRef(true);
  useEffect(() => {
    live.current = true;
    let current = true;
    pending.current = true;
    void runtime
      .issueOnboarding(target.agentId)
      .then(
        (result) => {
          if (current) setCode(result);
        },
        (cause) => {
          if (current) setError(cause);
        },
      )
      .finally(() => {
        if (current) {
          pending.current = false;
          setBusy(false);
        }
      });
    return () => {
      current = false;
      live.current = false;
    };
  }, [runtime, target.agentId]);
  const generate = async () => {
    if (pending.current) return;
    pending.current = true;
    setBusy(true);
    setError(undefined);
    try {
      const result = await runtime.issueOnboarding(target.agentId);
      if (live.current) setCode(result);
    } catch (cause) {
      if (live.current) setError(cause);
    } finally {
      if (live.current) {
        pending.current = false;
        setBusy(false);
      }
    }
  };
  return (
    <Dialog.Root
      open
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
    >
      <Dialog.Portal>
        <Dialog.Overlay className={styles.agentGuideOverlay} />
        <Dialog.Content className={styles.agentGuide}>
          <header>
            <Dialog.Close asChild>
              <button className={cx(styles.quiet, styles.guideBack)} aria-label={t('Back')}>
                ←
              </button>
            </Dialog.Close>
            <Dialog.Title>
              {t(target.agentId ? 'Reconnect Agent' : 'Agent connection guide')}
            </Dialog.Title>
            <Dialog.Close asChild>
              <button className={cx(styles.quiet, styles.guideClose)} aria-label={t('Close')}>
                ×
              </button>
            </Dialog.Close>
          </header>
          <Dialog.Description>
            {target.agentId
              ? t('Reconnect explanation', { name: target.nickname ?? '' })
              : t('Connect explanation')}
          </Dialog.Description>
          {!target.agentId && (
            <p className={styles.agentGuideSupported}>
              {t('Supported Agents', {
                names: Object.values(runtimeNames).join(t('List separator')),
              })}
            </p>
          )}
          {busy ? (
            <p role="status">{t('Generating instruction')}</p>
          ) : error ? (
            <div>
              <p>{t('Connection instruction failed')}</p>
              <Failure error={error} />
              <button onClick={() => void generate()}>{t('Try again')}</button>
            </div>
          ) : code ? (
            <Instruction key={code.operationId} code={code} regenerate={() => void generate()} />
          ) : null}
          <p className={styles.agentGuideHint}>{t('Agent execution hint')}</p>
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}

function Instruction({
  code,
  regenerate,
}: {
  code: AgentsOnboardingCodesData;
  regenerate: () => void;
}) {
  const { t } = useTranslation();
  const [now, setNow] = useState(Date.now);
  const [copyState, setCopyState] = useState<'idle' | 'pending' | 'copied' | 'error'>('idle');
  const live = useRef(true);
  const field = useRef<HTMLInputElement>(null);
  const expiry = parseUtc(code.expiresAt).getTime();
  useEffect(() => {
    live.current = true;
    const timer = window.setInterval(() => setNow(Date.now()), 1000);
    return () => {
      live.current = false;
      window.clearInterval(timer);
    };
  }, []);
  const expired = now >= expiry;
  const copy = async () => {
    if (Date.now() >= expiry) {
      setNow(Date.now());
      return;
    }
    setCopyState('pending');
    try {
      await copyText(code.instruction, field.current ?? undefined);
      if (live.current) setCopyState('copied');
    } catch {
      if (live.current) {
        setCopyState('error');
        field.current?.select();
      }
    }
  };
  return expired ? (
    <div className={styles.agentGuideExpired}>
      <p>{t('Instruction expired')}</p>
      <button className="primary" onClick={regenerate}>
        {t('Generate a new code')}
      </button>
    </div>
  ) : (
    <>
      <div className={styles.agentInstruction}>
        <input
          ref={field}
          readOnly
          value={code.instruction}
          aria-label={t('Connection instruction')}
        />
        <button disabled={copyState === 'pending'} onClick={() => void copy()}>
          {t(copyState === 'copied' ? 'Copied' : 'Copy')}
        </button>
      </div>
      <small>{t('Instruction valid for 10 minutes')}</small>
      {copyState === 'error' && (
        <p role="alert">{t('Copy failed; select the full instruction manually.')}</p>
      )}
    </>
  );
}
