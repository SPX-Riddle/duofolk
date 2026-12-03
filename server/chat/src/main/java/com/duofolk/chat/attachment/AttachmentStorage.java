package com.duofolk.chat.attachment;

import com.duofolk.chat.attachment.entity.AttachmentObjectDO;
import com.duofolk.chat.attachment.entity.AttachmentUploadDO;
import com.duofolk.chat.attachment.mapper.AttachmentObjectMapper;
import com.duofolk.chat.attachment.mapper.AttachmentTransferMapper;
import com.duofolk.chat.attachment.mapper.AttachmentUploadMapper;
import com.duofolk.chat.attachment.model.AttachmentPurpose;
import com.duofolk.chat.attachment.model.TransferState;
import com.duofolk.chat.attachment.model.UploadState;
import com.duofolk.chat.conversation.model.ConversationKind;
import com.duofolk.chat.messaging.ChatAccounts;
import com.duofolk.chat.messaging.ChatActor;
import com.duofolk.chat.messaging.ConversationStore;
import com.duofolk.chat.messaging.mapper.MessageAttachmentMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.duofolk.chat.messaging.ChatValues.digest;
import static com.duofolk.chat.messaging.ChatValues.fail;

/**
 * Object storage side of attachments. Objects are written and deleted outside database transactions;
 * attachment_transfer records every written key so a crash between the two never leaks an object.
 */
final class AttachmentStorage {
    private static final Logger LOG = LoggerFactory.getLogger(AttachmentStorage.class);
    private final AttachmentService service;
    private final ConversationStore db;
    private final ChatAccounts accounts;
    private final AttachmentObjects objects;
    private final AttachmentUploadMapper uploads;
    private final AttachmentObjectMapper stored;
    private final AttachmentTransferMapper transfers;
    private final MessageAttachmentMapper references;

    AttachmentStorage(
            AttachmentService service,
            ConversationStore db,
            ChatAccounts accounts,
            AttachmentObjects objects,
            AttachmentUploadMapper uploads,
            AttachmentObjectMapper stored,
            AttachmentTransferMapper transfers,
            MessageAttachmentMapper references) {
        this.service = service;
        this.db = db;
        this.accounts = accounts;
        this.objects = objects;
        this.uploads = uploads;
        this.stored = stored;
        this.transfers = transfers;
        this.references = references;
    }

    /**
     * Stores the bytes in three steps: claim the upload, write the object outside any transaction, then record
     * it. A failure at any step leaves state the cleanup scan recovers.
     */
    record Intent(long id, boolean reused) {}

    /** Records or reuses the upload intent; joins the caller's conversation transaction. */
    Intent intent(
            ChatActor actor,
            long conversation,
            AttachmentService.Request request,
            AttachmentPurpose kind,
            Long turn,
            Runnable validateTurn,
            String requestId,
            String capability) {
        String sha256 = request.sha256().toLowerCase(Locale.ROOT);
        var conv = db.lock(conversation);
        db.member(conversation, actor.id());
        if (turn == null || conv.getKind() != ConversationKind.SYSTEM) {
            db.writable(conv);
        }
        validateTurn.run();
        var previous = uploads.findByRequest(conversation, actor.id(), requestId);
        long upload;
        if (previous != null) {
            upload = previous.getId();
            if (previous.getDeclaredBytes() != request.size()
                    || !previous.getDeclaredSha256().equals(sha256)
                    || !previous.getName().equals(request.name())
                    || !previous.getMimeType().equals(request.mimeType())
                    || previous.getPurpose() != kind
                    || !Objects.equals(previous.getTurnId(), turn)) {
                throw fail("IDEMPOTENCY_CONFLICT");
            }
            if (!previous.getExpiresAt().isAfter(Instant.now())) {
                throw fail("ATTACHMENT_EXPIRED");
            }
            if (previous.getState() == UploadState.VERIFIED) {
                return new Intent(upload, true);
            }
            if (previous.getState() == UploadState.UPLOADING) {
                throw fail("ATTACHMENT_UNAVAILABLE");
            }
            uploads.renewCapability(conversation, upload, digest(capability));
        } else {
            if (kind == AttachmentPurpose.REPLY_FULL_TEXT
                    && uploads.countFullText(conversation, actor.id(), turn) > 0) {
                throw fail("TOO_MANY_ATTACHMENTS");
            }
            upload = db.ids.nextId();
            var row = new AttachmentUploadDO();
            row.setConversationId(conversation);
            row.setId(upload);
            row.setUploaderId(actor.id());
            row.setClientRequestId(requestId);
            row.setObjectKey("attachments/" + UUID.randomUUID());
            row.setDeclaredBytes(request.size());
            row.setDeclaredSha256(sha256);
            row.setName(request.name());
            row.setMimeType(request.mimeType());
            row.setPurpose(kind);
            row.setTurnId(turn);
            row.setCapabilityHash(digest(capability));
            uploads.insertUpload(row, service.intentHours());
        }
        return new Intent(upload, false);
    }

    /**
     * Stores the bytes in three steps: claim the upload, write the object outside any transaction, then record
     * it. A failure at any step leaves state the cleanup scan recovers.
     */
    void upload(long conversation, long upload, String capability, String type, String disposition, InputStream input)
            throws IOException {
        var initial = service.row(conversation, upload);
        accounts.active(initial.getUploaderId());
        String key = "attachments/" + UUID.randomUUID();
        var intent = db.transactions().execute(status -> {
            var conv = db.lock(conversation);
            db.member(conversation, initial.getUploaderId());
            if (initial.getTurnId() == null || conv.getKind() != ConversationKind.SYSTEM) {
                db.writable(conv);
            }
            var value = service.row(conversation, upload);
            if (capability == null
                    || !MessageDigest.isEqual(
                            digest(capability).getBytes(),
                            Objects.toString(value.getCapabilityHash(), "").getBytes())) {
                throw fail("CREDENTIAL_INVALID");
            }
            if (!value.getMimeType().equals(type)
                    || !AttachmentService.disposition(value.getName()).equals(disposition)) {
                throw fail("INVALID_ARGUMENT");
            }
            if (!value.getExpiresAt().isAfter(Instant.now())) {
                throw fail("ATTACHMENT_EXPIRED");
            }
            if (value.getState() != UploadState.PENDING && value.getState() != UploadState.FAILED) {
                throw fail("ATTACHMENT_UNAVAILABLE");
            }
            uploads.startUpload(conversation, upload, key);
            transfers.insertUploading(key, conversation, upload);
            return value;
        });
        Path temporary = Files.createTempFile("duofolk-upload-", ".bin");
        boolean saved = false;
        long started = System.nanoTime();
        try {
            MessageDigest hash;
            try {
                hash = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
            long size = 0;
            byte[] buffer = new byte[32768];
            try (var output = Files.newOutputStream(temporary)) {
                int n;
                while ((n = input.read(buffer)) != -1) {
                    if (System.nanoTime() - started > TimeUnit.MINUTES.toNanos(2)) {
                        throw fail("ATTACHMENT_UNAVAILABLE");
                    }
                    size += n;
                    if (size > service.maximum() || size > intent.getDeclaredBytes()) {
                        throw fail("ATTACHMENT_TOO_LARGE");
                    }
                    hash.update(buffer, 0, n);
                    output.write(buffer, 0, n);
                }
            }
            if (System.nanoTime() - started > TimeUnit.MINUTES.toNanos(2)) {
                throw fail("ATTACHMENT_UNAVAILABLE");
            }
            if (size != intent.getDeclaredBytes()
                    || !HexFormat.of().formatHex(hash.digest()).equals(intent.getDeclaredSha256())) {
                throw fail("INVALID_ARGUMENT");
            }
            objects.put(key, temporary);
            db.transactions().executeWithoutResult(status -> record(conversation, upload, key, intent));
            saved = true;
        } catch (RuntimeException | IOException failure) {
            uploads.failUploading(conversation, upload, key);
            transfers.orphanUploading(key);
            throw failure;
        } finally {
            Files.deleteIfExists(temporary);
            if (!saved) {
                try {
                    objects.delete(key);
                } catch (RuntimeException failure) {
                    // The failed upload intent stays recorded, so attachment cleanup deletes the object later.
                    LOG.warn("Uploaded object {} not deleted after a failed upload", key, failure);
                }
            }
        }
    }

    /** Records the uploaded object; each upload keeps its own object, identical content included (05 4.2). */
    private void record(long conversation, long upload, String key, AttachmentUploadDO intent) {
        var conv = db.lock(conversation);
        db.member(conversation, intent.getUploaderId());
        if (intent.getTurnId() == null || conv.getKind() != ConversationKind.SYSTEM) {
            db.writable(conv);
        }
        var current = service.row(conversation, upload);
        if (current.getState() != UploadState.UPLOADING || !key.equals(current.getObjectKey())) {
            throw fail("ATTACHMENT_UNAVAILABLE");
        }
        long object = db.ids.nextId();
        var row = new AttachmentObjectDO();
        row.setConversationId(conversation);
        row.setId(object);
        row.setInstanceNamespace(service.namespace());
        row.setUploaderId(intent.getUploaderId());
        row.setSha256(intent.getDeclaredSha256());
        row.setActualBytes(intent.getDeclaredBytes());
        row.setObjectKey(key);
        stored.insertObject(row);
        uploads.verify(conversation, upload, object);
        transfers.setState(key, TransferState.BOUND);
    }

    /** Each object is checked and marked under its conversation lock, then deleted outside the transaction. */
    void clean() {
        references.expireDue();
        uploads.failStale();
        for (var row : stored.listCollectable()) {
            long conversation = row.getConversationId();
            long object = row.getId();
            String key = db.transactions().execute(status -> {
                db.lock(conversation);
                var value = stored.lock(conversation, object);
                if (value == null
                        || references.countLiveForObject(conversation, object) > 0
                        || uploads.countPendingForObject(conversation, object) > 0) {
                    return null;
                }
                stored.markDeleting(conversation, object);
                return value.getObjectKey();
            });
            if (key != null) {
                objects.delete(key);
                stored.deleteDeleting(conversation, object);
                transfers.deleteBound(key);
            }
        }
        for (var row : uploads.listExpired()) {
            // A verified upload's key belongs to its object, which the object cleanup above removes.
            if (stored.countByKey(row.getObjectKey()) == 0) {
                objects.delete(row.getObjectKey());
            }
            uploads.deleteExpired(row.getConversationId(), row.getId());
        }
        for (var transfer : transfers.listForCleanup()) {
            String orphan = db.transactions().execute(status -> {
                db.lock(transfer.getConversationId());
                if (stored.countByKey(transfer.getObjectKey()) > 0) {
                    return null;
                }
                transfers.setState(transfer.getObjectKey(), TransferState.ORPHAN);
                uploads.failUploading(transfer.getConversationId(), transfer.getUploadId(), transfer.getObjectKey());
                return transfer.getObjectKey();
            });
            if (orphan != null) {
                objects.delete(orphan);
                transfers.deleteOldOrphan(orphan);
            }
        }
    }
}
