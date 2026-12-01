package com.dcc.environment.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.EnumSet;

/**
 * Encrypts and decrypts SSH credentials at rest using AES-256-GCM with a 12-byte random IV.
 * Ciphertext format: {@code v1:<base64(iv + ciphertext)>}.
 */
@Service
public class SecretCryptoService {

    private static final Logger log = LoggerFactory.getLogger(SecretCryptoService.class);
    private static final String VERSION_PREFIX = "v1:";
    private static final String ALGORITHM = "AES";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int KEY_LENGTH_BYTES = 32;
    private static final int IV_LENGTH_BYTES = 12;
    private static final int GCM_TAG_LENGTH_BITS = 128;

    private final SecretKey secretKey;
    private final SecureRandom secureRandom = new SecureRandom();

    public SecretCryptoService(
            @Value("${dcc.security.master-key:}") String configuredMasterKey,
            @Value("${dcc.security.master-key-file:./data/.dcc-master.key}") String masterKeyFilePath
    ) {
        byte[] keyBytes = resolveMasterKey(configuredMasterKey, masterKeyFilePath);
        this.secretKey = new SecretKeySpec(keyBytes, ALGORITHM);
    }

    public String encrypt(String plaintext) {
        if (plaintext == null || plaintext.isEmpty()) {
            return null;
        }
        try {
            byte[] iv = new byte[IV_LENGTH_BYTES];
            secureRandom.nextBytes(iv);

            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, new GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv));
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));

            byte[] combined = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);

            return VERSION_PREFIX + Base64.getEncoder().encodeToString(combined);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to encrypt secret", ex);
        }
    }

    public String decrypt(String encryptedValue) {
        if (encryptedValue == null || encryptedValue.isBlank()) {
            return null;
        }
        if (!encryptedValue.startsWith(VERSION_PREFIX)) {
            throw new IllegalArgumentException("Unsupported encrypted secret format");
        }
        try {
            byte[] combined = Base64.getDecoder().decode(encryptedValue.substring(VERSION_PREFIX.length()));
            if (combined.length <= IV_LENGTH_BYTES) {
                throw new IllegalArgumentException("Invalid encrypted secret payload");
            }
            byte[] iv = new byte[IV_LENGTH_BYTES];
            byte[] ciphertext = new byte[combined.length - IV_LENGTH_BYTES];
            System.arraycopy(combined, 0, iv, 0, IV_LENGTH_BYTES);
            System.arraycopy(combined, IV_LENGTH_BYTES, ciphertext, 0, ciphertext.length);

            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, secretKey, new GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv));
            byte[] decrypted = cipher.doFinal(ciphertext);
            return new String(decrypted, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            throw new IllegalStateException("Failed to decrypt secret", ex);
        }
    }

    private byte[] resolveMasterKey(String configuredMasterKey, String masterKeyFilePath) {
        if (configuredMasterKey != null && !configuredMasterKey.isBlank()) {
            byte[] decoded = decodeMasterKey(configuredMasterKey.trim(), "dcc.security.master-key");
            log.info("Loaded 256-bit master encryption key from dcc.security.master-key");
            return decoded;
        }

        Path keyPath = Paths.get(masterKeyFilePath).toAbsolutePath().normalize();
        try {
            if (Files.exists(keyPath)) {
                String content = Files.readString(keyPath, StandardCharsets.UTF_8).trim();
                byte[] decoded = decodeMasterKey(content, keyPath.toString());
                log.info("Loaded 256-bit master encryption key from {}", keyPath);
                return decoded;
            }

            Path parent = keyPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }

            byte[] generated = new byte[KEY_LENGTH_BYTES];
            secureRandom.nextBytes(generated);
            String encoded = Base64.getEncoder().encodeToString(generated);

            Files.writeString(
                    keyPath,
                    encoded,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE
            );
            tryRestrictPermissions(keyPath);
            log.info("Generated and persisted new 256-bit master encryption key at {}", keyPath);
            return generated;
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to initialize master encryption key at " + keyPath, ex);
        }
    }

    private byte[] decodeMasterKey(String base64Value, String source) {
        try {
            byte[] decoded = Base64.getDecoder().decode(base64Value);
            if (decoded.length != KEY_LENGTH_BYTES) {
                throw new IllegalArgumentException(
                        "Master key from " + source + " must decode to exactly " + KEY_LENGTH_BYTES + " bytes (got " + decoded.length + ")"
                );
            }
            return decoded;
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("Invalid base64 master key from " + source + ": " + ex.getMessage(), ex);
        }
    }

    private void tryRestrictPermissions(Path keyPath) {
        try {
            Files.setPosixFilePermissions(
                    keyPath,
                    EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)
            );
        } catch (UnsupportedOperationException | IOException ignored) {
            // Windows NTFS does not support POSIX permissions; ignore gracefully
        }
    }
}
