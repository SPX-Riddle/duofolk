package com.duofolk.user.auth;

import com.duofolk.common.core.InternalSignature;
import com.duofolk.common.core.config.DeploymentProperties;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

import java.time.Clock;

@Component
public class RequestMetadata {
    private final DeploymentProperties properties;

    public RequestMetadata(DeploymentProperties properties) {
        this.properties = properties;
    }

    public String clientIp(HttpServletRequest request) {
        String ip = request.getHeader("X-Internal-Client-IP");
        try {
            long expires = Long.parseLong(request.getHeader("X-Internal-Client-Expires"));
            if (ip != null
                    && InternalSignature.verify(
                            "gateway-client:" + ip,
                            expires,
                            request.getHeader("X-Internal-Client-Signature"),
                            properties.internalSecret(),
                            properties.internalSecretPrevious(),
                            Clock.systemUTC())) {
                return ip;
            }
        } catch (IllegalArgumentException invalidSignature) {
            // An unsigned or forged forwarded address falls back to the socket address.
        }
        return request.getRemoteAddr();
    }
}
