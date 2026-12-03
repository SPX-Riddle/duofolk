package com.duofolk.user.agent;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.protocol.Product;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.user.account.RegistrationRules;
import com.duofolk.user.agent.dto.OnboardRequest;

import java.util.regex.Pattern;

final class OnboardingRules {
    static final Pattern RUNTIME_FORMAT = Pattern.compile("[a-z][a-z0-9-]{0,31}");
    private static final int MAX_NAME_LENGTH = 32;

    private OnboardingRules() {}

    static void validate(OnboardRequest request) {
        if (request == null
                || request.code() == null
                || !request.code().matches(Pattern.quote(Product.CONNECTOR_TOKEN_PREFIX) + "[A-Za-z0-9]{1,128}")
                || !bounded(request.installId(), 128)
                || request.connector() == null
                || !bounded(request.connector().version(), 64)
                || !bounded(request.connector().os(), 32)
                || !bounded(request.connector().arch(), 32)) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Invalid onboarding metadata");
        }
        if (request.runtime() == null
                || !RUNTIME_FORMAT.matcher(request.runtime()).matches()) {
            throw failure(ProtocolError.UNSUPPORTED_RUNTIME, "Unsupported runtime");
        }
        if (request.name() != null) {
            RegistrationRules.normalizeNickname(request.name());
        }
    }

    static String defaultName(String owner, String runtime, String language) {
        String suffix = ("zh-CN".equals(language) ? "的 " : "'s ") + runtime;
        if (suffix.length() >= MAX_NAME_LENGTH) {
            return runtime;
        }
        int count = Math.min(owner.codePointCount(0, owner.length()), MAX_NAME_LENGTH - suffix.length());
        return owner.substring(0, owner.offsetByCodePoints(0, count)) + suffix;
    }

    private static boolean bounded(String text, int length) {
        return text != null
                && !text.isBlank()
                && text.length() <= length
                && text.codePoints().noneMatch(Character::isISOControl);
    }

    private static ApiException failure(ProtocolError code, String message) {
        return new ApiException(ErrorCode.fromCode(code.code), message);
    }
}
