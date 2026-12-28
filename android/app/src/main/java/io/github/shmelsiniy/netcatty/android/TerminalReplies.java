package io.github.shmelsiniy.netcatty.android;

import java.util.regex.Pattern;

final class TerminalReplies {
    private static final Pattern REPLY = Pattern.compile(
            "\u001b\\[[IO]"
            + "|\u001b\\[[?>]?[0-9;]*c"
            + "|\u001b\\[0n"
            + "|\u001b\\[\\??[0-9]+;[0-9]+R"
            + "|\u001b\\[\\??[0-9]+;[0-9]+\\$y"
            + "|\u001b\\[\\?[0-9;]*u"
            + "|\u001b\\[\\?997;[0-9]n"
            + "|\u001b\\[[468];[0-9]+;[0-9]+t"
            + "|\u001b\\](?:4;[0-9]+|1[0-9]);rgb:[0-9a-fA-F/]+(?:\u001b\\\\|\u0007)"
            + "|\u001bP[0-9]\\$r[ -~]*\u001b\\\\");

    private TerminalReplies() {}

    static boolean matches(String value) {
        return value != null && value.length() <= 256 && REPLY.matcher(value).matches();
    }
}
