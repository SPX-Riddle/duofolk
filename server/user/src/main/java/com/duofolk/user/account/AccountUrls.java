package com.duofolk.user.account;

import java.net.URI;

public final class AccountUrls {
    private AccountUrls() {}

    public static String base(String publicBaseUrl, String basePath) {
        URI base = URI.create(publicBaseUrl);
        if (base.getHost() == null
                || base.getUserInfo() != null
                || base.getQuery() != null
                || base.getFragment() != null
                || !("https".equals(base.getScheme()) || "http".equals(base.getScheme()))) {
            throw new IllegalArgumentException("Invalid PUBLIC_BASE_URL");
        }
        String path = base.getRawPath();
        if (path == null || path.isEmpty() || path.equals("/")) {
            path = basePath;
        }
        if (path == null || path.equals("/")) {
            path = "";
        }
        if (!path.isEmpty() && !path.startsWith("/")) {
            throw new IllegalArgumentException("BASE_PATH must start with a slash");
        }
        return base.getScheme() + "://" + base.getRawAuthority() + path.replaceAll("/+$", "");
    }
}
