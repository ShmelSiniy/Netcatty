package io.github.shmelsiniy.netcatty.android;

/** Authorization decisions for actions requested by an AI provider. */
final class AgentPolicy {
    enum Mode { OBSERVER, CONFIRM, AUTO }
    enum Decision { ALLOW, APPROVAL_REQUIRED, DENY }

    private AgentPolicy() {}

    static Decision decide(Mode mode, String tool, boolean contextEnabled) {
        if (mode == null || tool == null) return Decision.DENY;
        if ("terminal_read_context".equals(tool)) {
            return contextEnabled ? Decision.ALLOW : Decision.DENY;
        }
        if (!"terminal_execute".equals(tool) || mode == Mode.OBSERVER) return Decision.DENY;
        return mode == Mode.CONFIRM ? Decision.APPROVAL_REQUIRED : Decision.ALLOW;
    }

    /** True for control or invisible formatting characters (bidi overrides, zero-width, ESC...) other than \n and \t. */
    static boolean hasUnsafeCharacters(String text) {
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\n' || cp == '\t') continue;
            if (Character.getType(cp) == Character.FORMAT || Character.isISOControl(cp)
                    || cp == 0x2028 || cp == 0x2029) return true;
        }
        return false;
    }
}
