package com.duofolk.user.account;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.common.core.protocol.ProtocolLimits;
import com.duofolk.user.api.UserProfile;
import org.springframework.stereotype.Service;

import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class AvatarService {
    /** {@code <account ID>-<random per upload>.<format>}: every account has its own files. */
    private static final Pattern KEY = Pattern.compile("[1-9][0-9]{0,18}-[a-f0-9]{32}\\.(png|jpg|webp)");

    private final AvatarTransactions transactions;
    private final AvatarStore storage;
    private final AvatarFiles files;
    static final int MAX_BYTES = ProtocolLimits.MAX_AVATAR_BYTES;

    public AvatarService(AvatarTransactions transactions, AvatarStore storage, AvatarFiles files) {
        this.transactions = transactions;
        this.storage = storage;
        this.files = files;
    }

    public UserProfile upload(long id, byte[] input) {
        // Avatars are stored and served exactly as uploaded; only the format and size are checked. Object storage
        // is never called in a transaction, so the file is written first and the account points at it afterwards.
        String key = id + "-" + UUID.randomUUID().toString().replace("-", "") + "." + format(input);
        storage.put(key, input);
        try {
            return transactions.upload(id, key);
        } catch (ApiException rejected) {
            // Only a rejected change surely left nothing pointing at the file; after a database failure the commit
            // may have happened, so that file stays.
            files.deleteSoon(key);
            throw rejected;
        }
    }

    public byte[] read(String key) {
        if (!KEY.matcher(key).matches()) {
            throw AccountAccess.fail(ProtocolError.NOT_FOUND, "Avatar not found");
        }
        return storage.get(key);
    }

    /** File extension of a PNG, JPEG or WebP image identified by its signature. */
    static String format(byte[] input) {
        if (input.length == 0 || input.length > MAX_BYTES) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Avatar must contain at most 20 MiB");
        }
        if (starts(input, 0, 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a)) {
            return "png";
        }
        if (starts(input, 0, 0xff, 0xd8, 0xff)) {
            return "jpg";
        }
        if (starts(input, 0, 'R', 'I', 'F', 'F') && starts(input, 8, 'W', 'E', 'B', 'P')) {
            return "webp";
        }
        throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Invalid avatar image");
    }
    /** Content type for a stored avatar key. */
    static String contentType(String key) {
        return key.endsWith(".png") ? "image/png" : key.endsWith(".webp") ? "image/webp" : "image/jpeg";
    }

    private static boolean starts(byte[] input, int offset, int... signature) {
        if (input.length < offset + signature.length) {
            return false;
        }
        for (int i = 0; i < signature.length; i++) {
            if ((input[offset + i] & 0xff) != signature[i]) {
                return false;
            }
        }
        return true;
    }
}
