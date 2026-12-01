package com.dcc.environment.ssh;

public record SshConnectionSpec(
        String host,
        int port,
        String username,
        SshAuthType authType,
        String keyPath,
        String secret,
        String passphrase,
        String expectedHostFingerprint
) {
    @Override
    public String toString() {
        return "SshConnectionSpec[host=" + host
                + ", port=" + port
                + ", username=" + username
                + ", authType=" + authType
                + ", keyPath=" + keyPath
                + ", hasSecret=" + (secret != null && !secret.isEmpty())
                + ", hasPassphrase=" + (passphrase != null && !passphrase.isEmpty())
                + ", hasExpectedFingerprint=" + (expectedHostFingerprint != null && !expectedHostFingerprint.isBlank())
                + "]";
    }
}
