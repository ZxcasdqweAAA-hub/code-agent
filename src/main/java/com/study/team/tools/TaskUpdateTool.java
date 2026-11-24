package com.study.team.tools;
import com.study.team.*;
import com.study.team.tasks.ReviewStatus;
import com.study.tool.*;
import java.util.*;
public final class TaskUpdateTool extends AbstractTeamTool {
    public TaskUpdateTool() {}
    public TaskUpdateTool(TeamManager manager) { super(manager); }
    public String name() { return "TaskUpdate"; }
    public String description() { return "Lead only: assign or retry a formal task, review a completed attempt using evidence, or explicitly finish the team after all tasks and integration checks pass."; }
    public boolean readOnly() { return false; }
    public Map<String,Object> schema() {
        var props=new LinkedHashMap<String,Object>();
        props.put("action",Map.of("type","string","enum",List.of("assign","review","finish_team")));
        for(String field:List.of("taskId","assignee","instruction","feedback","report")) props.put(field,ToolSupport.stringProperty(field));
        props.put("attempt",Map.of("type","integer","minimum",1));
        props.put("reviewStatus",Map.of("type","string","enum",List.of("PASSED","FAILED")));
        props.put("evidence",Map.of("type","array","minItems",1,"items",Map.of("type","string")));
        var schema=ToolSupport.objectSchema(props,"action");
        schema.put("oneOf",List.of(branch("assign",List.of("taskId","attempt","assignee")),
                branch("review",List.of("taskId","attempt","reviewStatus","feedback","evidence")),
                branch("finish_team",List.of("report","evidence"))));
        return schema;
    }
    private Map<String,Object> branch(String action,List<String> required) { return Map.of("properties",Map.of("action",Map.of("const",action)),"required",required); }
    public ToolExecutionResult execute(ToolContext context,Map<String,Object> args) {
        try {
            var manager=manager(context); var caller=caller(context);
            return switch(string(args,"action",true)) {
                case "assign" -> {
                    fields(args,"action","taskId","attempt","assignee","instruction");
                    yield json(manager.assign(caller,string(args,"taskId",true),attempt(args),string(args,"assignee",true),string(args,"instruction",false)));
                }
                case "review" -> {
                    fields(args,"action","taskId","attempt","reviewStatus","feedback","evidence");
                    yield json(manager.review(caller,string(args,"taskId",true),attempt(args),ReviewStatus.valueOf(string(args,"reviewStatus",true)),
                            string(args,"feedback",true),strings(args.get("evidence"))));
                }
                case "finish_team" -> {
                    fields(args,"action","report","evidence");
                    yield json(manager.finish(caller,string(args,"report",true),strings(args.get("evidence"))));
                }
                default -> throw new IllegalArgumentException("Unknown TaskUpdate action");
            };
        } catch(Exception e) { return failure(e); }
    }
}
