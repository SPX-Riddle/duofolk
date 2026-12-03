package com.duofolk.chat.attachment;

import com.duofolk.chat.ChatProperties;
import com.duofolk.chat.attachment.entity.AttachmentObjectDO;
import com.duofolk.chat.attachment.entity.AttachmentUploadDO;
import com.duofolk.chat.attachment.mapper.AttachmentObjectMapper;
import com.duofolk.chat.attachment.mapper.AttachmentTransferMapper;
import com.duofolk.chat.attachment.mapper.AttachmentUploadMapper;
import com.duofolk.chat.attachment.model.AttachmentPurpose;
import com.duofolk.chat.attachment.model.ObjectState;
import com.duofolk.chat.attachment.model.ReferenceState;
import com.duofolk.chat.attachment.model.UploadState;
import com.duofolk.chat.messaging.ChatAccounts;
import com.duofolk.chat.messaging.ChatActor;
import com.duofolk.chat.messaging.ConversationStore;
import com.duofolk.chat.messaging.entity.MessageAttachmentDO;
import com.duofolk.chat.messaging.mapper.MessageAttachmentMapper;
import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.InternalSignature;
import com.duofolk.common.core.protocol.ProtocolLimits;
import com.duofolk.common.redis.RateLimitStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.duofolk.chat.messaging.ChatValues.digest;
import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.id;
import static com.duofolk.chat.messaging.ChatValues.map;
import static com.duofolk.chat.messaging.ChatValues.requestId;
import static com.duofolk.chat.messaging.ChatValues.text;

@Service
public class AttachmentService {
    public record Request(
            String conversationId, String clientRequestId, String name, String mimeType, long size, String sha256) {}

    private final ConversationStore db;
    private final ChatAccounts accounts;
    private final AttachmentObjects objects;
    private final String base;
    private final String secret;
    private final long maximum;
    private final AttachmentUploadMapper uploads;
    private final AttachmentObjectMapper stored;
    private final AttachmentTransferMapper transfers;
    private final MessageAttachmentMapper references;
    private final AttachmentStorage storage;

    private final RateLimitStore rate;
    private final int uploadLimit;
    private final int retentionDays;
    private final int intentHours;
    private final int downloadSeconds;

    public AttachmentService(
            ConversationStore db,
            ChatAccounts accounts,
            AttachmentObjects objects,
            @Value("${duofolk.public-base-url}") String base,
            @Value("${duofolk.base-path}") String prefix,
            @Value("${duofolk.internal-secret}") String secret,
            @Value("${duofolk.max-file-bytes}") long maximum,
            AttachmentUploadMapper uploads,
            AttachmentObjectMapper stored,
            AttachmentTransferMapper transfers,
            MessageAttachmentMapper references,
            RateLimitStore rate,
            ChatProperties chat) {
        this.db = db;
        this.rate = rate;
        this.uploadLimit = chat.attachment().uploadRateLimit();
        this.retentionDays = chat.attachment().retentionDays();
        this.intentHours = chat.attachment().uploadIntentHours();
        this.downloadSeconds = chat.attachment().downloadSeconds();
        this.uploads = uploads;
        this.stored = stored;
        this.transfers = transfers;
        this.references = references;
        this.storage = new AttachmentStorage(this, db, accounts, objects, uploads, stored, transfers, references);
        this.accounts = accounts;
        this.objects = objects;
        this.secret = secret;
        this.maximum = maximum;
        var uri = URI.create(base);
        this.base = base.replaceAll("/+$", "")
                + (uri.getPath().isEmpty() || uri.getPath().equals("/") ? prefix : "");
        if (maximum < 1 || maximum > 20971520) {
            throw new IllegalArgumentException("Invalid attachment maximum");
        }
    }

    public Map<String, Object> create(ChatActor actor, Request request) {
        return create(actor, request, "normal", null);
    }

    public Map<String, Object> create(ChatActor actor, Request request, String purpose, Long turn) {
        return create(actor, request, purpose, turn, () -> {});
    }

    public Map<String, Object> create(
            ChatActor actor, Request request, String purpose, Long turn, Runnable validateTurn) {
        long conversation = id(request.conversationId());
        var kind = AttachmentPurpose.from(purpose);
        if (kind == null) {
            throw fail("INVALID_ARGUMENT");
        }
        accounts.active(actor.id());
        text(request.name(), 1, 255);
        text(request.mimeType(), 1, 255);
        if (request.name().contains("\r")
                || request.name().contains("\n")
                || request.mimeType().contains("\r")
                || request.mimeType().contains("\n")) {
            throw fail("INVALID_ARGUMENT");
        }
        if (request.size() < 0 || request.size() > maximum) {
            throw fail("ATTACHMENT_TOO_LARGE");
        }
        if (request.sha256() == null || !request.sha256().matches("[a-fA-F0-9]{64}")) {
            throw fail("INVALID_ARGUMENT");
        }
        if (rate.increment("chat:upload:" + actor.id(), Instant.now(), 60) > uploadLimit) {
            throw new ApiException(
                    ErrorCode.RATE_LIMITED, "Upload request rate exceeded", Map.of("retryAfterSeconds", 60));
        }
        String requestId = request.clientRequestId() == null ? UUID.randomUUID().toString() : request.clientRequestId();
        requestId(requestId);
        String capability = UUID.randomUUID().toString() + UUID.randomUUID();
        // Account and rate checks above stay outside the conversation transaction.
        return db.transactions().execute(status -> {
            var upload = storage.intent(actor, conversation, request, kind, turn, validateTurn, requestId, capability);
            if (upload.reused()) {
                return map("attachmentId", Long.toString(upload.id()), "reused", true);
            }
            return map(
                    "attachmentId",
                    Long.toString(upload.id()),
                    "uploadUrl",
                    base + "/api/v1/attachments/" + conversation + "/" + upload.id() + "/content?capability="
                            + capability,
                    "method",
                    "PUT",
                    "headers",
                    Map.of("Content-Type", request.mimeType(), "Content-Disposition", disposition(request.name())),
                    "expiresAt",
                    row(conversation, upload.id()).getExpiresAt(),
                    "reused",
                    false);
        });
    }

    /** Receives the bytes of a pending upload; see {@link AttachmentStorage}. */
    public void upload(
            long conversation, long upload, String capability, String type, String disposition, InputStream input)
            throws IOException {
        storage.upload(conversation, upload, capability, type, disposition, input);
    }

    /** Joins the message transaction: the references and the message commit together. */
    public List<Map<String, Object>> bind(
            long conversation, ChatActor actor, long message, List<String> handles, Long turn) {
        if (handles.isEmpty()) {
            return List.of();
        }
        int ordinary = 0;
        int full = 0;
        for (String handle : handles) {
            var row = row(conversation, id(handle));
            if (row.getUploaderId() != actor.id()
                    || row.getState() != UploadState.VERIFIED
                    || row.getBoundMessageId() != null
                    || !row.getExpiresAt().isAfter(Instant.now())) {
                throw fail("ATTACHMENT_UNAVAILABLE");
            }
            if (row.getPurpose() == AttachmentPurpose.REPLY_FULL_TEXT) {
                full++;
                if (turn == null || !turn.equals(row.getTurnId())) {
                    throw fail("FORBIDDEN");
                }
            } else {
                ordinary++;
            }
            if (ordinary > ProtocolLimits.MAX_ATTACHMENTS || full > ProtocolLimits.MAX_FULL_TEXT_ATTACHMENTS) {
                throw fail("TOO_MANY_ATTACHMENTS");
            }
            long reference = db.ids.nextId();
            var object = stored.lock(conversation, row.getVerifiedObjectId());
            if (object == null || object.getState() != ObjectState.AVAILABLE) {
                throw fail("ATTACHMENT_UNAVAILABLE");
            }
            var attachment = new MessageAttachmentDO();
            attachment.setConversationId(conversation);
            attachment.setId(reference);
            attachment.setMessageId(message);
            attachment.setObjectId(object.getId());
            attachment.setName(row.getName());
            attachment.setMimeType(row.getMimeType());
            attachment.setPurpose(row.getPurpose());
            attachment.setSizeBytes(object.getActualBytes());
            attachment.setSha256(object.getSha256());
            references.insertBound(attachment, retentionDays);
            uploads.bind(conversation, row.getId(), message);
        }
        return references(conversation, message);
    }

    public List<Map<String, Object>> references(long conversation, long message) {
        return references.listByMessage(conversation, message).stream()
                .map(this::reference)
                .toList();
    }

    /** The references of several messages, by message, read in one statement. */
    public Map<Long, List<Map<String, Object>>> referencesOf(long conversation, List<Long> messages) {
        var result = new HashMap<Long, List<Map<String, Object>>>();
        if (messages.isEmpty()) {
            return result;
        }
        for (var row : references.listByMessages(conversation, messages)) {
            result.computeIfAbsent(row.getMessageId(), ignored -> new ArrayList<>())
                    .add(reference(row));
        }
        return result;
    }

    /**
     * Binds the uploads to the message like {@link #bind}, in the message's transaction, with the same statements
     * however many there are: the uploads, their objects locked in ID order, the references, the uploads' binding
     * and the references read back.
     */
    public List<Map<String, Object>> bindAll(
            long conversation, ChatActor actor, long message, List<String> handles, Long turn) {
        if (handles.isEmpty()) {
            return List.of();
        }
        var ids = handles.stream().map(handle -> id(handle)).toList();
        var rows = new HashMap<Long, AttachmentUploadDO>();
        uploads.listByIds(conversation, ids).forEach(row -> rows.put(row.getId(), row));
        int ordinary = 0;
        int full = 0;
        for (long upload : ids) {
            var row = rows.get(upload);
            if (row == null) {
                throw fail("NOT_FOUND");
            }
            if (row.getUploaderId() != actor.id()
                    || row.getState() != UploadState.VERIFIED
                    || row.getBoundMessageId() != null
                    || !row.getExpiresAt().isAfter(Instant.now())) {
                throw fail("ATTACHMENT_UNAVAILABLE");
            }
            if (row.getPurpose() == AttachmentPurpose.REPLY_FULL_TEXT) {
                full++;
                if (turn == null || !turn.equals(row.getTurnId())) {
                    throw fail("FORBIDDEN");
                }
            } else {
                ordinary++;
            }
            if (ordinary > ProtocolLimits.MAX_ATTACHMENTS || full > ProtocolLimits.MAX_FULL_TEXT_ATTACHMENTS) {
                throw fail("TOO_MANY_ATTACHMENTS");
            }
        }
        var objects = new HashMap<Long, AttachmentObjectDO>();
        stored.lockAll(
                        conversation,
                        ids.stream()
                                .map(upload -> rows.get(upload).getVerifiedObjectId())
                                .distinct()
                                .toList())
                .forEach(object -> objects.put(object.getId(), object));
        var bound = new ArrayList<MessageAttachmentDO>();
        for (long upload : ids) {
            var row = rows.get(upload);
            var object = objects.get(row.getVerifiedObjectId());
            if (object == null || object.getState() != ObjectState.AVAILABLE) {
                throw fail("ATTACHMENT_UNAVAILABLE");
            }
            var attachment = new MessageAttachmentDO();
            attachment.setConversationId(conversation);
            attachment.setId(db.ids.nextId());
            attachment.setMessageId(message);
            attachment.setObjectId(object.getId());
            attachment.setName(row.getName());
            attachment.setMimeType(row.getMimeType());
            attachment.setPurpose(row.getPurpose());
            attachment.setSizeBytes(object.getActualBytes());
            attachment.setSha256(object.getSha256());
            bound.add(attachment);
        }
        references.insertBoundAll(bound, retentionDays);
        uploads.bindAll(conversation, ids, message);
        return references(conversation, message);
    }

    /**
     * Copies the references of several source messages to the forwarding message like {@link #forward}, with the
     * same statements however many there are. Returns each source message's new reference IDs.
     */
    public Map<Long, List<String>> forwardAll(long source, List<Long> sourceMessages, long target, long targetMessage) {
        var copied = new LinkedHashMap<Long, List<String>>();
        sourceMessages.forEach(message -> copied.put(message, new ArrayList<>()));
        if (sourceMessages.isEmpty()) {
            return copied;
        }
        var rows = references.listByMessages(source, sourceMessages);
        if (rows.size() > ProtocolLimits.MAX_ATTACHMENTS) {
            throw fail("TOO_MANY_ATTACHMENTS");
        }
        if (rows.isEmpty()) {
            return copied;
        }
        var keys = new ArrayList<AttachmentObjectDO>();
        for (var row : rows) {
            if (row.getState() != ReferenceState.AVAILABLE
                    || !row.getExpiresAt().isAfter(Instant.now())) {
                throw fail("ATTACHMENT_EXPIRED");
            }
            var key = new AttachmentObjectDO();
            key.setConversationId(row.getSourceConversationId() == null ? source : row.getSourceConversationId());
            key.setId(row.getObjectId());
            keys.add(key);
        }
        var available = new HashSet<List<Long>>();
        stored.listAvailable(keys)
                .forEach(object -> available.add(List.of(object.getConversationId(), object.getId())));
        var copies = new ArrayList<MessageAttachmentDO>();
        for (var row : rows) {
            long objectSource = row.getSourceConversationId() == null ? source : row.getSourceConversationId();
            if (!available.contains(List.of(objectSource, row.getObjectId()))) {
                throw fail("ATTACHMENT_UNAVAILABLE");
            }
            var copy = new MessageAttachmentDO();
            copy.setConversationId(target);
            copy.setId(db.ids.nextId());
            copy.setMessageId(targetMessage);
            copy.setObjectId(row.getObjectId());
            copy.setName(row.getName());
            copy.setMimeType(row.getMimeType());
            copy.setExpiresAt(row.getExpiresAt());
            copy.setSizeBytes(row.getSizeBytes());
            copy.setSha256(row.getSha256());
            copy.setSourceConversationId(objectSource);
            copies.add(copy);
            copied.get(row.getMessageId()).add(Long.toString(copy.getId()));
        }
        references.insertForwardedAll(copies);
        return copied;
    }

    /** One reference as a message shows it, with a signed download link while it is available. */
    public Map<String, Object> reference(MessageAttachmentDO r) {
        long conversation = r.getConversationId();
        boolean available =
                r.getState() == ReferenceState.AVAILABLE && r.getExpiresAt().isAfter(Instant.now());
        var item = map(
                "id",
                Long.toString(r.getId()),
                "name",
                r.getName(),
                "mimeType",
                r.getMimeType(),
                "purpose",
                r.getPurpose().value(),
                "size",
                r.getSizeBytes(),
                "status",
                (available ? ReferenceState.AVAILABLE : ReferenceState.EXPIRED).value(),
                "sha256",
                r.getSha256());
        if (available) {
            long expires = Instant.now().plusSeconds(downloadSeconds).getEpochSecond();
            item.put(
                    "url",
                    base + "/api/v1/attachments/" + conversation + "/" + r.getId() + "/download?expires=" + expires
                            + "&signature=" + signature(conversation, r.getId(), expires));
            item.put("expiresAt", Instant.ofEpochSecond(expires));
        }
        return item;
    }

    /** Joins the forwarding transaction; the copies keep the source expiry. */
    public List<String> forward(long source, long sourceMessage, long target, long targetMessage) {
        var rows = references.listByMessage(source, sourceMessage);
        if (rows.size() + references.countByMessage(target, targetMessage) > ProtocolLimits.MAX_ATTACHMENTS) {
            throw fail("TOO_MANY_ATTACHMENTS");
        }
        var result = new ArrayList<String>();
        for (var row : rows) {
            if (row.getState() != ReferenceState.AVAILABLE
                    || !row.getExpiresAt().isAfter(Instant.now())) {
                throw fail("ATTACHMENT_EXPIRED");
            }
            long objectSource = row.getSourceConversationId() == null ? source : row.getSourceConversationId();
            if (stored.countAvailable(objectSource, row.getObjectId()) == 0) {
                throw fail("ATTACHMENT_UNAVAILABLE");
            }
            long reference = db.ids.nextId();
            var copy = new MessageAttachmentDO();
            copy.setConversationId(target);
            copy.setId(reference);
            copy.setMessageId(targetMessage);
            copy.setObjectId(row.getObjectId());
            copy.setName(row.getName());
            copy.setMimeType(row.getMimeType());
            copy.setExpiresAt(row.getExpiresAt());
            copy.setSizeBytes(row.getSizeBytes());
            copy.setSha256(row.getSha256());
            copy.setSourceConversationId(objectSource);
            references.insertForwarded(copy);
            result.add(Long.toString(reference));
        }
        return result;
    }

    public Map<String, Object> refresh(ChatActor actor, long conversation, long reference) {
        accounts.active(actor.id());
        var member = db.member(conversation, actor.id());
        Long message = references.selectRefreshableMessage(
                conversation, reference, member.getVisibleFromSeq(), db.messageRetentionYears(), actor.id());
        if (message == null) {
            throw fail("NOT_FOUND");
        }
        var value = references(conversation, message).stream()
                .filter(r -> r.get("id").equals(Long.toString(reference)))
                .findFirst()
                .orElseThrow(() -> fail("NOT_FOUND"));
        return map(
                "attachmentId", Long.toString(reference), "url", value.get("url"), "expiresAt", value.get("expiresAt"));
    }

    public record Download(String name, String mimeType, InputStream stream) {}

    public Download download(long conversation, long reference, long expires, String signature) {
        if (expires < Instant.now().getEpochSecond()
                || expires > Instant.now().plusSeconds(3605).getEpochSecond()
                || signature == null
                || !MessageDigest.isEqual(
                        signature(conversation, reference, expires).getBytes(), signature.getBytes())) {
            throw fail("CREDENTIAL_INVALID");
        }
        var row = references.selectDownload(conversation, reference);
        if (row == null) {
            throw fail("ATTACHMENT_EXPIRED");
        }
        return new Download(row.getName(), row.getMimeType(), objects.get(row.getObjectKey()));
    }

    String namespace() {
        return digest(base);
    }

    long maximum() {
        return maximum;
    }

    int intentHours() {
        return intentHours;
    }

    private String signature(long conversation, long reference, long expires) {
        return InternalSignature.sign(conversation + ":" + reference, expires, secret);
    }

    AttachmentUploadDO row(long conversation, long upload) {
        var row = uploads.find(conversation, upload);
        if (row == null) {
            throw fail("NOT_FOUND");
        }
        return row;
    }

    public static String disposition(String name) {
        return "attachment; filename*=UTF-8''"
                + URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** Expires references and deletes objects nothing needs any more. */
    public void clean() {
        storage.clean();
    }
}
