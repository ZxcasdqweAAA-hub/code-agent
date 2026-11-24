package com.study.conversation;

public record ConversationTruncation(String operationId, int fromSize, int toSize) {
    public ConversationTruncation {
        if (operationId == null || operationId.isBlank()) {
            throw new IllegalArgumentException("operationId 不能为空");
        }
        if (toSize < 0 || fromSize < toSize) {
            throw new IllegalArgumentException("无效的会话截断范围");
        }
    }
}
