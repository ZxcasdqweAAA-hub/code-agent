package com.study.tui;

import com.study.agent.CancelToken;
import org.jline.reader.Candidate;
import org.jline.reader.EndOfFileException;
import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.reader.UserInterruptException;
import org.jline.terminal.Terminal;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

public final class JLineCliIo implements CliIo, AutoCloseable {
    public static final String PROMPT = "❯ ";

    private final Terminal terminal;
    private final LineReader reader;
    private final AtomicReference<CancelToken> activeCancel = new AtomicReference<>();
    private Terminal.SignalHandler previousInterruptHandler;
    private final Object outputLock = new Object();
    private final StringBuilder pendingLine = new StringBuilder();
    private final java.util.concurrent.atomic.AtomicBoolean reading = new java.util.concurrent.atomic.AtomicBoolean();

    public JLineCliIo(Terminal terminal, Supplier<List<String>> commandNames) {
        this.terminal = terminal;
        Supplier<List<String>> safeNames = commandNames == null ? List::of : commandNames;
        this.reader = LineReaderBuilder.builder()
                .terminal(terminal)
                .completer((lineReader, parsedLine, candidates) -> {
                    String word = parsedLine.word().toLowerCase(Locale.ROOT);
                    if (!word.startsWith("/")) {
                        return;
                    }
                    for (String name : safeNames.get()) {
                        String value = name.startsWith("/") ? name : "/" + name;
                        candidates.add(new Candidate(value));
                    }
                })
                .build();
    }

    public String readCommand() {
        return readLine(PROMPT);
    }

    public synchronized void setActiveCancel(CancelToken token) {
        activeCancel.set(token);
        if (previousInterruptHandler == null) {
            previousInterruptHandler = terminal.handle(Terminal.Signal.INT, signal -> {
                CancelToken current = activeCancel.get();
                if (current != null) {
                    current.cancel();
                }
            });
        }
    }

    public synchronized void clearActiveCancel() {
        activeCancel.set(null);
        if (previousInterruptHandler != null) {
            terminal.handle(Terminal.Signal.INT, previousInterruptHandler);
            previousInterruptHandler = null;
        }
    }

    @Override
    public void print(String text) {
        synchronized (outputLock) {
            if (reading.get()) pendingLine.append(text == null ? "" : text);
            else terminal.writer().print(text == null ? "" : text);
        }
    }

    @Override
    public void println(String text) {
        synchronized (outputLock) {
            String line = pendingLine + (text == null ? "" : text);
            pendingLine.setLength(0);
            if (reading.get()) reader.printAbove(line);
            else { terminal.writer().println(line); terminal.writer().flush(); }
        }
    }

    @Override public void printAbove(String text) { println(text); }

    @Override
    public String readLine(String prompt) throws CliInterruptedException, CliEofException {
        if (!reading.compareAndSet(false, true)) throw new CliInterruptedException();
        try {
            return reader.readLine(prompt == null ? "" : prompt);
        } catch (UserInterruptException e) {
            throw new CliInterruptedException();
        } catch (EndOfFileException e) {
            throw new CliEofException();
        } catch (IllegalStateException e) {
            // JLine cannot recover if a read is attempted while its terminal
            // state is being used by another prompt. Treat that as a cancelled
            // input operation so callers can finish the turn cleanly.
            throw new CliInterruptedException();
        } finally {
            synchronized (outputLock) {
                reading.set(false);
                if (!pendingLine.isEmpty()) { terminal.writer().print(pendingLine); terminal.writer().flush(); pendingLine.setLength(0); }
            }
        }
    }

    @Override
    public boolean confirm(String prompt, CancelToken cancel) {
        while (cancel == null || !cancel.isCancelled()) {
            try {
                String answer = readLine(prompt).strip().toLowerCase(Locale.ROOT);
                if ("y".equals(answer) || "yes".equals(answer)) {
                    return true;
                }
                if ("n".equals(answer) || "no".equals(answer)) {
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
        terminal.writer().flush();
    }

    @Override
    public void close() {
        clearActiveCancel();
        try {
            terminal.close();
        } catch (Exception ignored) {
        }
    }
}
