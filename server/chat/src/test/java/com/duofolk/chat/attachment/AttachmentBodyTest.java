package com.duofolk.chat.attachment;

import com.duofolk.common.web.RequestContextFilter;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class AttachmentBodyTest {
    @Test
    void rawJsonUploadsReachStreamingHandlerAtBothPrefixesAndWithoutLength() throws Exception {
        for (String prefix : List.of("", "/nested/chat")) {
            for (String mime : List.of("application/json", "application/problem+json")) {
                var request = request(prefix, "/api/v1/attachments/12/34/content", "PUT", mime);
                var response = new MockHttpServletResponse();
                var reached = new AtomicBoolean();
                filter().doFilter(request, response, (req, res) -> {
                    assertEquals(2_097_152, req.getInputStream().readAllBytes().length);
                    reached.set(true);
                });
                assertTrue(reached.get());
                assertEquals(200, response.getStatus());
            }
        }
    }

    @Test
    void similarlyNamedAndCommandEndpointsKeepTheJsonLimit() throws Exception {
        for (String path : List.of(
                "/api/v1/attachments",
                "/api/v1/attachments/12/34/content/extra",
                "/api/v1/attachments/12/34/content",
                "/other/api/v1/attachments/12/34/content")) {
            var response = new MockHttpServletResponse();
            filter().doFilter(
                            request("/nested/chat", path, "POST", "application/json"),
                            response,
                            (req, res) -> fail("Oversized command reached controller"));
            assertEquals(413, response.getStatus());
        }
    }

    private RequestContextFilter filter() {
        return new RequestContextFilter(null, List.of(new AttachmentUploadBody()));
    }

    private MockHttpServletRequest request(String prefix, String path, String method, String mime) {
        var request = new MockHttpServletRequest() {
            @Override
            public long getContentLengthLong() {
                return -1;
            }
        };
        request.setMethod(method);
        request.setContextPath(prefix);
        request.setRequestURI(prefix + path);
        request.setContentType(mime);
        request.setContent(new byte[2_097_152]);
        return request;
    }
}
