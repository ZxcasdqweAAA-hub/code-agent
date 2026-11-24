package com.study.tool;

import java.io.BufferedReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;

public class GrepTool implements Tool {
    @Override public String name() { return "Grep"; }
    @Override public boolean readOnly() { return true; }
    @Override public String description() {
        return "在文件中搜索关键词或 Java 正则，返回路径、原始行号和内容。offset 默认 0，limit 默认 100，按匹配行分页，可指定更大的 limit。";
    }
    @Override public Map<String, Object> schema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("pattern", ToolSupport.stringProperty("Java Pattern 正则表达式"));
        props.put("path", ToolSupport.stringProperty("搜索起点目录，默认当前目录"));
        props.put("glob", ToolSupport.stringProperty("可选文件名 glob 过滤，如 **/*.java"));
        props.put("offset", FileToolArguments.integerProperty("从 0 开始的匹配行偏移，默认 0", 0, 0));
        props.put("limit", FileToolArguments.integerProperty("返回的匹配行数，默认 100，可指定更大值", 1, 100));
        props.put("before", FileToolArguments.integerProperty("每条匹配之前的上下文行数，默认 0", 0, 0));
        props.put("after", FileToolArguments.integerProperty("每条匹配之后的上下文行数，默认 0", 0, 0));
        return FileToolArguments.schema(props, "pattern");
    }
    @Override public ToolExecutionResult execute(Map<String, Object> args) { return execute(ToolContext.root(), args); }
    @Override public ToolExecutionResult execute(ToolContext context, Map<String, Object> args) {
        try {
            FileToolArguments.validateKeys(args, Set.of("pattern", "path", "glob", "offset", "limit", "before", "after"));
            Pattern regex = Pattern.compile(FileToolArguments.requiredString(args, "pattern"));
            Path root = context.resolvePath(FileToolArguments.optionalString(args, "path", "."));
            String glob = FileToolArguments.optionalString(args, "glob", "");
            long offset = FileToolArguments.nonNegativeLong(args, "offset", 0);
            long limit = FileToolArguments.positiveLong(args, "limit").orElse(100);
            int before = FileToolArguments.nonNegativeInt(args, "before", 0);
            int after = FileToolArguments.nonNegativeInt(args, "after", 0);
            List<StringBuilder> hits = new ArrayList<>();
            List<String> failures = new ArrayList<>();
            long skipped = 0;
            boolean more = false;
            try (var paths = Files.walk(root)) {
                var iterator = paths.filter(Files::isRegularFile)
                        .filter(p -> glob.isBlank() || GlobMatcher.matches(glob, root.relativize(p)))
                        .sorted(Comparator.comparing(Path::toString)).iterator();
                while (iterator.hasNext() && !more) {
                    Path path = iterator.next();
                    try (BufferedReader reader = Files.newBufferedReader(path)) {
                        Deque<String> previous = new ArrayDeque<>();
                        List<ContextBlock> pending = new ArrayList<>();
                        String line;
                        long lineNo = 0;
                        while ((line = reader.readLine()) != null) {
                            lineNo++;
                            String numbered = path + ":" + lineNo + ":" + line;
                            for (var it = pending.iterator(); it.hasNext();) {
                                ContextBlock block = it.next();
                                block.text.append('\n').append(numbered);
                                if (--block.remaining == 0) it.remove();
                            }
                            if (!more && regex.matcher(line).find()) {
                                if (skipped < offset) skipped++;
                                else if (hits.size() >= limit) more = true;
                                else {
                                    StringBuilder block = new StringBuilder();
                                    for (String prior : previous) block.append(prior).append('\n');
                                    block.append(numbered);
                                    hits.add(block);
                                    if (after > 0) pending.add(new ContextBlock(block, after));
                                }
                            }
                            if (more && pending.isEmpty()) break;
                            if (before > 0) {
                                previous.addLast(numbered);
                                if (previous.size() > before) previous.removeFirst();
                            }
                        }
                    } catch (Exception e) {
                        failures.add(path + ": " + e.getMessage());
                    }
                }
            }
            String reason = args.containsKey("limit") ? "requested_limit" : "default_limit";
            Map<String, Object> metadata = ToolOutput.page(name(), offset, hits.size(), more, reason);
            metadata.put("complete", failures.isEmpty());
            String body = hits.isEmpty() ? "无命中" : hits.stream().map(StringBuilder::toString).collect(java.util.stream.Collectors.joining("\n"));
            body += ToolOutput.rangeNotice(offset, hits.size(), more,
                    args.containsKey("limit") ? "达到指定 limit=" + limit : "采用默认 limit=100");
            if (!failures.isEmpty()) body += "\n\n说明：部分文件读取失败，搜索存在遗漏：\n" + String.join("\n", failures);
            return ToolExecutionResult.ok(ToolOutput.format(metadata, body));
        } catch (Exception e) {
            return ToolExecutionResult.error("搜索失败: " + e.getMessage());
        }
    }

    private static final class ContextBlock {
        private final StringBuilder text;
        private int remaining;
        private ContextBlock(StringBuilder text, int remaining) {
            this.text = text;
            this.remaining = remaining;
        }
    }
}
