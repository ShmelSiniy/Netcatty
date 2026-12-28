package io.github.shmelsiniy.netcatty.android;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;

public final class AgentLimitsCheck {
    private static void check(boolean value) { if (!value) throw new AssertionError(); }

    private static AiClient.Turn call(String format, int number) throws Exception {
        String id = "call" + number;
        JSONObject assistant = new JSONObject().put("role", "assistant").put("content", "working");
        JSONArray calls = new JSONArray().put(new JSONObject().put("id", id).put("name", "terminal_execute")
                .put("arguments", new JSONObject().put("command", "pwd")));
        return new AiClient.Turn(assistant, "step", calls);
    }

    private static class Actions implements AgentLoop.Actions {
        int executions;
        Exception failure;
        public boolean isActive() { return true; }
        public String readContext() { return ""; }
        public String execute(String command, boolean requireApproval) throws Exception {
            executions++;
            if (failure != null) throw failure;
            return "ok";
        }
    }

    private static void limit() throws Exception {
        for (String format : new String[]{"openai", "anthropic"}) {
            Actions actions = new Actions();
            int[] completions = {0};
            JSONArray messages = new JSONArray().put(AiClient.message("user", "go"));
            String result = AgentLoop.run((history, tools) -> {
                check(tools.length() == 1);
                return call(format, completions[0]++);
            }, format, messages, AgentPolicy.Mode.AUTO, false, actions);
            check(actions.executions == AgentLoop.MAX_STEPS - 1);
            check(completions[0] == AgentLoop.MAX_STEPS + 1);
            check(result.contains("step") && result.contains("limit"));
            check("assistant".equals(messages.getJSONObject(messages.length() - 1).getString("role")));
        }
    }

    private static void interrupted() throws Exception {
        Actions actions = new Actions();
        actions.failure = new AgentLoop.CommandInterrupted("The command has not finished.", "half", false);
        int[] step = {0};
        String result = AgentLoop.run((history, tools) -> {
            if (step[0]++ == 0) return call("anthropic", 0);
            JSONObject block = (JSONObject) history.getJSONObject(history.length() - 1).getJSONArray("content").get(0);
            check(block.getBoolean("is_error") && block.getString("content").contains("half"));
            return new AiClient.Turn(AiClient.message("assistant", "done"), "done", new JSONArray());
        }, "anthropic", new JSONArray().put(AiClient.message("user", "go")), AgentPolicy.Mode.AUTO, false, actions);
        check(result.endsWith("done"));

        Actions closed = new Actions();
        closed.failure = new AgentLoop.SessionClosed();
        int[] requests = {0};
        AgentLoop.run((history, tools) -> call("openai", requests[0]++), "openai",
                new JSONArray().put(AiClient.message("user", "go")), AgentPolicy.Mode.AUTO, false, closed);
        check(closed.executions == 2 && requests[0] == 4);
    }

    private static void partial() throws Exception {
        StringBuilder seen = new StringBuilder();
        int[] step = {0};
        try {
            AgentLoop.run((history, tools) -> {
                if (step[0]++ == 0) return call("openai", 0);
                throw new IOException("offline");
            }, "openai", new JSONArray().put(AiClient.message("user", "go")), () -> AgentPolicy.Mode.AUTO, false,
                    new Actions(), value -> { seen.setLength(0); seen.append(value); });
            throw new AssertionError();
        } catch (IOException expected) {
            check("step".equals(seen.toString()));
        }
    }

    private static void retry() throws Exception {
        long[] delays = {0, 0};
        int[] tries = {0};
        check("ok".equals(AiClient.withRetry(() -> {
            if (tries[0]++ < 2) throw tries[0] == 1 ? new IOException("reset") : new AiClient.TransientError("529");
            return "ok";
        }, () -> false, delays)));
        check(tries[0] == 3);
        for (IOException failure : new IOException[]{new AiClient.ProviderError("400"), new IOException("reset")}) {
            int[] attempts = {0};
            boolean cancelled = !(failure instanceof AiClient.ProviderError);
            try {
                AiClient.withRetry(() -> { attempts[0]++; throw failure; }, () -> cancelled, delays);
                throw new AssertionError();
            } catch (IOException expected) {
                check(attempts[0] == 1);
            }
        }
    }

    private static void compaction() throws Exception {
        char[] chars = new char[40000];
        java.util.Arrays.fill(chars, 'x');
        JSONArray messages = new JSONArray().put(AiClient.message("user", "go"));
        for (int i = 0; i < 60; i++) {
            messages.put(new JSONObject().put("role", "tool").put("tool_call_id", "c" + i).put("content", new String(chars)));
        }
        AgentLoop.compact(messages, 700 * 1024);
        check(AgentLoop.size(messages) <= 700 * 1024 && messages.length() == 61);
        check(messages.getJSONObject(60).getString("content").length() == 40000);
        check(messages.getJSONObject(1).getString("content").endsWith("[Older output trimmed]"));
    }

    public static void main(String[] args) throws Exception {
        limit();
        interrupted();
        partial();
        retry();
        compaction();
        System.out.println("Agent limit, interruption, retry and history checks passed.");
    }
}
