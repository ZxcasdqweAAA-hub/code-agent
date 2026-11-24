package com.study.task;

public record Usage(long input, long output, long cacheWrite, long cacheRead) {
    public Usage plus(com.study.llm.Usage usage) {
        if (usage == null) {
            return this;
        }
        return new Usage(
                input + usage.inputTokens(),
                output + usage.outputTokens(),
                cacheWrite + usage.cacheWrite(),
                cacheRead + usage.cacheRead()
        );
    }
}
