package com.study.tool;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

public class GlobTool implements Tool {
    @Override
    public String name() {
        return "Glob";
    }

    @Override
    public String description() {
        return "按文件名或 glob 模式查找文件路径。需要找某类文件、查文件是否存在、列出目录文件时使用。";
    }

    @Override
    public Map<String, Object> schema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("pattern", ToolSupport.stringProperty("glob 模式，如 **/*.java"));
        props.put("path", ToolSupport.stringProperty("搜索起点目录，默认当前目录"));
        props.put("offset", FileToolArguments.integerProperty("从 0 开始的匹配文件偏移，默认 0", 0, 0));
        props.put("limit", FileToolArguments.integerProperty("返回文件数，默认 100，可指定更大值", 1, 100));
        return FileToolArguments.schema(props, "pattern");
    }

    @Override
    public boolean readOnly() {
        return true;
    }

    @Override
    public ToolExecutionResult execute(Map<String, Object> args) {
        return execute(ToolContext.root(), args);
    }

    @Override
    public ToolExecutionResult execute(ToolContext context, Map<String, Object> args) {
        try {
            FileToolArguments.validateKeys(args, Set.of("pattern", "path", "offset", "limit"));
            String pattern = FileToolArguments.requiredString(args, "pattern");
            Path root = context.resolvePath(FileToolArguments.optionalString(args, "path", "."));
            long offset = FileToolArguments.nonNegativeLong(args, "offset", 0);
            long limit = FileToolArguments.positiveLong(args, "limit").orElse(100);
            var matches = new java.util.ArrayList<String>();
            boolean more;
            try (var paths = Files.walk(root)) {
                var iterator = paths
                    .filter(Files::isRegularFile)
                    .filter(path -> GlobMatcher.matches(pattern, root.relativize(path)))
                    .sorted(Comparator.comparing(Path::toString))
                    .skip(offset).iterator();
                while (matches.size() < limit && iterator.hasNext()) matches.add(iterator.next().toString());
                more = iterator.hasNext();
            }
            String reason = args.containsKey("limit") ? "requested_limit" : "default_limit";
            String body = matches.isEmpty() ? "无匹配" : String.join("\n", matches);
            return ToolExecutionResult.ok(ToolOutput.format(ToolOutput.page(name(), offset, matches.size(), more, reason),
                    body + ToolOutput.rangeNotice(offset, matches.size(), more,
                            args.containsKey("limit") ? "达到指定 limit=" + limit : "采用默认 limit=100")));
        } catch (Exception e) {
            return ToolExecutionResult.error("查找文件失败: " + e.getMessage());
        }
    }
}
