package com.study.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import java.nio.file.*;
import java.util.*;
import java.io.*;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import com.study.agent.CancelToken;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs(OS.WINDOWS)
class BashToolTest {
    @TempDir Path temp;

    @Test void realExitCodesLargeOutputAndFastCompletion() {
        var tool = new BashTool();
        var failed = tool.execute(Map.of("command", "echo failure & exit /b 7"));
        assertTrue(failed.error(), failed.content());
        assertTrue(failed.content().contains("exit_code: 7"));
        long started = System.nanoTime();
        var fast = tool.execute(Map.of("command", "echo quick"));
        assertFalse(fast.error(), fast.content());
        assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(10));
        var large = tool.execute(Map.of("command", ps("[Console]::Write(('x' * 90000) + 'TAIL_MARKER')")));
        assertFalse(large.error(), large.content());
        assertEquals("x".repeat(90000) + "TAIL_MARKER", large.content().substring(large.content().indexOf("output:\n") + 8));
    }

    @Test void startAndReadFailuresAreReportedWithPartialOutput() {
        var cannotStart = new BashTool() {
            @Override Process start(ProcessBuilder b) throws IOException { throw new IOException("start-test"); }
        };
        var start = cannotStart.execute(Map.of("command", "echo ignored"));
        assertTrue(start.error());
        assertTrue(start.content().contains("启动命令失败: start-test"));
        var cannotRead = new BashTool() {
            @Override Process start(ProcessBuilder b) throws IOException {
                Process delegate = b.start();
                return new Process() {
                    final InputStream broken = new InputStream() {
                        int calls;
                        @Override public int read() throws IOException { throw new IOException("read-test"); }
                        @Override public int read(byte[] bytes, int off, int len) throws IOException {
                            if (calls++ == 0) { bytes[off] = 'P'; return 1; }
                            throw new IOException("read-test");
                        }
                    };
                    @Override public InputStream getInputStream() { return broken; }
                    @Override public InputStream getErrorStream() { return delegate.getErrorStream(); }
                    @Override public OutputStream getOutputStream() { return delegate.getOutputStream(); }
                    @Override public int waitFor() throws InterruptedException { return delegate.waitFor(); }
                    @Override public int exitValue() { return delegate.exitValue(); }
                    @Override public void destroy() { delegate.destroy(); }
                    @Override public ProcessHandle toHandle() { return delegate.toHandle(); }
                    @Override public long pid() { return delegate.pid(); }
                };
            }
        };
        var read = cannotRead.execute(Map.of("command", "ping -n 30 127.0.0.1 >nul"));
        assertTrue(read.error(), read.content());
        assertTrue(read.content().contains("输出读取失败: read-test"), read.content());
        assertTrue(read.content().endsWith("output:\nP"), read.content());
    }

    private static String ps(String script) { return "powershell -NoProfile -Command \"" + script + "\""; }

    private String waitingTree(Path marker) {
        return ps("$p = Start-Process powershell -WindowStyle Hidden -ArgumentList '-NoProfile','-Command','Start-Sleep 150' -PassThru; "
                + "[Console]::WriteLine('READY_OUTPUT'); [Console]::Out.Flush(); "
                + "[IO.File]::WriteAllText('" + marker.toString().replace("'", "''") + "', ($PID.ToString() + ',' + $p.Id)); Start-Sleep 150");
    }

    private void awaitMarker(Path marker, Thread worker) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        while ((!Files.exists(marker) || Files.size(marker) == 0) && worker.isAlive() && System.nanoTime() < deadline) Thread.sleep(10);
        assertTrue(Files.exists(marker), "command did not start");
    }

    private void assertTreeStopped(Path marker) throws Exception {
        assertTrue(Files.exists(marker));
        for (String pid : Files.readString(marker).split(",")) {
            long value = Long.parseLong(pid.strip());
            assertFalse(ProcessHandle.of(value).map(ProcessHandle::isAlive).orElse(false), "PID still alive: " + value);
        }
    }

    @Test void timeoutRetainsOutputAndKillsChildTree() throws Exception {
        Path marker = temp.resolve("timeout-pids.txt");
        var result = new BashTool(Duration.ofSeconds(3)).execute(Map.of("command", waitingTree(marker)));
        assertTrue(result.error(), result.content());
        assertTrue(result.content().contains("命令超时"), result.content());
        assertTrue(result.content().contains("READY_OUTPUT"), result.content());
        assertTreeStopped(marker);
    }

    @Test void cancellationAndInterruptionRetainOutputAndKillChildTree() throws Exception {
        for (boolean interrupt : List.of(false, true)) {
            Path marker = temp.resolve("cancel-" + interrupt + ".txt");
            var cancel = new CancelToken();
            var result = new AtomicReference<ToolExecutionResult>();
            var interrupted = new AtomicBoolean();
            Thread worker = Thread.ofVirtual().start(() -> {
                result.set(new BashTool().execute(ToolContext.withCwd(temp), Map.of("command", waitingTree(marker)), cancel));
                interrupted.set(Thread.currentThread().isInterrupted());
            });
            try {
                awaitMarker(marker, worker);
                if (interrupt) worker.interrupt(); else cancel.cancel();
                worker.join(10000);
                assertFalse(worker.isAlive());
                assertNotNull(result.get());
                assertTrue(result.get().error(), result.get().content());
                assertTrue(result.get().content().contains(interrupt ? "命令已中断" : "命令已取消"), result.get().content());
                assertTrue(result.get().content().contains("READY_OUTPUT"), result.get().content());
                assertEquals(interrupt, interrupted.get());
                assertTreeStopped(marker);
            } finally {
                cancel.cancel(); worker.join(10000);
            }
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "bash.realTimeout", matches = "true")
    void productionDefaultTimesOutAt120SecondsAndKillsTree() throws Exception {
        Path marker = temp.resolve("real-timeout-pids.txt");
        long started = System.nanoTime();
        var result = new BashTool().execute(Map.of("command", waitingTree(marker)));
        long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        System.out.println("REAL_TIMEOUT elapsed_ms=" + millis + " result=" + result.content());
        assertTrue(millis >= 119000 && millis < 135000, "elapsed=" + millis);
        assertTrue(result.content().contains("120000 毫秒"), result.content());
        assertTrue(result.content().contains("READY_OUTPUT"), result.content());
        assertTrue(result.error());
        assertTreeStopped(marker);
    }

    @Test void cmdSyntaxUnicodePathsQuotesPipesAndExplicitPowerShell() throws Exception {
        Path cwd = Files.createDirectory(temp.resolve("中文 空格"));
        Files.writeString(cwd.resolve("文件 名.txt"), "中文内容\n");
        var tool = new BashTool();
        var result = tool.execute(ToolContext.withCwd(cwd), Map.of("command", "type \"文件 名.txt\" & echo %CD% & echo pipe | findstr pipe"));
        assertFalse(result.error(), result.content());
        assertTrue(result.content().contains("中文内容"), result.content());
        assertTrue(result.content().contains(cwd.toString()), result.content());
        assertTrue(result.content().contains("pipe"));
        assertFalse(result.content().contains("65001"));
        Path script = Files.writeString(cwd.resolve("脚本 名.cmd"), "@echo off\r\necho %~1\r\necho 中文脚本\r\n");
        var quoted = tool.execute(ToolContext.withCwd(cwd), Map.of("command", "\"" + script + "\" \"arg value\" && echo chain"));
        assertFalse(quoted.error(), quoted.content());
        assertTrue(quoted.content().contains("arg value"), quoted.content());
        assertTrue(quoted.content().contains("中文脚本"), quoted.content());
        assertTrue(quoted.content().contains("chain"), quoted.content());
        var ps = tool.execute(Map.of("command", "powershell -NoProfile -Command \"[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new(); Write-Output '中文输出'\""));
        assertFalse(ps.error(), ps.content());
        assertTrue(ps.content().contains("中文输出"), ps.content());
        assertTrue(tool.description().contains("Windows 默认生成 CMD 语法"));
        assertTrue(tool.schema().toString().contains("CMD 语法"));
    }
}
