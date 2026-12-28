package io.github.shmelsiniy.netcatty.android;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.util.HashSet;

/** Runs a bounded sequence of provider tool calls for a single user turn. */
final class AgentLoop {
    interface Provider {
        AiClient.Turn complete(JSONArray messages, JSONArray tools) throws Exception;
    }

    interface Actions {
        boolean isActive();
        String readContext() throws Exception;
        String execute(String command, boolean requireApproval) throws Exception;
    }

    static final int MAX_STEPS = 30;
    static final int MAX_CALLS = 60;
    private static final int HISTORY_BYTES = 700 * 1024;
    private static final String TRIMMED = "\n[Older output trimmed]";

    static String run(AiClient client, JSONArray messages, java.util.function.Supplier<AgentPolicy.Mode> mode,
                      boolean contextEnabled, Actions actions, java.util.function.Consumer<String> partial) throws Exception {
        return run(client::complete, client.format, messages, mode, contextEnabled, actions, partial);
    }

    static String run(Provider provider, String format, JSONArray messages, AgentPolicy.Mode mode,
                      boolean contextEnabled, Actions actions) throws Exception {
        return run(provider, format, messages, () -> mode, contextEnabled, actions);
    }

    static String run(Provider provider, String format, JSONArray messages, java.util.function.Supplier<AgentPolicy.Mode> mode,
                      boolean contextEnabled, Actions actions) throws Exception {
        return run(provider, format, messages, mode, contextEnabled, actions, value -> { });
    }

    /** The tool list uses the mode at start; every call is authorized with the mode current at dispatch. */
    static String run(Provider provider, String format, JSONArray messages, java.util.function.Supplier<AgentPolicy.Mode> mode,
                      boolean contextEnabled, Actions actions, java.util.function.Consumer<String> partial) throws Exception {
        JSONArray tools = tools(format, mode.get(), contextEnabled);
        HashSet<String> seen = new HashSet<>();
        StringBuilder text = new StringBuilder();
        int totalCalls = 0;
        int closedFailures = 0;
        for (int step = 0; ; step++) {
            AiClient.Turn turn = next(provider, messages, tools, actions);
            append(text, turn.text, partial);
            if (turn.calls.length() == 0) {
                messages.put(turn.assistant);
                return text.toString();
            }
            // Validate the entire batch before performing any side effects.
            for (int i = 0; i < turn.calls.length(); i++) {
                JSONObject call = turn.calls.getJSONObject(i);
                if (!seen.add(call.getString("id"))) throw new IOException("Duplicate tool call ID.");
            }
            totalCalls += turn.calls.length();
            boolean limit = step >= MAX_STEPS - 1 || totalCalls > MAX_CALLS;
            messages.put(turn.assistant);
            if (limit || closedFailures >= 2) {
                JSONArray results = new JSONArray();
                for (int i = 0; i < turn.calls.length(); i++) {
                    addResult(format, messages, results, turn.calls.getJSONObject(i).getString("id"),
                            "Not executed: no further tools are available for this request. "
                                    + "Do not call tools. Summarize what was done and what remains.", true);
                }
                finishResults(format, messages, results);
                AiClient.Turn last = next(provider, messages, tools, actions);
                append(text, last.text, partial);
                if (limit) {
                    append(text, Tr.t("The tool limit for one request was reached; no further commands were run."), partial);
                }
                messages.put(last.calls.length() == 0 ? last.assistant : AiClient.message("assistant",
                        text.length() == 0 ? "Stopped." : text.toString()));
                return text.toString();
            }
            JSONArray anthropicResults = new JSONArray();
            for (int i = 0; i < turn.calls.length(); i++) {
                if (!actions.isActive() || Thread.currentThread().isInterrupted()) throw new InterruptedException();
                JSONObject call = turn.calls.getJSONObject(i);
                String name = call.getString("name");
                AgentPolicy.Decision decision = AgentPolicy.decide(mode.get(), name, contextEnabled);
                String result;
                boolean error = false;
                if (decision == AgentPolicy.Decision.DENY) {
                    result = "Tool is not permitted in the current mode.";
                    error = true;
                } else {
                    JSONObject args = call.getJSONObject("arguments");
                    if ("terminal_read_context".equals(name) && args.length() == 0) {
                        try {
                            result = actions.readContext();
                        } catch (InterruptedException stopped) {
                            throw stopped;
                        } catch (Exception unavailable) {
                            result = "Terminal output is temporarily unavailable.";
                            error = true;
                        }
                    } else if ("terminal_execute".equals(name) && args.length() == 1
                            && args.opt("command") instanceof String) {
                        String command = args.getString("command");
                        if (command.trim().isEmpty() || command.length() > 4000 || command.indexOf('\0') >= 0) {
                            result = "Invalid command.";
                            error = true;
                        } else if (AgentPolicy.hasUnsafeCharacters(command)) {
                            result = "Invalid command: contains control or invisible formatting characters.";
                            error = true;
                        } else {
                            try {
                                result = actions.execute(command, decision == AgentPolicy.Decision.APPROVAL_REQUIRED);
                            } catch (InterruptedException stopped) {
                                throw stopped;
                            } catch (ShellNotReady notReady) {
                                result = notReady.getMessage();
                                error = true;
                            } catch (SessionClosed gone) {
                                closedFailures++;
                                result = gone.getMessage();
                                error = true;
                            } catch (CommandNotSent rejected) {
                                result = rejected.getMessage();
                                error = true;
                            } catch (CommandInterrupted unfinished) {
                                if (unfinished.sessionClosed) closedFailures++;
                                result = unfinished.getMessage();
                                error = true;
                            } catch (Exception failure) {
                                throw new ActionFailure();
                            }
                        }
                    } else {
                        result = "Invalid tool arguments.";
                        error = true;
                    }
                }
                if (result == null) { result = "Action declined."; error = true; }
                if (result.length() > 40000) result = result.substring(0, 40000) + "\n[Output truncated]";
                addResult(format, messages, anthropicResults, call.getString("id"), result, error);
            }
            finishResults(format, messages, anthropicResults);
        }
    }

    private static AiClient.Turn next(Provider provider, JSONArray messages, JSONArray tools, Actions actions)
            throws Exception {
        if (!actions.isActive() || Thread.currentThread().isInterrupted()) throw new InterruptedException();
        compact(messages, HISTORY_BYTES);
        AiClient.Turn turn = provider.complete(messages, tools);
        if (!actions.isActive() || Thread.currentThread().isInterrupted()) throw new InterruptedException();
        return turn;
    }

    private static void append(StringBuilder text, String value, java.util.function.Consumer<String> partial) {
        if (value.isEmpty()) return;
        if (text.length() > 0) text.append("\n\n");
        text.append(value);
        partial.accept(text.toString());
    }

    private static void addResult(String format, JSONArray messages, JSONArray anthropicResults, String id,
                                  String result, boolean error) throws JSONException {
        if ("anthropic".equals(format)) {
            anthropicResults.put(new JSONObject().put("type", "tool_result")
                    .put("tool_use_id", id).put("content", result).put("is_error", error));
        } else {
            messages.put(new JSONObject().put("role", "tool").put("tool_call_id", id).put("content", result));
        }
    }

    private static void finishResults(String format, JSONArray messages, JSONArray anthropicResults) throws JSONException {
        if ("anthropic".equals(format)) messages.put(new JSONObject().put("role", "user").put("content", anthropicResults));
    }

    static int size(JSONArray messages) {
        return messages.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }

    static void compact(JSONArray messages, int limit) throws JSONException {
        int size = size(messages);
        if (size <= limit) return;
        java.util.List<JSONObject> results = new java.util.ArrayList<>();
        for (int i = 0; i < messages.length(); i++) {
            JSONObject message = messages.getJSONObject(i);
            if ("tool".equals(message.optString("role"))) results.add(message);
            JSONArray blocks = message.optJSONArray("content");
            for (int b = 0; blocks != null && b < blocks.length(); b++) {
                JSONObject block = blocks.getJSONObject(b);
                if ("tool_result".equals(block.optString("type"))) results.add(block);
            }
        }
        for (int keep : new int[] {2000, 200}) {
            for (int i = 0; i < results.size(); i++) {
                if (keep == 2000 && i == results.size() - 1) continue;
                String content = results.get(i).optString("content");
                if (content.length() <= keep + TRIMMED.length()) continue;
                String shorter = content.substring(0, keep) + TRIMMED;
                size -= JSONObject.quote(content).getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                        - JSONObject.quote(shorter).getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
                results.get(i).put("content", shorter);
                if (size <= limit) return;
            }
        }
    }

    /** Auto mode: prompt looks idle but the shell is not nonce-verified; one user confirmation is needed. */
    static final class BootstrapRequired extends IOException {
        BootstrapRequired() { super("Shell is not verified yet; confirmation required."); }
    }

    static final class ShellNotReady extends IOException {
        ShellNotReady() { this(""); }
        ShellNotReady(String hint) { super("Shell readiness is unknown; command was not sent. "
                + "Wait for an idle shell with an empty command line. " + hint
                + "Do not claim execution or repeatedly retry; explain the actual error."); }
    }

    static class CommandNotSent extends IOException {
        CommandNotSent(String reason) { super(reason + " Command was not sent."); }
    }

    static final class SessionClosed extends CommandNotSent {
        SessionClosed() { super("The SSH session is closed. Do not call tools again; write your final answer."); }
    }

    static final class CommandInterrupted extends IOException {
        final boolean sessionClosed;
        CommandInterrupted(String reason, String output, boolean sessionClosed) {
            super("ERROR: " + reason + " The command was sent to the terminal; it may have run, partly run, or still "
                    + "be running. Do not assume success and do not repeat it without checking."
                    + (sessionClosed ? " The SSH session is closed; do not call tools again." : "")
                    + (output.isEmpty() ? "\nNo output was captured." : "\nPartial output:\n" + output));
            this.sessionClosed = sessionClosed;
        }
    }

    static final class ActionFailure extends IOException {
        ActionFailure() { super("SSH action failed or timed out. The command may have run; check the server before retrying."); }
    }

    static JSONArray tools(String format, AgentPolicy.Mode mode, boolean contextEnabled) throws JSONException {
        JSONArray tools = new JSONArray();
        if (contextEnabled) tools.put(tool(format, "terminal_read_context", "Read visible terminal output.", false));
        if (mode != AgentPolicy.Mode.OBSERVER) tools.put(tool(format, "terminal_execute", "Run a shell command in the connected terminal and return its output and exit status. Runs via eval in the user's interactive shell: exit, exec and cd affect the session.", true));
        return tools;
    }

    private static JSONObject tool(String format, String name, String description, boolean command) throws JSONException {
        JSONObject properties = new JSONObject();
        JSONArray required = new JSONArray();
        if (command) {
            properties.put("command", new JSONObject().put("type", "string").put("description", "Shell command to execute"));
            required.put("command");
        }
        JSONObject schema = new JSONObject().put("type", "object").put("properties", properties)
                .put("required", required).put("additionalProperties", false);
        if ("anthropic".equals(format)) return new JSONObject().put("name", name).put("description", description).put("input_schema", schema);
        return new JSONObject().put("type", "function").put("function", new JSONObject()
                .put("name", name).put("description", description).put("parameters", schema));
    }
}
