package com.study.tui;

import com.study.agent.CancelToken;

import java.util.ArrayDeque;
import java.util.Deque;

final class FakeCliIo implements CliIo {
    private final StringBuilder transcript = new StringBuilder();
    private final Deque<Object> inputs = new ArrayDeque<>();

    FakeCliIo input(String value) {
        inputs.addLast(value);
        return this;
    }

    FakeCliIo interrupt() {
        inputs.addLast(new CliInterruptedException());
        return this;
    }

    FakeCliIo eof() {
        inputs.addLast(new CliEofException());
        return this;
    }

    String transcript() {
        return transcript.toString();
    }

    @Override
    public void print(String text) {
        transcript.append(text == null ? "" : text);
    }

    @Override
    public void println(String text) {
        transcript.append(text == null ? "" : text).append(System.lineSeparator());
    }

    @Override
    public String readLine(String prompt) throws CliInterruptedException, CliEofException {
        transcript.append(prompt == null ? "" : prompt);
        Object next = inputs.isEmpty() ? new CliEofException() : inputs.removeFirst();
        if (next instanceof CliInterruptedException interrupted) {
            throw interrupted;
        }
        if (next instanceof CliEofException eof) {
            throw eof;
        }
        transcript.append(next).append(System.lineSeparator());
        return String.valueOf(next);
    }

    @Override
    public boolean confirm(String prompt, CancelToken cancel) {
        while (cancel == null || !cancel.isCancelled()) {
            try {
                String value = readLine(prompt).strip().toLowerCase();
                if (value.equals("y") || value.equals("yes")) {
                    return true;
                }
                if (value.equals("n") || value.equals("no")) {
                    return false;
                }
                println("请输入 y 或 n。");
            } catch (CliInterruptedException | CliEofException e) {
                if (cancel != null) {
                    cancel.cancel();
                }
                return false;
            }
        }
        return false;
    }

    @Override
    public void flush() {
    }
}
