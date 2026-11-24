package com.study.tui;

public final class CliInterruptedException extends RuntimeException {
    public CliInterruptedException() {
        super("输入已中断");
    }
}
