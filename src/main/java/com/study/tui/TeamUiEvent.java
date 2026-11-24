package com.study.tui;
import java.util.concurrent.CompletableFuture;
public sealed interface TeamUiEvent {
    record UserLine(String text) implements TeamUiEvent {}
    record TeamWake(String sessionId,String teamId,String agentId) implements TeamUiEvent {}
    record RunFinished(long runId,Throwable error) implements TeamUiEvent {}
    record ApprovalRequested(String prompt,CompletableFuture<String> answer) implements TeamUiEvent {}
    record Quit() implements TeamUiEvent {}
}
