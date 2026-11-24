package com.study.tool;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;

public class ReadFileTool implements Tool {
    @Override public String name() { return "ReadFile"; }
    @Override public boolean readOnly() { return true; }
    @Override public String description() {
        return "读取 UTF-8 文本并返回原始行号。offset 从 0 开始，默认 0，可大于 2000；输出行号从 1 开始。limit 表示请求行数，省略时请求至末尾，但单次最多返回 2000 行。按 next_offset 续读；落盘文件的 offset 是落盘文本本身的行偏移。";
    }
    @Override public Map<String, Object> schema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("path", ToolSupport.stringProperty("文件路径"));
        props.put("offset", FileToolArguments.integerProperty("从 0 开始的行偏移，默认 0", 0));
        props.put("limit", FileToolArguments.integerProperty("请求读取的行数，省略时请求至 EOF；单次实际最多返回 2000 行", 1));
        return FileToolArguments.schema(props, "path");
    }
    @Override public ToolExecutionResult execute(Map<String, Object> args) { return execute(ToolContext.root(), args); }
    @Override public ToolExecutionResult execute(ToolContext context, Map<String, Object> args) {
        try {
            FileToolArguments.validateKeys(args, Set.of("path", "offset", "limit"));
            Path path = context.resolvePath(FileToolArguments.requiredString(args, "path"));
            long offset = FileToolArguments.nonNegativeLong(args, "offset", 0);
            OptionalLong limit = FileToolArguments.positiveLong(args, "limit");
            BasicFileAttributes before = attributes(path);
            if (!before.isRegularFile()) throw new IOException("路径不是文件: " + path);
            StringBuilder body = new StringBuilder();
            long capacity = Math.min(limit.orElse(2000), 2000);
            long skipped = 0, returned = 0;
            boolean more;
            try (BufferedReader reader = Files.newBufferedReader(path)) {
                while (skipped < offset && reader.readLine() != null) skipped++;
                String line;
                while (returned < capacity && (line = reader.readLine()) != null) {
                    if (returned > 0) body.append('\n');
                    body.append(String.format("%6d\t", offset + returned + 1)).append(line);
                    returned++;
                }
                more = returned == capacity && reader.readLine() != null;
            }
            BasicFileAttributes after = attributes(path);
            if (before.size() != after.size() || !before.lastModifiedTime().equals(after.lastModifiedTime())
                    || !java.util.Objects.equals(before.fileKey(), after.fileKey())) {
                throw new IOException("文件在读取期间发生修改，请重新读取: " + path);
            }
            String reason = limit.isPresent() && limit.getAsLong() <= 2000 ? "requested_limit" : "max_lines";
            Map<String, Object> metadata = ToolOutput.page(name(), offset, returned, more, reason);
            metadata.put("path", path.toString());
            metadata.put("start_line", returned == 0 ? null : offset + 1);
            metadata.put("end_line", returned == 0 ? null : offset + returned);
            return ToolExecutionResult.ok(ToolOutput.format(metadata, body + ToolOutput.rangeNotice(offset, returned, more,
                    reason.equals("max_lines") ? "单次最多返回 2000 行" : "达到请求的 limit 行数")));
        } catch (Exception e) {
            return ToolExecutionResult.error("读取文件失败: " + e.getMessage());
        }
    }

    BasicFileAttributes attributes(Path path) throws IOException {
        return Files.readAttributes(path, BasicFileAttributes.class);
    }
}
