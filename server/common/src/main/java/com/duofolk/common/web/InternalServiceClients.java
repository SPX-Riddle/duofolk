package com.duofolk.common.web;

import com.duofolk.common.core.config.DeploymentProperties;

import java.net.URI;
import java.time.Clock;

/** Builds signed clients for the internal APIs of other services. */
public class InternalServiceClients {
    private final DeploymentProperties deployment;
    private final InternalHttpProperties http;

    public InternalServiceClients(DeploymentProperties deployment, InternalHttpProperties http) {
        this.deployment = deployment;
        this.http = http;
    }

    /** A client for {@code base} as given; the caller adds any path prefix itself. */
    public InternalServiceClient create(URI base, String caller) {
        return new InternalServiceClient(base, caller, deployment.internalSecret(), Clock.systemUTC(), http);
    }

    /** A client for a service URL; a URL without a path gets this deployment's base path. */
    public InternalServiceClient forService(String url, String caller) {
        return create(serviceBase(url, deployment.basePath()), caller);
    }

    public static URI serviceBase(String url, String basePath) {
        var base = URI.create(url);
        if (base.getHost() == null
                || base.getUserInfo() != null
                || base.getQuery() != null
                || base.getFragment() != null
                || !("http".equals(base.getScheme()) || "https".equals(base.getScheme()))) {
            throw new IllegalArgumentException("Invalid internal service URL");
        }
        String path = base.getRawPath();
        if (path == null || path.isEmpty() || path.equals("/")) {
            path = basePath == null ? "" : basePath;
        }
        return URI.create(base.getScheme() + "://" + base.getRawAuthority() + path.replaceAll("/+$", ""));
    }
}
