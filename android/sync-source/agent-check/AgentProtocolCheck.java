package io.github.shmelsiniy.netcatty.android;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;

public final class AgentProtocolCheck {
    private static void check(boolean value) { if (!value) throw new AssertionError(); }
    private static JSONObject openaiCall(String id, String command) throws Exception {
        JSONObject function = new JSONObject().put("name", "terminal_execute")
                .put("arguments", new JSONObject().put("command", command).toString());
        JSONObject call = new JSONObject().put("id", id).put("type", "function").put("function", function);
        JSONObject message = new JSONObject().put("role", "assistant").put("content", JSONObject.NULL)
                .put("tool_calls", new JSONArray().put(call));
        return new JSONObject().put("choices", new JSONArray().put(new JSONObject()
                .put("finish_reason", "tool_calls").put("message", message)));
    }
    private static JSONObject anthropicCall(String id) throws Exception {
        return new JSONObject().put("stop_reason", "tool_use").put("content", new JSONArray()
                .put(new JSONObject().put("type", "thinking").put("thinking", "x").put("signature", "sig"))
                .put(new JSONObject().put("type", "tool_use").put("id", id).put("name", "terminal_execute")
                        .put("input", new JSONObject().put("command", "pwd"))));
    }
    private static class FakeActions implements AgentLoop.Actions {
        int executions;
        boolean approved;
        boolean active = true;
        public boolean isActive() { return active; }
        public String readContext() { return "visible output"; }
        public String execute(String command, boolean requireApproval) {
            executions++;
            approved = requireApproval;
            return "ok";
        }
    }
    public static void main(String[] args) throws Exception {
        JSONArray initial = new JSONArray().put(AiClient.message("user", "hello"));
        JSONObject anthropicDefault = new AiClient("https://example.com", "model", "", "anthropic", "default").buildPayload(initial, null);
        check(!anthropicDefault.has("thinking") && anthropicDefault.getInt("max_tokens") == 8192);
        JSONObject anthropicHigh = new AiClient("https://example.com", "model", "", "anthropic", "high").buildPayload(initial, null);
        check(anthropicHigh.getJSONObject("thinking").getInt("budget_tokens") == 4096);
        check(anthropicHigh.getInt("max_tokens") > 8192 && anthropicHigh.has("system"));
        JSONObject openaiLow = new AiClient("https://example.com", "model", "", "openai", "low").buildPayload(initial, null);
        check("low".equals(openaiLow.getString("reasoning_effort")));
        check("system".equals(openaiLow.getJSONArray("messages").getJSONObject(0).getString("role")));
        JSONObject autoPayload = new AiClient("https://api.deepseek.com", "deepseek-flash", "", "openai", "default")
                .buildPayload(initial, AgentLoop.tools("openai", AgentPolicy.Mode.AUTO, true));
        check(autoPayload.getJSONArray("tools").length() == 2);
        check("auto".equals(autoPayload.getString("tool_choice")));
        check(autoPayload.getJSONArray("messages").getJSONObject(0).getString("content").contains("terminal_execute"));
        JSONObject observerPayload = new AiClient("https://api.deepseek.com", "deepseek-flash", "", "openai", "default")
                .buildPayload(initial, AgentLoop.tools("openai", AgentPolicy.Mode.OBSERVER, true));
        check(observerPayload.getJSONArray("tools").length() == 1);
        check(!observerPayload.getJSONArray("messages").getJSONObject(0).getString("content").contains("terminal_execute"));
        check(initial.length() == 1);
        JSONArray automaticMessages = new JSONArray().put(AiClient.message("user", "Run pwd"));
        FakeActions automaticActions = new FakeActions();
        final int[] automaticStep = {0};
        AgentLoop.Provider automaticProvider = (history, tools) -> {
            check(tools.length() == 2);
            if (automaticStep[0]++ == 0) return AiClient.parseTurn(openaiCall("auto1", "pwd"), "openai");
            check("ok".equals(history.getJSONObject(2).getString("content")));
            return new AiClient.Turn(AiClient.message("assistant", "done"), "done", new JSONArray());
        };
        check("done".equals(AgentLoop.run(automaticProvider, "openai", automaticMessages,
                AgentPolicy.Mode.AUTO, true, automaticActions)));
        check(automaticActions.executions == 1 && !automaticActions.approved);
        check(AiClient.parseTurn(openaiCall("c1", "pwd"), "openai").calls.length() == 1);
        JSONObject invalid = openaiCall("c1", "pwd");
        invalid.getJSONArray("choices").getJSONObject(0).put("finish_reason", "length");
        try { AiClient.parseTurn(invalid, "openai"); throw new AssertionError(); }
        catch (AiClient.ProviderError expected) { }
        JSONObject partial = new JSONObject().put("choices", new JSONArray().put(new JSONObject()
                .put("finish_reason", "length").put("message", AiClient.message("assistant", "partial"))));
        check(AiClient.parseTurn(partial, "openai").text.startsWith("partial\n\n["));
        JSONObject cut = new JSONObject().put("stop_reason", "max_tokens").put("content", new JSONArray());
        check(AiClient.parseTurn(cut, "anthropic").text.startsWith("["));
        JSONObject paused = new JSONObject().put("stop_reason", "pause_turn").put("content", new JSONArray());
        try { AiClient.parseTurn(paused, "anthropic"); throw new AssertionError(); }
        catch (AiClient.ProviderError expected) { }
        for (String format : new String[]{"openai", "anthropic"}) {
            for (AgentPolicy.Mode mode : AgentPolicy.Mode.values()) {
                JSONArray messages = new JSONArray().put(AiClient.message("user", "test"));
                FakeActions actions = new FakeActions();
                final int[] step = {0};
                AgentLoop.Provider provider = (history, tools) -> {
                    if (step[0]++ == 0) {
                        check(tools.length() == (mode == AgentPolicy.Mode.OBSERVER ? 0 : 1));
                        return AiClient.parseTurn("openai".equals(format) ? openaiCall("id1", "pwd") : anthropicCall("id1"), format);
                    }
                    check(history.length() == 3);
                    if ("openai".equals(format)) {
                        check("tool".equals(history.getJSONObject(2).getString("role")));
                        check("id1".equals(history.getJSONObject(2).getString("tool_call_id")));
                    } else {
                        check("sig".equals(history.getJSONObject(1).getJSONArray("content").getJSONObject(0).getString("signature")));
                        check("id1".equals(history.getJSONObject(2).getJSONArray("content").getJSONObject(0).getString("tool_use_id")));
                    }
                    return new AiClient.Turn(AiClient.message("assistant", "done"), "done", new JSONArray());
                };
                check("done".equals(AgentLoop.run(provider, format, messages, mode, false, actions)));
                check(actions.executions == (mode == AgentPolicy.Mode.OBSERVER ? 0 : 1));
                if (mode == AgentPolicy.Mode.CONFIRM) check(actions.approved);
                if (mode == AgentPolicy.Mode.AUTO) check(!actions.approved);
            }
        }
        JSONArray messages = new JSONArray().put(AiClient.message("user", "test"));
        FakeActions actions = new FakeActions();
        AgentLoop.Provider duplicate = (history, tools) -> AiClient.parseTurn(openaiCall("repeat", "pwd"), "openai");
        try { AgentLoop.run(duplicate, "openai", messages, AgentPolicy.Mode.AUTO, false, actions); throw new AssertionError(); }
        catch (IOException expected) { check(actions.executions == 1); }
        // Live mode: AUTO at first call, downgraded to OBSERVER before the second.
        final AgentPolicy.Mode[] live = {AgentPolicy.Mode.AUTO};
        FakeActions liveActions = new FakeActions() {
            @Override public String execute(String command, boolean requireApproval) {
                live[0] = AgentPolicy.Mode.OBSERVER;
                return super.execute(command, requireApproval);
            }
        };
        final int[] liveStep = {0};
        AgentLoop.Provider liveProvider = (history, tools) -> {
            if (liveStep[0]++ < 2) return AiClient.parseTurn(openaiCall("live" + liveStep[0], "pwd"), "openai");
            check(history.getJSONObject(history.length() - 1).getString("content").contains("not permitted"));
            return new AiClient.Turn(AiClient.message("assistant", "done"), "done", new JSONArray());
        };
        check("done".equals(AgentLoop.run(liveProvider, "openai", new JSONArray().put(AiClient.message("user", "x")),
                () -> live[0], true, liveActions)));
        check(liveActions.executions == 1);
        // Unsafe characters are rejected before reaching Actions.
        FakeActions unsafeActions = new FakeActions();
        final int[] unsafeStep = {0};
        AgentLoop.Provider unsafeProvider = (history, tools) -> {
            if (unsafeStep[0]++ == 0) return AiClient.parseTurn(openaiCall("u1", "ls \u202e"), "openai");
            check(history.getJSONObject(history.length() - 1).getString("content").startsWith("Invalid command: contains control"));
            return new AiClient.Turn(AiClient.message("assistant", "done"), "done", new JSONArray());
        };
        check("done".equals(AgentLoop.run(unsafeProvider, "openai", new JSONArray().put(AiClient.message("user", "x")),
                AgentPolicy.Mode.AUTO, true, unsafeActions)));
        check(unsafeActions.executions == 0);
        System.out.println("Agent protocol and permission checks passed.");
    }
}
