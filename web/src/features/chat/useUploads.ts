import { useEffect, useRef, useState } from 'react';
import { useStore } from 'zustand';
import { useRuntime } from '../../app/context';
import { ApiError } from '../../shared/api';
import { errors } from '../../shared/protocol/constants';
import type { Upload } from './UploadCard';
import { uploadFile } from './uploads';

/** Draft attachments of one conversation: validation, progress, retry, removal and cleanup. */
export function useUploads(conversationId: string, onError: (error: unknown) => void) {
  const runtime = useRuntime();
  const limits = useStore(runtime.ui, (state) => state.limits);
  const [uploads, setUploads] = useState<Upload[]>([]);
  const activeUploads = useRef(new Set<AbortController>());
  const selectedCount = useRef(0);
  useEffect(() => {
    const controllers = activeUploads.current;
    return () => {
      for (const c of controllers) c.abort();
      controllers.clear();
    };
  }, []);
  const patch = (key: string, change: Partial<Upload>) =>
    setUploads((old) => old.map((u) => (u.key === key ? { ...u, ...change } : u)));
  const upload = async (item: Upload) => {
    try {
      const attachmentId = await uploadFile(
        runtime.api,
        conversationId,
        item.file,
        item.controller.signal,
        (progress) => patch(item.key, { progress }),
      );
      patch(item.key, { id: attachmentId });
    } catch (error) {
      if (!item.controller.signal.aborted) patch(item.key, { error });
    } finally {
      activeUploads.current.delete(item.controller);
    }
  };
  const add = async (files: File[]) => {
    if (files.length + selectedCount.current > limits.maxAttachments) {
      onError(new ApiError(200, errors.TOO_MANY_ATTACHMENTS));
      return;
    }
    if (files.some((f) => f.size > limits.maxFileBytes)) {
      onError(new ApiError(200, errors.ATTACHMENT_TOO_LARGE));
      return;
    }
    const items = files.map((file) => ({
      key: crypto.randomUUID(),
      file,
      controller: new AbortController(),
      progress: undefined,
    }));
    selectedCount.current += items.length;
    setUploads((old) => [...old, ...items]);
    for (const item of items) activeUploads.current.add(item.controller);
    for (const item of items) {
      if (item.controller.signal.aborted) {
        activeUploads.current.delete(item.controller);
        continue;
      }
      await upload(item);
    }
  };
  const retry = (u: Upload) => {
    if (activeUploads.current.has(u.controller)) return;
    const next = { ...u, controller: new AbortController(), error: undefined, progress: undefined };
    activeUploads.current.add(next.controller);
    setUploads((old) => old.map((item) => (item.key === u.key ? next : item)));
    void upload(next);
  };
  const remove = (u: Upload) => {
    u.controller.abort();
    selectedCount.current = Math.max(0, selectedCount.current - 1);
    setUploads((old) => old.filter((v) => v.key !== u.key));
  };
  const clear = () => {
    setUploads([]);
    selectedCount.current = 0;
  };
  return { uploads, add, retry, remove, clear };
}
