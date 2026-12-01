package com.dcc.environment.ssh;

import java.util.List;
import java.util.StringJoiner;

/**
 * Safely quotes arguments for POSIX sh execution over SSH.
 */
public final class SshShellQuoter {

    private SshShellQuoter() {
    }

    public static String quote(String arg) {
        if (arg == null) {
            return "''";
        }
        return "'" + arg.replace("'", "'\"'\"'") + "'";
    }

    public static String buildCommand(String executable, List<String> args) {
        StringJoiner joiner = new StringJoiner(" ");
        joiner.add(executable);
        if (args != null) {
            for (String arg : args) {
                joiner.add(quote(arg));
            }
        }
        return joiner.toString();
    }
}
