import { endpoints } from '../../shared/endpoints';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useRuntime } from '../../app/context';
import type { AgentsListData } from '../../shared/protocol/http';
import { avatar } from '../../shared/protocol/constants';
import type { AgentProfile } from './shared';

/** Editing of an Agent's name, bio and avatar; the name and bio fields are always editable. */
export function useAgentEditing({
  item,
  profile,
  remark,
  onSaved,
  onError,
}: {
  item: AgentsListData[number];
  profile?: AgentProfile;
  /** Friend remark for this Agent; `undefined` when not in the owner's loaded friend list. */
  remark?: string;
  onSaved: (profile: AgentProfile) => void;
  onError: (e: unknown) => void;
}) {
  const { t } = useTranslation();
  const runtime = useRuntime();
  const api = runtime.api;
  const stored = {
    nickname: profile?.nickname ?? item.nickname,
    bio: profile?.bio ?? '',
    remark: remark ?? '',
  };
  // base is what the fields are compared with: the stored values, or the values just saved.
  const [base, setBase] = useState(stored);
  const [lastStored, setLastStored] = useState(stored);
  const [draft, setDraft] = useState(stored);
  if (
    stored.nickname !== lastStored.nickname ||
    stored.bio !== lastStored.bio ||
    stored.remark !== lastStored.remark
  ) {
    // A refreshed profile replaces a field only while the owner is not changing it.
    setLastStored(stored);
    setBase(stored);
    setDraft({
      nickname: draft.nickname === base.nickname ? stored.nickname : draft.nickname,
      bio: draft.bio === base.bio ? stored.bio : draft.bio,
      remark: draft.remark === base.remark ? stored.remark : draft.remark,
    });
  }
  const changed = {
    nickname: draft.nickname !== base.nickname,
    bio: draft.bio !== base.bio,
    remark: remark !== undefined && draft.remark !== base.remark,
  };
  const [avatarFile, setAvatarFile] = useState<File>();
  const [preview, setPreview] = useState<string>();
  const [busy, setBusy] = useState(false);
  const fileInputId = `agent-avatar-${item.id}`;
  useEffect(
    () => () => {
      if (preview) URL.revokeObjectURL(preview);
    },
    [preview],
  );
  const save = async () => {
    if (
      !draft.nickname.trim() ||
      Array.from(draft.nickname).length > 32 ||
      Array.from(draft.bio).length > 200 ||
      (changed.remark && Array.from(draft.remark).length > 20)
    )
      return false;
    if (busy || !profile || item.status !== 'active') return false;
    setBusy(true);
    try {
      let updated = profile;
      const body = {
        ...(changed.nickname ? { nickname: draft.nickname } : {}),
        ...(changed.bio ? { bio: draft.bio } : {}),
      };
      if (changed.nickname || changed.bio)
        updated = await api.request<AgentProfile>(endpoints.agents.get(item.id), {
          method: 'PATCH',
          body,
        });
      if (changed.remark) {
        await api.request(endpoints.friend(item.id), {
          method: 'PATCH',
          body: { remark: draft.remark },
        });
        runtime.chat.rememberRemark(item.id, draft.remark);
      }
      setBase({
        ...base,
        ...body,
        ...(changed.remark ? { remark: draft.remark } : {}),
      });
      onSaved(updated);
      return true;
    } catch (e) {
      onError(e);
      return false;
    } finally {
      setBusy(false);
    }
  };
  const resetAll = () => setDraft(base);
  const uploadAvatar = async (file?: File) => {
    if (!file || busy || !profile || item.status !== 'active') return;
    if (
      file.size > avatar.maxBytes ||
      !(avatar.contentTypes as readonly string[]).includes(file.type)
    ) {
      onError(new Error(t('Avatar must be PNG, JPEG or WebP and no larger than 20 MB.')));
      return;
    }
    setAvatarFile(file);
    setPreview(URL.createObjectURL(file));
    setBusy(true);
    try {
      const updated = await api.request<AgentProfile>(endpoints.agents.avatar(item.id), {
        method: 'PUT',
        binary: file,
        headers: { 'Content-Type': file.type },
      });
      setAvatarFile(undefined);
      setPreview(undefined);
      onSaved(updated);
    } catch (e) {
      setAvatarFile(undefined);
      setPreview(undefined);
      onError(e);
    } finally {
      setBusy(false);
    }
  };

  return {
    fileInputId,
    changed,
    reset: (field: 'nickname' | 'bio' | 'remark') => setDraft({ ...draft, [field]: base[field] }),
    resetAll,
    draft,
    setDraft,
    avatarFile,
    preview,
    busy,
    save,
    uploadAvatar,
  };
}
