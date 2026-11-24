package com.study.team.tools;
import com.study.team.*;
import com.study.tool.*;
import java.util.*;
public final class TaskCreateTool extends AbstractTeamTool {
    public TaskCreateTool() {}
    public TaskCreateTool(TeamManager manager) { super(manager); }
    public String name() { return "TaskCreate"; }
    public String description() { return "Create a team bound to the current primary session, or append formal tasks to its existing team. Preassign member names before using Agent."; }
    @Override public boolean teamOnly() { return false; }
    public boolean readOnly() { return false; }
    public Map<String,Object> schema() {
        var task=ToolSupport.objectSchema(Map.of("title",ToolSupport.stringProperty("Task title"),
                "description",ToolSupport.stringProperty("Formal task description"),
                "acceptanceCriteria",Map.of("type","array","minItems",1,"items",Map.of("type","string")),
                "assignee",ToolSupport.stringProperty("Optional preassigned member name")),"title","description","acceptanceCriteria");
        return ToolSupport.objectSchema(Map.of("goal",ToolSupport.stringProperty("Required only for first creation"),
                "tasks",Map.of("type","array","minItems",1,"items",task)),"tasks");
    }
    public ToolExecutionResult execute(ToolContext context,Map<String,Object> args) {
        try {
            fields(args,"goal","tasks"); var caller=caller(context);
            if(caller.subAgent()) throw new TeamFailure("ROLE_DENIED","Only a primary Lead can create tasks");
            if(!(args.get("tasks") instanceof List<?> list) || list.isEmpty()) throw new IllegalArgumentException("tasks must be a nonempty array");
            var inputs=new ArrayList<TeamRequests.TaskInput>();
            for(var item:list) {
                if(!(item instanceof Map<?,?> raw)) throw new IllegalArgumentException("Each task must be an object");
                var task=new LinkedHashMap<String,Object>();
                for(var entry:raw.entrySet()) { if(!(entry.getKey() instanceof String key)) throw new IllegalArgumentException("Invalid task property"); task.put(key,entry.getValue()); }
                fields(task,"title","description","acceptanceCriteria","assignee");
                inputs.add(new TeamRequests.TaskInput(string(task,"title",true),string(task,"description",true),
                        strings(task.get("acceptanceCriteria")),string(task,"assignee",false)));
            }
            return json(manager(context).createTasks(caller.sessionId(),caller.agentId(),string(args,"goal",false),inputs));
        } catch(Exception e) { return failure(e); }
    }
}
