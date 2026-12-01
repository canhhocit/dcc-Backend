package com.dcc.environment.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecretCryptoServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void encryptAndDecryptRoundTripWithGeneratedMasterKeyFile() {
        Path keyFile = tempDir.resolve(".dcc-master.key");
        SecretCryptoService service = new SecretCryptoService("", keyFile.toString());

        assertTrue(Files.exists(keyFile));

        String cipher1 = service.encrypt("super-secret-password");
        String cipher2 = service.encrypt("super-secret-password");

        assertTrue(cipher1.startsWith("v1:"));
        assertNotEquals(cipher1, cipher2); // Random 12-byte IV per encryption
        assertEquals("super-secret-password", service.decrypt(cipher1));
        assertEquals("super-secret-password", service.decrypt(cipher2));

        // Reloading from same key file decrypts existing ciphertext
        SecretCryptoService reloaded = new SecretCryptoService("", keyFile.toString());
        assertEquals("super-secret-password", reloaded.decrypt(cipher1));
    }

    @Test
    void supportsConfiguredBase64MasterKeyAndHandlesNulls() {
        byte[] raw = new byte[32];
        for (int i = 0; i < raw.length; i++) {
            raw[i] = (byte) (i + 1);
        }
        String b64 = Base64.getEncoder().encodeToString(raw);
        SecretCryptoService service = new SecretCryptoService(b64, tempDir.resolve("unused.key").toString());

        assertNull(service.encrypt(null));
        assertNull(service.encrypt(""));
        assertNull(service.decrypt(null));
        assertNull(service.decrypt("   "));

        String encrypted = service.encrypt("-----BEGIN OPENSSH PRIVATE KEY-----\nabc\n-----END OPENSSH PRIVATE KEY-----");
        assertEquals("-----BEGIN OPENSSH PRIVATE KEY-----\nabc\n-----END OPENSSH PRIVATE KEY-----", service.decrypt(encrypted));
        assertThrows(IllegalArgumentException.class, () -> service.decrypt("invalid-payload"));
    }
}
