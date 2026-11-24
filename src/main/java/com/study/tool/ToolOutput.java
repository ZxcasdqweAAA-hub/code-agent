package com.study.tool;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

public final class ToolOutput {
    private static final String PREFIX = "[tool-output] ";
    private static final ObjectMapper JSON = new ObjectMapper();

    private ToolOutput() {}

    public static String format(Map<String, Object> metadata, String body) {
        try {
            return PREFIX + JSON.writeValueAsString(metadata) + "\n\n" + body;
        } catch (Exception e) {
            throw new IllegalArgumentException("无法编码工具结果元数据", e);
        }
    }

    public static Optional<Map<String, Object>> metadata(String output) {
        if (output == null || !output.startsWith(PREFIX)) return Optional.empty();
        int end = output.indexOf('\n');
        if (end < 0) return Optional.empty();
        try {
            return Optional.of(JSON.readValue(output.substring(PREFIX.length(), end).stripTrailing(), new TypeReference<LinkedHashMap<String, Object>>() {}));
        } catch (Exception ignored) {
            return Optional.empty();
        }
    }

    public static String body(String output) {
        if (metadata(output).isEmpty()) return output == null ? "" : output;
        int end = output.indexOf('\n') + 1;
        if (output.startsWith("\r\n", end)) end += 2;
        else if (output.startsWith("\n", end)) end++;
        return output.substring(end);
    }

    static Map<String, Object> page(String tool, long offset, long returned, long total,
                                    boolean complete, String limitReason) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("tool", tool);
        metadata.put("offset", offset);
        metadata.put("returned", returned);
        metadata.put("total", total);
        boolean more = offset < total && returned < total - offset;
        metadata.put("has_more", more);
        metadata.put("next_offset", more ? offset + returned : null);
        metadata.put("complete", complete);
        metadata.put("limit_reason", more ? limitReason : "none");
        return metadata;
    }

    static Map<String, Object> page(String tool, long offset, long returned, boolean more, String limitReason) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("tool", tool);
        metadata.put("offset", offset);
        metadata.put("returned", returned);
        metadata.put("has_more", more);
        metadata.put("next_offset", more ? offset + returned : null);
        metadata.put("limit_reason", more ? limitReason : "none");
        return metadata;
    }

    static String rangeNotice(long offset, long returned, boolean more, String reason) {
        if (!more) return "";
        return "\n\n说明：" + reason + "；本次返回范围 offset=" + offset + "，数量=" + returned
                + "。还有后续内容，请使用 offset=" + (offset + returned) + " 继续获取。";
    }
}
