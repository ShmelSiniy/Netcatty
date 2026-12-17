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
}
