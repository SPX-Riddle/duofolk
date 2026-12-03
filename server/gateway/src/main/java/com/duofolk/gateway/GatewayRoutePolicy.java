package com.duofolk.gateway;

import com.duofolk.common.web.CurrentIdentity.CredentialKind;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** Every credential exception is method-specific; new routes default to human sessions. */
@Component
public class GatewayRoutePolicy {
    public record Route(String service, boolean publicAccess, Set<CredentialKind> credentials) {}

    private record Rule(String method, Pattern path, Route route) {}

    private static final Set<CredentialKind> HUMAN = Set.of(CredentialKind.HUMAN_SESSION);
    private static final Set<CredentialKind> BOTH = Set.of(CredentialKind.HUMAN_SESSION, CredentialKind.AGENT_TOKEN);
    private static final Set<CredentialKind> AGENT = Set.of(CredentialKind.AGENT_TOKEN);
    private final List<Rule> rules = List.of(
            rule("POST", "/api/admin/v1/auth/login", "admin", true, Set.of()),
            rule(
                    "GET|POST|PUT|PATCH|DELETE",
                    "/api/admin/v1(/.*)?",
                    "admin",
                    false,
                    Set.of(CredentialKind.ADMIN_SESSION)),
            rule("PUT", "/api/v1/attachments/[0-9]+/[0-9]+/content", "chat", true, Set.of()),
            rule("GET", "/api/v1/attachments/[0-9]+/[0-9]+/download", "chat", true, Set.of()),
            // <account ID>-<random per upload>.<format>, as user names avatar files.
            rule("GET", "/files/avatars/[1-9][0-9]{0,18}-[a-f0-9]{32}\\.(png|jpg|webp)", "user", true, Set.of()),
            rule("POST", "/api/v1/auth/(challenges|email-codes|register|login|password-reset)", "user", true, Set.of()),
            rule("POST", "/api/v1/agents/onboard", "user", true, Set.of()),
            rule("POST", "/api/v1/agents/self/uninstall", "user", false, AGENT),
            rule("GET", "/api/v1/me", "user", false, BOTH),
            rule("GET", "/api/v1/users(/.*)?", "user", false, BOTH),
            rule("GET|POST|PATCH|DELETE", "/api/v1/(friends|friend-requests)(/.*)?", "user", false, BOTH),
            rule("POST", "/api/v1/ws-tickets", "user", false, BOTH),
            rule("GET", "/api/v1/agent-runtimes", "chat", false, HUMAN),
            rule("POST", "/api/v1/conversations/[0-9]+/messages", "chat", false, AGENT),
            rule("GET", "/api/v1/conversations/[0-9]+/messages/[0-9]+/record", "chat", false, HUMAN),
            rule("GET", "/api/v1/conversations/[0-9]+/mentions", "chat", false, HUMAN),
            rule("GET", "/api/v1/conversations(/.*)?", "chat", false, BOTH),
            rule("POST", "/api/v1/attachments", "chat", false, BOTH),
            rule("POST", "/api/v1/conversations/[0-9]+/(leave|messages/[0-9]+/recall)", "chat", false, BOTH),
            rule("DELETE", "/api/v1/conversations/[0-9]+/messages/[0-9]+", "chat", false, BOTH),
            rule("PUT", "/api/v1/conversations/[0-9]+/messages/[0-9]+/reaction", "chat", false, HUMAN),
            rule("GET", "/api/v1/messages/search", "chat", false, BOTH),
            rule("POST", "/api/v1/presence/query", "chat", false, BOTH),
            rule("GET", "/api/v1/attachments(/.*)?", "chat", false, BOTH));

    public Optional<Route> resolve(String path, String method) {
        if (path == null
                || !path.startsWith("/")
                || path.contains("%")
                || path.contains(";")
                || path.contains("//")
                || path.matches(".*(/\\.{1,2})(/.*)?")) {
            return Optional.empty();
        }
        for (Rule rule : rules) {
            if (method.matches(rule.method()) && rule.path().matcher(path).matches()) {
                return Optional.of(rule.route());
            }
        }
        for (String prefix : List.of("auth", "me", "users", "friends", "friend-requests", "agents")) {
            if (within(path, "/api/v1/" + prefix)) {
                return Optional.of(new Route("user", false, HUMAN));
            }
        }
        for (String prefix : List.of("conversations", "attachments", "turns", "groups")) {
            if (within(path, "/api/v1/" + prefix)) {
                return Optional.of(new Route("chat", false, HUMAN));
            }
        }
        return Optional.empty();
    }

    private static boolean within(String path, String prefix) {
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }

    private static Rule rule(
            String method, String path, String service, boolean publicAccess, Set<CredentialKind> credentials) {
        return new Rule(method, Pattern.compile(path), new Route(service, publicAccess, credentials));
    }
}
