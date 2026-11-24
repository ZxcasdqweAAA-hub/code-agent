package com.study.tui;

import com.study.agent.CancelToken;

public interface CliIo {
    void print(String text);

    void println(String text);

    String readLine(String prompt) throws CliInterruptedException, CliEofException;

    boolean confirm(String prompt, CancelToken cancel);

    void flush();
    default void printAbove(String text) { println(text); }
    default void setActiveCancel(CancelToken cancel) {}
    default void clearActiveCancel() {}
}
