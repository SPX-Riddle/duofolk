package com.duofolk.common.web;

import jakarta.servlet.http.HttpServletRequest;

/** A narrowly selected streaming endpoint that enforces its own body size limit. */
@FunctionalInterface
public interface RawRequestBody {
    boolean matches(HttpServletRequest request);
}
