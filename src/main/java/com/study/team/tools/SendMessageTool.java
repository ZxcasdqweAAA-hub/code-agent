package com.study.team.tools;
import com.study.team.*;
import com.study.tool.*;
import java.util.*;
public final class SendMessageTool extends AbstractTeamTool {
    public SendMessageTool() {}
    public SendMessageTool(TeamManager manager) { super(manager); }
    public String name() { return "SendMessage"; }
    public String description() { return "Durably queue a message to a member of the current team. Returns QUEUED, not a reply. waitForMessage pauses after all current tool results are saved; any new message resumes."; }
    public boolean readOnly() { return false; }
    public Map<String,Object> schema() {
        return ToolSupport.objectSchema(Map.of("to",ToolSupport.stringProperty("Member name, member ID or lead"),
                "message",ToolSupport.stringProperty("Message body"),"taskId",ToolSupport.stringProperty("Optional current-team task reference"),
                "waitForMessage",Map.of("type","boolean","default",false)),"to","message");
    }
    public ToolExecutionResult execute(ToolContext context,Map<String,Object> args) {
        try {
            fields(args,"to","message","taskId","waitForMessage");
            if(args.containsKey("waitForMessage") && !(args.get("waitForMessage") instanceof Boolean))
                throw new IllegalArgumentException("waitForMessage must be boolean");
            boolean wait=Boolean.TRUE.equals(args.get("waitForMessage"));
            caller(context);
            if(wait && (context.runControl().isEmpty() || context.toolCallId().isBlank()))
                throw new TeamFailure("CONFLICT","This execution has no team wait controller");
            var message=manager(context).send(caller(context),string(args,"to",true),string(args,"message",true),string(args,"taskId",false));
            if(wait) context.runControl().orElseThrow().requestWait(context.toolCallId());
            return json(Map.of("messageId",message.id(),"deliveryStatus","QUEUED","waitRequested",wait));
        } catch(Exception e) { return failure(e); }
    }
}
