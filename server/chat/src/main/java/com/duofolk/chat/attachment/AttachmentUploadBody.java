package com.duofolk.chat.attachment;

import com.duofolk.common.web.RawRequestBody;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

/** AttachmentService bounds the actual streamed bytes against both intent and deployment limits. */
@Component
public class AttachmentUploadBody implements RawRequestBody {
    @Override
    public boolean matches(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return "PUT".equals(request.getMethod()) && path.matches("/api/v1/attachments/[0-9]+/[0-9]+/content");
    }
}
