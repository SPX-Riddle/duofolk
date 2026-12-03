import { endpoints } from '../../shared/endpoints';
import { errors } from '../../shared/protocol/constants';
import type { AttachmentsCreateData } from '../../shared/protocol/http';
import { ApiClient, ApiError } from '../../shared/api';
import { config } from '../../config';
import { fileUrl, abortReason } from '../../shared/operations';
import { sha256Hex } from '../../shared/sha256';
export async function uploadFile(
  api: ApiClient,
  conversationId: string,
  file: File,
  signal: AbortSignal,
  progress: (value: number) => void,
): Promise<string> {
  const generation = api.scope.generation;
  signal.throwIfAborted();
  if (file.size > config.limits.maxFileBytes) throw new ApiError(200, errors.ATTACHMENT_TOO_LARGE);
  const bytes = await file.arrayBuffer();
  const sha256 = await sha256Hex(bytes);
  signal.throwIfAborted();
  if (!api.scope.current(generation)) throw new Error('Login changed');
  const result = await api.request<AttachmentsCreateData>(endpoints.attachments, {
    method: 'POST',
    signal,
    body: {
      conversationId,
      name: file.name,
      mimeType: file.type || 'application/octet-stream',
      size: file.size,
      sha256,
      clientRequestId: crypto.randomUUID(),
    },
  });
  if (result.reused) return result.attachmentId;
  await new Promise<void>((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    if (signal.aborted) {
      reject(abortReason(signal));
      return;
    }
    const abort = () => xhr.abort();
    signal.addEventListener('abort', abort, { once: true });
    const url = fileUrl(result.uploadUrl);
    if (!url) {
      reject(new ApiError(502, errors.ATTACHMENT_UNAVAILABLE));
      return;
    }
    xhr.open(result.method, url);
    xhr.timeout = 120000;
    for (const [name, value] of Object.entries(result.headers)) xhr.setRequestHeader(name, value);
    xhr.upload.onprogress = (event) => {
      if (event.lengthComputable) progress(event.loaded / event.total);
    };
    xhr.onload = () => {
      if (xhr.status >= 200 && xhr.status < 300) {
        try {
          const body = JSON.parse(xhr.responseText || 'null') as {
            code?: number;
            data?: unknown;
          } | null;
          if (body?.code && body.code !== 200) {
            reject(new ApiError(xhr.status, body.code, body.data));
            return;
          }
        } catch {
          /* Object stores can return an empty or non-JSON success. */
        }
        resolve();
      } else reject(new ApiError(xhr.status, errors.ATTACHMENT_UNAVAILABLE));
    };
    xhr.onerror = () => reject(new ApiError(0, errors.ATTACHMENT_UNAVAILABLE));
    xhr.ontimeout = () => reject(new ApiError(0, errors.ATTACHMENT_UNAVAILABLE));
    xhr.onabort = () => reject(new DOMException('Cancelled', 'AbortError'));
    xhr.onloadend = () => signal.removeEventListener('abort', abort);
    xhr.send(file);
  });
  if (!api.scope.current(generation)) throw new Error('Login changed');
  progress(1);
  return result.attachmentId;
}
