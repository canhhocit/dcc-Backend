package com.dcc.environment.ssh;

import com.dcc.common.exception.ValidationException;

import java.util.Locale;

public enum SshAuthType {
    NONE,
    PASSWORD,
    KEY_PATH,
    PRIVATE_KEY;

    public static SshAuthType parseRemoteAuthType(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ValidationException("Authentication type is required (PASSWORD, KEY_PATH, or PRIVATE_KEY)");
        }
        try {
            SshAuthType type = SshAuthType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            if (type == NONE) {
                throw new ValidationException("Remote SSH environment requires PASSWORD, KEY_PATH, or PRIVATE_KEY authentication");
            }
            return type;
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Unsupported authentication type: " + raw + ". Allowed values: PASSWORD, KEY_PATH, PRIVATE_KEY");
        }
    }
}
