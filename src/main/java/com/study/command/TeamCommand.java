package com.study.command;

import java.util.Arrays;

public final class TeamCommand {
    private TeamCommand() {
    }

    public static Handler handle() {
        return (cancelled, ui, args) -> {
            TeamAccessor accessor = ui.teamAccessor();
            if (accessor == null) {
                ui.error("Team 功能未启用");
                return;
            }
            String[] parts = args == null || args.isBlank()
                    ? new String[0]
                    : Arrays.stream(args.strip().split("\\s+")).filter(s -> !s.isBlank()).toArray(String[]::new);
            if (parts.length == 0 || "help".equalsIgnoreCase(parts[0])) {
                ui.println("""
                        /team list
                        /team info <name>
                        /team stop <name>
                        /team delete <name> [--force]
                        """.stripTrailing());
                return;
            }
            switch (parts[0].toLowerCase()) {
                case "list" -> {
                    var list = accessor.list();
                    if (list.isEmpty()) {
                        ui.println("暂无 Team");
                        return;
                    }
                    StringBuilder out = new StringBuilder();
                    for (TeamAccessor.TeamSummary item : list) {
                        if (!out.isEmpty()) {
                            out.append(System.lineSeparator());
                        }
                        out.append(item.name()).append("  ")
                                .append(item.backend()).append("  ")
                                .append(item.members()).append(" 成员  ")
                                .append(item.active()).append("/").append(item.members()).append(" 活跃");
                    }
                    ui.println(out.toString());
                }
                case "info" -> {
                    require(parts, 2, "用法: /team info <name>");
                    ui.println(accessor.info(parts[1]));
                }
                case "delete" -> {
                    require(parts, 2, "用法: /team delete <name> [--force]");
                    accessor.delete(parts[1], has(parts, "--force"));
                    ui.println("Team 已归档，会话及成果保留: " + parts[1]);
                }
                case "stop" -> {
                    require(parts, 2, "用法: /team stop <name>");
                    accessor.stop(parts[1]);
                    ui.println("Team 已请求停止，保留会话和成果: " + parts[1]);
                }
                default -> ui.error("未知 team 子命令: " + parts[0]);
            }
        };
    }

    private static void require(String[] parts, int count, String message) {
        if (parts.length < count) {
            throw new IllegalArgumentException(message);
        }
    }

    private static boolean has(String[] parts, String flag) {
        return Arrays.stream(parts).anyMatch(flag::equalsIgnoreCase);
    }
}
