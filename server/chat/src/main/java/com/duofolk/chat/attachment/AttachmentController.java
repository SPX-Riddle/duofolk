package com.duofolk.chat.attachment;

import com.duofolk.chat.attachment.dto.UploadIntentRequest;
import com.duofolk.chat.attachment.model.AttachmentPurpose;
import com.duofolk.chat.messaging.ChatActor;
import com.duofolk.chat.messaging.TurnBridge;
import com.duofolk.chat.user.model.UserType;
import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.common.web.PublicEndpoint;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;

import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.id;
import static com.duofolk.common.web.ApiResponses.ok;

@RestController
@RequestMapping("/api/v1/attachments")
public class AttachmentController {
    private final AttachmentService attachments;
    private final TurnBridge turns;

    public AttachmentController(AttachmentService attachments, TurnBridge turns) {
        this.attachments = attachments;
        this.turns = turns;
    }

    @PostMapping
    public ApiResponse<?> uploadIntent(CurrentIdentity identity, @Valid @RequestBody UploadIntentRequest body) {
        var actor = ChatActor.from(identity);
        var request = new AttachmentService.Request(
                body.conversationId(),
                body.clientRequestId(),
                body.name(),
                body.mimeType(),
                body.size(),
                body.sha256());
        var purpose = body.purpose() == null ? AttachmentPurpose.NORMAL : AttachmentPurpose.from(body.purpose());
        if (purpose == null) {
            throw fail("INVALID_ARGUMENT");
        }
        if (body.turnId() == null) {
            if (purpose != AttachmentPurpose.NORMAL) {
                throw fail("INVALID_ARGUMENT");
            }
            return ok(attachments.create(actor, request));
        }
        if (actor.type() != UserType.AGENT) {
            throw fail("INVALID_ARGUMENT");
        }
        long conversation = id(body.conversationId());
        long turn = id(body.turnId());
        return ok(attachments.create(
                actor,
                request,
                purpose.value(),
                turn,
                () -> turns.validateUpload(conversation, actor.id(), turn, purpose.value())));
    }

    @PutMapping("/{conversation}/{attachment}/content")
    @PublicEndpoint
    public ApiResponse<?> upload(
            @PathVariable String conversation,
            @PathVariable String attachment,
            @RequestParam String capability,
            HttpServletRequest request)
            throws IOException {
        attachments.upload(
                id(conversation),
                id(attachment),
                capability,
                request.getContentType(),
                request.getHeader("Content-Disposition"),
                request.getInputStream());
        return ok(null);
    }

    @GetMapping("/{conversation}/{attachment}/download")
    @PublicEndpoint
    public void download(
            @PathVariable String conversation,
            @PathVariable String attachment,
            @RequestParam long expires,
            @RequestParam String signature,
            HttpServletResponse response)
            throws IOException {
        var file = attachments.download(id(conversation), id(attachment), expires, signature);
        response.setContentType(file.mimeType());
        response.setHeader("Content-Disposition", AttachmentService.disposition(file.name()));
        response.setHeader("X-Content-Type-Options", "nosniff");
        try (var input = file.stream()) {
            input.transferTo(response.getOutputStream());
        }
    }
}
