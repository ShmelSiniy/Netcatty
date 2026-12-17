package io.github.shmelsiniy.netcatty.android;

public final class AgentPolicyCheck {
    public static void main(String[] args) {
        for (AgentPolicy.Mode mode : AgentPolicy.Mode.values()) {
            check(AgentPolicy.decide(mode, "unknown", true) == AgentPolicy.Decision.DENY);
            check(AgentPolicy.decide(mode, "terminal_read_context", false) == AgentPolicy.Decision.DENY);
            check(AgentPolicy.decide(mode, "terminal_read_context", true) == AgentPolicy.Decision.ALLOW);
        }
        check(AgentPolicy.decide(null, "terminal_execute", true) == AgentPolicy.Decision.DENY);
        check(AgentPolicy.decide(AgentPolicy.Mode.OBSERVER, "terminal_execute", true) == AgentPolicy.Decision.DENY);
        check(AgentPolicy.decide(AgentPolicy.Mode.CONFIRM, "terminal_execute", true) == AgentPolicy.Decision.APPROVAL_REQUIRED);
        check(AgentPolicy.decide(AgentPolicy.Mode.AUTO, "terminal_execute", true) == AgentPolicy.Decision.ALLOW);
        check(!AgentPolicy.hasUnsafeCharacters("ls -la\n\tgrep 'x' file ü 日本"));
        for (String bad : new String[]{"ls \u202e", "a\u200bb", "x\u001b[31m", "a\u2066b", "a\ufeffb", "a\rb",
                "a\u2028b", "a\u0000b", "a\u007fb"}) check(AgentPolicy.hasUnsafeCharacters(bad));
    }
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Agent permission decision failed");
    }
}
