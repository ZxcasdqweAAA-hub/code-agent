package com.study.session;

import com.study.conversation.Message;

public record BackgroundDelivery(String agentId, String terminalId, Message report) {
    public BackgroundDelivery {
        if (agentId == null || agentId.isBlank() || terminalId == null || terminalId.isBlank()
                || report == null || !"user".equals(report.role())) {
            throw new IllegalArgumentException("无效的后台报告");
        }
    }

    public String key() { return agentId + ":" + terminalId; }
}
