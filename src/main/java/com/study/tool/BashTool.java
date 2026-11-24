package com.study.tool;

import com.study.agent.CancelToken;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public class BashTool implements Tool {
    private static final Duration TIMEOUT = Duration.ofSeconds(120);
    private final Duration timeout;

    public BashTool() { this(TIMEOUT); }
    BashTool(Duration timeout) {
        if (timeout.isNegative() || timeout.isZero()) throw new IllegalArgumentException("timeout 必须为正数");
        this.timeout = timeout;
    }
    @Override public String name() { return "Bash"; }
    @Override public boolean readOnly() { return false; }
    @Override public String description() {
        return "在当前工作目录同步执行命令，最长 120 秒，返回完整输出和退出码。Windows 默认生成 CMD 语法命令（变量 %NAME%，组合命令 & 或 &&），实际通过 cmd.exe 执行，不要直接使用 PowerShell/Bash 语法。需要 PowerShell 时显式调用 powershell 或 pwsh，中文输出设置 [Console]::OutputEncoding 为 UTF-8。其他子程序也应输出 UTF-8。非 Windows 使用 sh -c。读文件、找文件、搜内容优先用 ReadFile、Glob、Grep。";
    }
    @Override public Map<String, Object> schema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("command", ToolSupport.stringProperty("要执行的命令；Windows 默认使用 CMD 语法，需要 PowerShell 时显式调用"));
        return ToolSupport.objectSchema(props, "command");
    }
    @Override public ToolExecutionResult execute(Map<String, Object> args) { return execute(ToolContext.root(), args); }
    @Override public ToolExecutionResult execute(ToolContext context, Map<String, Object> args) {
        return execute(context, args, new CancelToken());
    }

    public ToolExecutionResult execute(ToolContext context, Map<String, Object> args, CancelToken cancel) {
        Process process = null;
        Thread reader = null;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        AtomicReference<IOException> readFailure = new AtomicReference<>();
        Set<ProcessHandle> descendants = new LinkedHashSet<>();
        boolean interrupted = false;
        String failure = null;
        String cleanupFailure = "";
        Integer exitCode = null;
        boolean windows = System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("windows");
        try {
            String command = ToolSupport.requireString(args, "command");
            if (cancel.isCancelled()) return ToolExecutionResult.error("命令已取消，未启动");
            ProcessBuilder builder = windows
                    ? new ProcessBuilder("cmd.exe", "/D", "/C", "chcp 65001 >nul & cmd.exe /D /S /C \"" + command + "\"")
                    : new ProcessBuilder("sh", "-c", command);
            builder.directory(context.resolvePath("").toFile());
            builder.redirectErrorStream(true);
            long deadline = System.nanoTime() + timeout.toNanos();
            process = start(builder);
            Process running = process;
            reader = Thread.ofVirtual().name("bash-output").start(() -> {
                try (var in = running.getInputStream()) {
                    byte[] buffer = new byte[8192];
                    int count;
                    while ((count = in.read(buffer)) != -1) {
                        synchronized (output) { output.write(buffer, 0, count); }
                    }
                } catch (IOException e) { readFailure.set(e); }
            });
            process.getOutputStream().close();
            while (true) {
                process.descendants().forEach(descendants::add);
                if (cancel.isCancelled()) { failure = "命令已取消"; break; }
                if (readFailure.get() != null) { failure = "输出读取失败: " + readFailure.get().getMessage(); break; }
                if (!process.isAlive() && !reader.isAlive()) {
                    exitCode = process.exitValue();
                    break;
                }
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) { failure = "命令超时（上限 " + timeout.toMillis() + " 毫秒）"; break; }
                if (process.isAlive()) process.waitFor(Math.min(25, Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining))), TimeUnit.MILLISECONDS);
                else reader.join(Math.min(25, Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining))));
            }
        } catch (InterruptedException e) {
            interrupted = true;
            failure = "命令已中断";
        } catch (Exception e) {
            failure = (process == null ? "启动命令失败: " : "执行命令失败: ") + e.getMessage();
        } finally {
            // Cleanup must still run after interruption, and must not hide a cancellation result.
            interrupted |= Thread.interrupted();
            if (process != null) {
                if (failure != null) cleanupFailure = terminate(process, descendants, windows);
                if (reader != null) {
                    try { reader.join(2000); }
                    catch (InterruptedException e) { interrupted = true; }
                    if (reader.isAlive()) {
                        reader.interrupt();
                        cleanupFailure += " 输出读取线程未在清理期限内结束。";
                    }
                }
                if (reader == null || !reader.isAlive()) {
                    try { process.getInputStream().close(); process.getErrorStream().close(); process.getOutputStream().close(); }
                    catch (IOException e) { cleanupFailure += " 关闭进程流失败: " + e.getMessage(); }
                }
            }
            interrupted |= Thread.interrupted();
            if (interrupted) Thread.currentThread().interrupt();
        }
        if (failure == null && readFailure.get() != null) failure = "输出读取失败: " + readFailure.get().getMessage();
        if (!cleanupFailure.isBlank()) failure = (failure == null ? "命令清理失败" : failure) + "；" + cleanupFailure.strip();
        String text;
        synchronized (output) { text = output.toString(StandardCharsets.UTF_8); }
        String result = "exit_code: " + (exitCode == null ? "unknown" : exitCode) + "\n"
                + (failure == null ? "" : "reason: " + failure + "\n") + "output:\n" + text;
        return new ToolExecutionResult(result, failure != null || exitCode == null || exitCode != 0);
    }

    Process start(ProcessBuilder builder) throws IOException { return builder.start(); }

    private String terminate(Process process, Set<ProcessHandle> descendants, boolean windows) {
        StringBuilder errors = new StringBuilder();
        try {
            process.descendants().forEach(descendants::add);
            if (windows && process.isAlive()) {
                Process killer = new ProcessBuilder("taskkill.exe", "/PID", Long.toString(process.pid()), "/T", "/F")
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
                if (!killer.waitFor(2, TimeUnit.SECONDS)) {
                    killer.destroyForcibly();
                    errors.append("taskkill 超时；");
                }
            }
        } catch (Exception e) { errors.append("进程树清理失败: ").append(e.getMessage()).append('；'); }
        List<ProcessHandle> handles = new ArrayList<>(descendants);
        Collections.reverse(handles);
        handles.add(process.toHandle());
        for (ProcessHandle handle : handles) {
            try { if (handle.isAlive()) handle.destroyForcibly(); }
            catch (Exception e) { errors.append("终止 PID ").append(handle.pid()).append(" 失败: ").append(e.getMessage()).append('；'); }
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        try {
            while (handles.stream().anyMatch(ProcessHandle::isAlive) && System.nanoTime() < deadline) Thread.sleep(10);
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        for (ProcessHandle handle : handles) if (handle.isAlive()) errors.append("PID ").append(handle.pid()).append(" 仍存活；");
        return errors.toString();
    }
}
