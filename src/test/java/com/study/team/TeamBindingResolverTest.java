package com.study.team;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
class TeamBindingResolverTest {
    @TempDir Path project;
    @Test void rebuildsIndexAndDetachesBindingAfterCompletion() throws Exception {
        try (var repository = new TeamRepository(project)) { repository.create(TeamRepositoryTest.initial(project)); }
        Files.delete(project.resolve(".code-agent/teams/bindings.json"));
        try (var repository = new TeamRepository(project)) {
            var resolver = new TeamBindingResolver(repository);
            assertEquals("agent_lead", resolver.forSession("session_a").orElseThrow().agentId());
            assertTrue(resolver.forSession("another_session").isEmpty());
            assertTrue(Files.exists(project.resolve(".code-agent/teams/bindings.json")));
            repository.transact("team_a", before -> new TeamMutation.Change<>(new TeamSnapshot(
                    before.team().finish(TeamStatus.COMPLETED, "done", List.of("verified")),
                    before.members(), before.tasks(), before.outbox()), null));
            assertTrue(resolver.forSession("session_a").isEmpty());
        }
    }
    @Test void concurrentCreationCannotBindTwoTeamsToOneSession() throws Exception {
        try (var repository = new TeamRepository(project); var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var ready = new CountDownLatch(2);
            var go = new CountDownLatch(1);
            List<Future<Boolean>> attempts = new ArrayList<>();
            for (int n = 0; n < 2; n++) {
                int number = n;
                attempts.add(executor.submit(() -> {
                    ready.countDown(); assertTrue(go.await(5, TimeUnit.SECONDS));
                    var base = TeamRepositoryTest.initial(project).team();
                    var state = new TeamState(1, "team_" + number, "name-" + number, base.goal(), base.leadId(),
                            base.leadSessionId(), project.toString(), TeamStatus.OPEN, 0, 1, 0, "", List.of());
                    try { repository.create(new TeamSnapshot(state, Map.of(), Map.of(), Map.of())); return true; }
                    catch (IOException expected) { return false; }
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS)); go.countDown();
            int successes = 0;
            for (var attempt : attempts) if (attempt.get(5, TimeUnit.SECONDS)) successes++;
            assertEquals(1, successes);
            assertEquals(1, repository.list().size());
        }
    }
    @Test void sameMemberNamesAndLeadAliasesResolveOnlyInsideTheirBoundTeam() throws Exception {
        try (var tasks = new com.study.task.Manager(); var manager = new TeamManager(project.resolve("home"), project, null, tasks, null)) {
            var callers = new ArrayList<com.study.agent.AgentInvocation>();
            var created = new ArrayList<TeamResults.Created>();
            var members = new ArrayList<MemberState>();
            for (int number=0; number<2; number++) {
                var caller = new com.study.agent.AgentInvocation("session_"+number,"agent_lead_"+number,false,project,com.study.permission.Mode.DEFAULT);
                callers.add(caller);
                var team = manager.createTasks(caller.sessionId(),caller.agentId(),"goal",List.of(new TeamRequests.TaskInput("task","d",List.of("ok"),"alice")));
                created.add(team);
                var reserved = manager.reserveMember(caller,team.teamName(),"alice");
                var member = new MemberState(reserved.agentId(),"alice",TeamRole.MEMBER,reserved.taskId(),"work","","","","","DEFAULT",List.of(),"fake",true,"READY",null);
                members.add(member);manager.memberReady(reserved,member);
                assertEquals(member.agentId(),manager.send(caller,"alice","name route",null).to());
                assertEquals(member.agentId(),manager.send(caller,member.agentId(),"ID route",null).to());
                var teammate = new com.study.agent.AgentInvocation("member_session_"+number,member.agentId(),true,project,com.study.permission.Mode.DEFAULT);
                assertEquals(caller.agentId(),manager.send(teammate,"lead","lead route",null).to());
            }
            assertNotEquals(members.getFirst().agentId(),members.getLast().agentId());
            assertThrows(TeamFailure.class,()->manager.send(callers.getFirst(),members.getLast().agentId(),"other team",null));
            for(int number=0;number<2;number++) {
                var inbox=new com.study.team.mailbox.Mailbox(manager.repository(),created.get(number).teamId());
                assertEquals(2,inbox.readUnread(members.get(number).agentId()).messages().size());
                assertEquals(1,inbox.readUnread(callers.get(number).agentId()).messages().size());
            }
        }
    }

}
