package com.duofolk.gateway;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.InternalSignature;
import com.duofolk.common.core.config.DeploymentProperties;
import com.duofolk.common.core.protocol.Product;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.common.web.HttpErrorStatus;
import com.duofolk.common.web.IdentityHeaders;
import com.duofolk.common.web.IdentitySigner;
import io.netty.util.NetUtil;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Component
public class GatewayAuthenticationFilter implements WebFilter, Ordered {
    private final GatewayRoutePolicy policy;
    private final AuthenticationClient authentication;
    private final GatewayProperties properties;
    private final String secret;
    private final JsonMapper json;

    public GatewayAuthenticationFilter(
            GatewayRoutePolicy policy,
            AuthenticationClient authentication,
            GatewayProperties properties,
            DeploymentProperties deployment,
            JsonMapper json) {
        this.policy = policy;
        this.authentication = authentication;
        this.properties = properties;
        this.secret = deployment.internalSecret();
        this.json = json;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String path = exchange.getRequest().getPath().pathWithinApplication().value();
        if (!path.startsWith("/api/")) {
            return chain.filter(exchange);
        }
        String traceparent = traceparent(exchange.getRequest().getHeaders().getFirst("traceparent"));
        return Mono.defer(() -> {
                    var route = policy.resolve(
                            path, exchange.getRequest().getMethod().name());
                    if (route.isEmpty()) {
                        exchange.getResponse().setStatusCode(HttpStatus.NOT_FOUND);
                        return exchange.getResponse().setComplete();
                    }
                    var request = exchange.getRequest();
                    boolean adminRoute = route.get().service().equals("admin");
                    var cookies = request.getCookies().get(adminRoute ? "asid" : "sid");
                    String session = cookies == null || cookies.isEmpty()
                            ? null
                            : cookies.getFirst().getValue();
                    if (session != null
                            && !Set.of(HttpMethod.GET, HttpMethod.HEAD, HttpMethod.OPTIONS)
                                    .contains(request.getMethod())
                            && !sameOrigin(
                                    request.getHeaders().getFirst(HttpHeaders.ORIGIN), properties.publicBaseUrl())) {
                        throw new ApiException(ErrorCode.FORBIDDEN, "Request origin is not allowed");
                    }
                    var clean = request.mutate()
                            .headers(headers -> {
                                String clientIp = clientIp(exchange);
                                new ArrayList<>(headers.headerNames()).forEach(name -> {
                                    String lower = name.toLowerCase(Locale.ROOT);
                                    if (lower.equals("forwarded")
                                            || lower.startsWith("x-forwarded-")
                                            || lower.equals("x-real-ip")) {
                                        headers.remove(name);
                                    }
                                });
                                if (clientIp != null) {
                                    headers.set("X-Forwarded-For", clientIp);
                                }
                                if (clientIp != null) {
                                    long expires = Instant.now().plusSeconds(30).getEpochSecond();
                                    headers.set("X-Internal-Client-IP", clientIp);
                                    headers.set("X-Internal-Client-Expires", Long.toString(expires));
                                    headers.set(
                                            "X-Internal-Client-Signature",
                                            InternalSignature.sign("gateway-client:" + clientIp, expires, secret));
                                }
                                headers.set("traceparent", traceparent);
                            })
                            .build();
                    var sanitized = exchange.mutate().request(clean).build();
                    if (route.get().publicAccess()) {
                        return chain.filter(sanitized);
                    }
                    var authorization = request.getHeaders().get(HttpHeaders.AUTHORIZATION);
                    if ((cookies != null && cookies.size() > 1)
                            || (authorization != null && authorization.size() != 1)
                            || (session != null && authorization != null)) {
                        throw credentialNotAllowed();
                    }
                    CurrentIdentity.CredentialKind kind;
                    String credential;
                    if (authorization != null) {
                        if (adminRoute) {
                            throw credentialNotAllowed();
                        }
                        String header = authorization.getFirst();
                        if (!header.startsWith("Bearer " + Product.AGENT_TOKEN_PREFIX)) {
                            throw credentialNotAllowed();
                        }
                        kind = CurrentIdentity.CredentialKind.AGENT_TOKEN;
                        credential = header.substring(7);
                    } else {
                        kind = adminRoute
                                ? CurrentIdentity.CredentialKind.ADMIN_SESSION
                                : CurrentIdentity.CredentialKind.HUMAN_SESSION;
                        credential = session;
                    }
                    if (credential == null || credential.isBlank()) {
                        throw new ApiException(ErrorCode.AUTH_REQUIRED, "Credential is required");
                    }
                    if (!route.get().credentials().contains(kind)) {
                        throw credentialNotAllowed();
                    }
                    var authRequest = new AuthenticationRequest(
                            kind == CurrentIdentity.CredentialKind.AGENT_TOKEN
                                    ? (path.equals("/api/v1/agents/self/uninstall")
                                                    && request.getMethod() == HttpMethod.POST
                                            ? "agentUninstall"
                                            : "agentToken")
                                    : adminRoute ? "adminSession" : "humanSession",
                            credential,
                            activeRequest(exchange, path),
                            true);
                    return authentication.authenticate(authRequest, traceparent).flatMap(subject -> {
                        boolean agent = kind == CurrentIdentity.CredentialKind.AGENT_TOKEN;
                        if (subject.subjectId() == null
                                || !subject.subjectId().matches("[0-9]+")
                                || !Objects.equals(
                                        subject.subjectType(), adminRoute ? "admin" : agent ? "agent" : "human")
                                || subject.credentialId() == null
                                || !subject.credentialId().matches("[a-f0-9]{64}")
                                || (agent
                                        && (subject.ownerId() == null
                                                || !subject.ownerId().matches("[0-9]+")))) {
                            return Mono.error(new ApiException(
                                    ErrorCode.AUTH_SERVICE_UNAVAILABLE, "Invalid authentication response"));
                        }
                        if (!adminRoute
                                && !agent
                                && (subject.sessionGeneration() == null
                                        || subject.sessionGeneration().isBlank())) {
                            return Mono.error(new ApiException(
                                    ErrorCode.AUTH_SERVICE_UNAVAILABLE, "Invalid authentication response"));
                        }
                        var identity = new CurrentIdentity(
                                subject.subjectId(),
                                adminRoute
                                        ? CurrentIdentity.SubjectType.ADMIN
                                        : agent ? CurrentIdentity.SubjectType.AGENT : CurrentIdentity.SubjectType.HUMAN,
                                subject.ownerId(),
                                kind,
                                subject.credentialId(),
                                Instant.now().plusSeconds(30),
                                subject.sessionGeneration(),
                                subject.statusVersion());
                        String encoded = IdentitySigner.encode(identity);
                        var signed = clean.mutate()
                                .headers(headers -> {
                                    headers.set(IdentityHeaders.IDENTITY, encoded);
                                    headers.set(IdentityHeaders.SIGNATURE, IdentitySigner.sign(encoded, secret));
                                })
                                .build();
                        return chain.filter(sanitized.mutate().request(signed).build());
                    });
                })
                .onErrorResume(ApiException.class, failure -> {
                    exchange.getResponse()
                            .setStatusCode(HttpStatusCode.valueOf(HttpErrorStatus.forError(failure.error())));
                    exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
                    byte[] body = json.writeValueAsBytes(ApiResponse.failure(
                            failure.error(), failure.getMessage(), failure.data(), traceparent.substring(3, 35)));
                    return exchange.getResponse()
                            .writeWith(Mono.just(
                                    exchange.getResponse().bufferFactory().wrap(body)));
                });
    }

    String clientIp(ServerWebExchange exchange) {
        var remote = exchange.getRequest().getRemoteAddress();
        if (remote == null || remote.getAddress() == null) {
            return null;
        }
        String peer = remote.getAddress().getHostAddress();
        String forwarded = exchange.getRequest().getHeaders().getFirst("X-Forwarded-For");
        if (properties.trustedProxies().contains(peer) && forwarded != null) {
            String[] hops = forwarded.split(",", -1);
            for (int index = hops.length - 1; index >= 0; index--) {
                String candidate = hops[index].trim();
                if (!NetUtil.isValidIpV4Address(candidate) && !NetUtil.isValidIpV6Address(candidate)) {
                    return peer;
                }
                if (!properties.trustedProxies().contains(candidate)) {
                    return candidate;
                }
            }
        }
        return peer;
    }

    static boolean activeRequest(ServerWebExchange exchange, String path) {
        if (path.equals("/api/v1/ws-tickets") || path.equals("/api/v1/auth/logout")) {
            return false;
        }
        var method = exchange.getRequest().getMethod();
        if (Set.of(HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH, HttpMethod.DELETE)
                .contains(method)) {
            return true;
        }
        return method == HttpMethod.GET
                && "active".equals(exchange.getRequest().getHeaders().getFirst("X-Duofolk-Activity"));
    }

    static boolean sameOrigin(String value, URI expected) {
        if (value == null || "null".equals(value)) {
            return false;
        }
        try {
            URI origin = URI.create(value);
            return origin.getUserInfo() == null
                    && origin.getQuery() == null
                    && origin.getFragment() == null
                    && origin.getPath().isEmpty()
                    && origin.getHost() != null
                    && expected.getScheme().equalsIgnoreCase(origin.getScheme())
                    && expected.getHost().equalsIgnoreCase(origin.getHost())
                    && port(origin) == port(expected);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static int port(URI uri) {
        return uri.getPort() >= 0 ? uri.getPort() : "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private static ApiException credentialNotAllowed() {
        return new ApiException(
                ErrorCode.fromCode(ProtocolError.CREDENTIAL_NOT_ALLOWED.code),
                "Credential is not allowed for this operation");
    }

    private static String traceparent(String supplied) {
        if (supplied != null
                && supplied.matches("00-[0-9a-f]{32}-[0-9a-f]{16}-0[01]")
                && !supplied.substring(3, 35).equals("0".repeat(32))
                && !supplied.substring(36, 52).equals("0".repeat(16))) {
            return supplied;
        }
        return "00-" + UUID.randomUUID().toString().replace("-", "") + "-"
                + UUID.randomUUID().toString().replace("-", "").substring(0, 16) + "-00";
    }
}
