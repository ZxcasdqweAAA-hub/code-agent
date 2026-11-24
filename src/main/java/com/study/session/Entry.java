package com.study.session;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.study.llm.ToolCall;
import com.study.llm.ToolResult;

import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record Entry(
        String type,
        String role,
        String content,
        @JsonProperty("tool_calls") List<ToolCall> toolCalls,
        @JsonProperty("tool_results") List<ToolResult> toolResults,
        long ts,
        String model,
        @JsonProperty("snapshot_id") String snapshotId,
        @JsonProperty("operation_id") String operationId,
        @JsonProperty("from_size") Integer fromSize,
        @JsonProperty("to_size") Integer toSize,
        @JsonProperty("task_state") com.study.task.BackgroundAgentState taskState,
        BackgroundDelivery delivery,
        @JsonProperty("team_delivery") TeamDelivery teamDelivery,
        @JsonProperty("reasoning_content") String reasoningContent) {

    public Entry(String type, String role, String content, List<ToolCall> toolCalls,
                 List<ToolResult> toolResults, long ts, String model, String snapshotId,
                 String operationId, Integer fromSize, Integer toSize,
                 com.study.task.BackgroundAgentState taskState, BackgroundDelivery delivery,
                 TeamDelivery teamDelivery) {
        this(type, role, content, toolCalls, toolResults, ts, model, snapshotId,
                operationId, fromSize, toSize, taskState, delivery, teamDelivery, null);
    }

    public Entry(String type, String role, String content, List<ToolCall> toolCalls,
                 List<ToolResult> toolResults, long ts, String model, String snapshotId,
                 String operationId, Integer fromSize, Integer toSize,
                 com.study.task.BackgroundAgentState taskState, BackgroundDelivery delivery) {
        this(type, role, content, toolCalls, toolResults, ts, model, snapshotId,
                operationId, fromSize, toSize, taskState, delivery, null);
    }

    public Entry(String type, String role, String content, List<ToolCall> toolCalls,
                 List<ToolResult> toolResults, long ts, String model, String snapshotId,
                 String operationId, Integer fromSize, Integer toSize) {
        this(type, role, content, toolCalls, toolResults, ts, model, snapshotId,
                operationId, fromSize, toSize, null, null);
    }

    public Entry(String type, String role, String content, List<ToolCall> toolCalls,
                 List<ToolResult> toolResults, long ts, String model, String snapshotId) {
        this(type, role, content, toolCalls, toolResults, ts, model, snapshotId,
                null, null, null);
    }

    public Entry(String type, String role, String content, List<ToolCall> toolCalls,
                 List<ToolResult> toolResults, long ts, String model) {
        this(type, role, content, toolCalls, toolResults, ts, model, null);
    }
}
