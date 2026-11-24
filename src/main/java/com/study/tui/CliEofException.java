package com.study.tui;

public final class CliEofException extends RuntimeException {
    public CliEofException() {
        super("输入已结束");
    }
}
