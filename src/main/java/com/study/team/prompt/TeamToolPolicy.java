package com.study.team.prompt;
import com.study.team.*;
import com.study.tool.Tool;
import java.util.Set;
public final class TeamToolPolicy {
    public static final Set<String> TEAM_TOOLS=Set.of("TaskCreate","Agent","SendMessage","TaskUpdate");
    private static final Set<String> RETIRED=Set.of("TeamCreate","TeamDelete");
    private TeamToolPolicy() {}
    public static boolean permits(TeamBinding binding,MemberState member,Tool tool,boolean subAgent) {
        String name=tool.name();
        if(RETIRED.contains(name)) return false;
        if(binding==null) return !tool.teamOnly() && !(subAgent && TEAM_TOOLS.contains(name));
        if(binding.role()==TeamRole.LEAD) return true;
        if(TEAM_TOOLS.contains(name) && !name.equals("SendMessage")) return false;
        return tool.isSystem() || member!=null && member.allowedTools().stream().anyMatch(n -> n.equalsIgnoreCase(name));
    }
}
