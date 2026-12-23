import com.landosol.toolbox.labyrinth.batch.*;
import com.landosol.toolbox.labyrinth.kernel.*;
import com.landosol.toolbox.labyrinth.kernel.settlement.SettlementDomainModule;
import com.landosol.toolbox.labyrinth.vision.LabyrinthEntryPageState;
import static com.landosol.toolbox.labyrinth.vision.LabyrinthEntryPageState.*;
import java.util.*;
import kotlin.Unit;
import kotlin.coroutines.Continuation;

// Use the packaged controller with simulated server and device boundaries.
public class BatchCheck implements LabyrinthBatchPorts {
    final List<String> events=new ArrayList<>();
    boolean fail,stale;
    int failures,syncFailures;
    String syncProblem="重置流程 FAILED/ERROR：会话重置超时";
    String reason="网络连接超时";
    public Object reroll(long id,int guild,int d,Continuation<? super LabyrinthBatchRerollResult> k){
        if(d!=4 && !(d==5&&guild==3&&trial))throw new AssertionError("unexpected difficulty");
        events.add("map"+guild);
        return fail?new LabyrinthBatchRerollResult.Failure("offline"):new LabyrinthBatchRerollResult.Success(events.size());
    }
    public Object verifyReusableOpening(long id,LabyrinthBatchReusableOpening o,Continuation<? super LabyrinthBatchReusableOpeningCheck> k){throw new AssertionError();}
    public Object verifyResumableRun(long id,LabyrinthBatchReusableOpening o,Continuation<? super LabyrinthBatchReusableOpeningCheck> k){
        events.add("verify");
        if(failures-->0)return new LabyrinthBatchReusableOpeningCheck.Failure(reason);
        return stale?new LabyrinthBatchReusableOpeningCheck.Stale("offline changed"):LabyrinthBatchReusableOpeningCheck.Valid.INSTANCE;
    }
    public Object invalidateClientSessionAndReturn(long id,Continuation<? super LabyrinthBatchInvalidationResult> k){
        events.add("sync");
        if(syncFailures-->0)return new LabyrinthBatchInvalidationResult.Failure(syncProblem);
        return new LabyrinthBatchInvalidationResult.Success("simulated");
    }
    public Object startRun(long id,int guild,String run,Continuation<? super Boolean> k){events.add("run"+guild);return true;}
    public Object stopRun(String reason,Continuation<? super Unit> k){events.add("stop");return Unit.INSTANCE;}
    public Object saveCheckpoint(LabyrinthBatchCheckpoint checkpoint,Continuation<? super Unit> k){return Unit.INSTANCE;}
    void check()throws Exception{
        var task=Task.parse(new String[]{"","","","","4","value","1","36","0","ATTEMPTS","0,2,0,0,0,0,0,1,0,0","easy"});
        var c=new LabyrinthBatchController(this,System::currentTimeMillis,b->UUID.randomUUID().toString());
        Main.<Boolean>await(k->c.start("offline",1L,task.goals(),4,null,k));
        if(fail){
            if(!events.equals(List.of("map2")))throw new AssertionError(events);
        }else{
            for(int i=0;i<3;i++){
                var result=new LabyrinthRunTerminalEvent.Cleared(c.getState().getValue().getCurrentRunId(),null);
                Main.<Unit>await(k->c.onRunTerminal(result,k));
                Main.<Unit>await(k->c.onRunTerminal(result,k));
            }
            if(!events.equals(List.of("map2","sync","run2","map2","sync","run2","map8","sync","run8")) ||
                c.getState().getValue().getStage()!=LabyrinthBatchStage.COMPLETED)throw new AssertionError(events);
        }
        System.out.println("Offline batch "+events+" "+c.getState().getValue().getStage());
    }
    boolean trial=false;
    void trialStop(int count)throws Exception{
        trial=true;
        String json=java.nio.file.Files.readString(java.nio.file.Path.of("Mac/tests/fixtures/cold-start.json"));
        var db=new JsonLabyrinthBatchCheckpointStore(s->json,(key,value)->{throw new AssertionError();});
        var saved=Main.<LabyrinthBatchCheckpoint>await(k->db.load(1L,k));
        var c=new LabyrinthBatchController(this,System::currentTimeMillis,b->"trial-"+b.getRunsStarted());
        if(!c.restoreForVerification(saved,1,saved.getGoals(),5))throw new AssertionError();
        c.limitTrial(count);
        Main.<LabyrinthBatchResumeRunResult>await(k->c.resumePausedRun(1,3,5,k));
        for(int n=0;n<count;n++){
            var event=new LabyrinthRunTerminalEvent.Cleared(c.getState().getValue().getCurrentRunId(),null);
            Main.<Unit>await(k->c.onRunTerminal(event,k));
            Main.<Unit>await(k->c.onRunTerminal(event,k));
        }
        var b=c.getState().getValue();
        if(b.getStage()!=LabyrinthBatchStage.PAUSED||b.getRunsStarted()!=2+count||b.getActiveGoal().getCompletedCount()!=2+count||
            !events.equals(List.of("verify","sync","run3","map3","sync","run3","map3","sync","run3").subList(0,count*3)))throw new AssertionError(events);
        System.out.println("Trial 2/20 -> "+(2+count)+"/20; no extra entry");
    }
    void legacyStart(boolean changed)throws Exception{
        String json=java.nio.file.Files.readString(java.nio.file.Path.of("Mac/tests/fixtures/cold-start.json"));
        var db=new JsonLabyrinthBatchCheckpointStore(s->json,(key,value)->{throw new AssertionError();});
        var saved=Main.<LabyrinthBatchCheckpoint>await(k->db.load(1L,k));
        var c=new LabyrinthBatchController(this,System::currentTimeMillis,b->"offline-run003");
        var goals=List.of(new LabyrinthBatchGoal(3,20,LabyrinthBatchGoalMode.CLEARS,0,0));
        if(c.restoreForVerification(saved,1,goals,4)||c.restoreForVerification(saved,2,goals,5)||
           !c.restoreForVerification(saved,1,goals,5))throw new AssertionError();
        stale=changed;
        var result=Main.<LabyrinthBatchResumeRunResult>await(k->c.resumePausedRun(1,3,5,k));
        var b=c.getState().getValue();
        if(b.getCurrentEnterId()!=123 || b.getActiveGoal().getCompletedCount()!=2 ||
           b.getRunsStarted()!=(changed?2:3) || !events.equals(changed?List.of("verify"):List.of("verify","sync","run3")))
            throw new AssertionError(events);
        if(changed){
            if(!(result instanceof LabyrinthBatchResumeRunResult.Failed) ||
              Main.<Boolean>await(k->c.start("fresh",1L,goals,5,null,k)))throw new AssertionError();
        }else{
            if(!(result instanceof LabyrinthBatchResumeRunResult.Resumed))throw new AssertionError();
            System.setProperty("dawn.lastCycleMillis","1");
            try {
                for(String id:List.of("offline-run002",b.getCurrentRunId(),b.getCurrentRunId()))
                    Main.<Unit>await(k->c.onRunTerminal(new LabyrinthRunTerminalEvent.Cleared(id,null),k));
            }finally{System.clearProperty("dawn.lastCycleMillis");}
            if(c.getState().getValue().getActiveGoal().getCompletedCount()!=3)throw new AssertionError();
        }
        System.out.println("Offline cold start checkpoint restored, changed="+changed+" "+events);
    }
    void coldStart(int failures,boolean timeout)throws Exception{
        syncFailures=failures;
        if(!timeout)syncProblem="需要人工处理";
        var c=new LabyrinthBatchController(this,System::currentTimeMillis,b->"offline-run001");
        var goals=List.of(new LabyrinthBatchGoal(3,2,LabyrinthBatchGoalMode.CLEARS,0,0));
        Main.<Boolean>await(k->c.start("offline",1L,goals,4,null,k));
        var b=c.getState().getValue();
        if(!timeout||failures>1){
            if(!events.equals(timeout?List.of("map3","sync","sync"):List.of("map3","sync"))||
                b.getStage()!=LabyrinthBatchStage.PAUSED||b.getRunsStarted()!=0)throw new AssertionError(events);
            var next=new LabyrinthBatchController(this,System::currentTimeMillis,s->"offline-run001");
            if(!next.restoreForVerification(b,1L,goals,4))throw new AssertionError();
            Main.<LabyrinthBatchResumeRunResult>await(k->next.resumePausedRun(1,3,4,k));
            if(next.getState().getValue().getRunsStarted()!=1||Collections.frequency(events,"map3")!=1)
                throw new AssertionError(events);
        }else if(!events.equals(List.of("map3","sync","sync","run3")))throw new AssertionError(events);
        System.out.println("Offline cold start "+events);
    }
    void cutoff()throws Exception{
        var c=new LabyrinthBatchController(this,System::currentTimeMillis,b->UUID.randomUUID().toString());
        var goal=new LabyrinthBatchGoal(3,24,LabyrinthBatchGoalMode.CLEARS,0,0);
        Main.<Boolean>await(k->c.start("offline",1L,List.of(goal),4,null,k));
        var last=new LabyrinthRunTerminalEvent.Cleared(c.getState().getValue().getCurrentRunId(),null);
        System.setProperty("dawn.lastCycleMillis","1");
        try{ Main.<Unit>await(k->c.onRunTerminal(last,k)); }
        finally{System.clearProperty("dawn.lastCycleMillis");}
        var state=c.getState().getValue();
        if(state.getStage()!=LabyrinthBatchStage.PAUSED||state.getActiveGoal().getCompletedCount()!=1||
           !events.equals(List.of("map3","sync","run3")))throw new AssertionError(events);
        System.out.println("Offline overnight cutoff after one clear, no extra reroll");
    }
    void defeat()throws Exception{
        var c=new LabyrinthBatchController(this,System::currentTimeMillis,b->UUID.randomUUID().toString());
        var goal=new LabyrinthBatchGoal(3,1,LabyrinthBatchGoalMode.CLEARS,0,0);
        Main.<Boolean>await(k->c.start("offline",1L,List.of(goal),4,null,k));
        var result=new LabyrinthRunTerminalEvent.FailedMaxRetry(c.getState().getValue().getCurrentRunId());
        Main.<Unit>await(k->c.onRunTerminal(result,k));
        var state=c.getState().getValue();
        if(!Main.blocked(state)||!Tablet.preparingFailure(state,true,false)||Tablet.preparingFailure(state,false,false)||
           !Tablet.preparingFailure(state,false,true)||state.getStage()!=LabyrinthBatchStage.PAUSED||state.getActiveGoal().getCompletedCount()!=0||
            state.getActiveGoal().getFailedCount()!=1||Main.<Boolean>await(k->c.resume(state,k))||
            !events.equals(List.of("map3","sync","run3")))throw new AssertionError(events);
        System.out.println("Offline defeat protected "+events);
        for(String mode:List.of("boss","moved","stale","nonboss")){
            events.clear();
            stale=mode.equals("stale");
            var test=new LabyrinthBatchController(this,System::currentTimeMillis,b->UUID.randomUUID().toString());
            test.allowTrialNonBoss(record->mode.equals("boss")?null:Long.valueOf(mode.equals("moved")&&events.contains("verify")?20502:20503));
            if(!test.restoreForVerification(state,1L,state.getGoals(),4))throw new AssertionError();
            test.requireSameRun();
            test.limitTrial(1);
            boolean ok=Main.<Boolean>await(k->test.start("offline2",1L,List.of(goal),4,null,k));
            if(ok!=mode.equals("nonboss") || !events.equals(ok?List.of("verify","map3","sync","run3"):
                    mode.equals("boss")?List.of():List.of("verify")))throw new AssertionError(mode+events);
            var prior=test.getState().getValue();
            if(prior.getActiveGoal().getCompletedCount()!=0 || prior.getActiveGoal().getFailedCount()!=1 ||
                    test.getVerifyingFailure())throw new AssertionError(mode);
            if(ok){
                Main.<Unit>await(k->test.onRunTerminal(new LabyrinthRunTerminalEvent.FailedMaxRetry(prior.getCurrentRunId()),k));
                if(test.getState().getValue().getActiveGoal().getFailedCount()!=2 || events.size()!=8)throw new AssertionError(events);
            }
        }
        for(int type=0;type<=10;type++){
            var loss=LabyrinthRunOutcome.FAILED_MAX_RETRY;
            if(Main.trialBattle(loss,type,false)!=(type==2||type==3||type==5) ||
               Main.trialBattle(loss,type,true) || Main.trialBattle(null,type,false) ||
               Main.trialBattle(LabyrinthRunOutcome.ABORTED_UNKNOWN,type,false))
                throw new AssertionError("trial battle type "+type);
        }
        System.out.println("Trial retry verified, including nested event battles, protected bosses and stale nodes");
    }
    void reconnect(boolean changed)throws Exception{
        stale=changed;
        var c=new LabyrinthBatchController(this,System::currentTimeMillis,b->UUID.randomUUID().toString());
        var goals=List.of(new LabyrinthBatchGoal(3,1,LabyrinthBatchGoalMode.CLEARS,0,0));
        Main.<Boolean>await(k->c.start("original",1L,goals,4,null,k));
        var before=c.getState().getValue();
        Main.<Unit>await(k->c.stop("检测到网络错误，暂停识别",k));
        if(!c.prepareReconnect(before))throw new AssertionError("unprepared");
        var resumed=Main.<LabyrinthBatchResumeRunResult>await(k->c.resumePausedRun(1,3,4,k));
        if(changed){
            if(!(resumed instanceof LabyrinthBatchResumeRunResult.Failed)||
               Main.<Boolean>await(k->c.start("fresh",1L,goals,4,null,k)) ||
               !events.equals(List.of("map3","sync","run3","stop","verify")))throw new AssertionError(events);
        }else{
            var now=c.getState().getValue();
            if(!(resumed instanceof LabyrinthBatchResumeRunResult.Resumed)||now.getRunsStarted()!=1||
                now.getCurrentRunId().equals(before.getCurrentRunId())||!now.getCurrentEnterId().equals(before.getCurrentEnterId())||
                !events.equals(List.of("map3","sync","run3","stop","verify","sync","run3")))throw new AssertionError(events);
            Main.<Unit>await(k->c.onRunTerminal(new LabyrinthRunTerminalEvent.Cleared(before.getCurrentRunId(),null),k));
            if(c.getState().getValue().getActiveGoal().getCompletedCount()!=0)throw new AssertionError("stale terminal");
            Main.<Unit>await(k->c.onRunTerminal(new LabyrinthRunTerminalEvent.Cleared(now.getCurrentRunId(),null),k));
            if(c.getState().getValue().getStage()!=LabyrinthBatchStage.COMPLETED)throw new AssertionError("lost completion");
        }
        System.out.println("Offline reconnect "+events);
    }
    void retryNetwork(int failures,String message,int expected,boolean success)throws Exception{
        this.failures=failures;
        reason=message;
        var c=new LabyrinthBatchController(this,System::currentTimeMillis,b->UUID.randomUUID().toString());
        var goals=List.of(new LabyrinthBatchGoal(3,1,LabyrinthBatchGoalMode.CLEARS,0,0));
        Main.<Boolean>await(k->c.start("original",1L,goals,4,null,k));
        var before=c.getState().getValue();
        Main.<Unit>await(k->c.stop("检测到网络错误，暂停识别",k));
        if(!c.prepareReconnect(before))throw new AssertionError("unprepared");
        var result=Main.<LabyrinthBatchResumeRunResult>await(k->c.resumePausedRun(1,3,4,k));
        if((result instanceof LabyrinthBatchResumeRunResult.Resumed)!=success||
            Collections.frequency(events,"verify")!=expected || Collections.frequency(events,"map3")!=1 ||
            Collections.frequency(events,"run3")!=(success?2:1) ||
            (!success && c.getState().getValue().getStage()!=LabyrinthBatchStage.PAUSED))
            throw new AssertionError(events);
        System.out.println("Offline retry "+events+" resumed="+success);
    }
    void release(boolean abrupt,boolean changed)throws Exception{
        stale=changed;
        var c=new LabyrinthBatchController(this,System::currentTimeMillis,b->"offline-old");
        var goals=List.of(new LabyrinthBatchGoal(3,2,LabyrinthBatchGoalMode.CLEARS,0,0));
        Main.<Boolean>await(k->c.start("offline",1L,goals,4,null,k));
        var running=c.getState().getValue();
        if(Main.released(running,running))throw new AssertionError("running receipt");
        if(!abrupt)Main.<Unit>await(k->c.stop("已停止",k));
        var saved=c.getState().getValue();
        if(Main.released(saved,saved)==abrupt || Main.released(saved,running))
            throw new AssertionError("release ack");
        var test=new LabyrinthBatchController(this,System::currentTimeMillis,b->"offline-new");
        if(test.restoreInterruptedForVerification(saved,2L,goals,4)||
           test.restoreInterruptedForVerification(saved,1L,goals,5))throw new AssertionError("wrong account or difficulty");
        if(abrupt){
            if(test.restoreForVerification(saved,1L,goals,4) ||
               !test.restoreInterruptedForVerification(saved,1L,goals,4))throw new AssertionError("explicit only");
        }else{
            if(test.restoreInterruptedForVerification(saved,1L,goals,4) ||
               !test.restoreForVerification(saved,1L,goals,4))throw new AssertionError("paused");
            test.requireSameRun();
        }
        test.limitTrial(1);
        var resumed=Main.<LabyrinthBatchResumeRunResult>await(k->test.resumePausedRun(1,3,4,k));
        var now=test.getState().getValue();
        if(changed){
            if(!(resumed instanceof LabyrinthBatchResumeRunResult.Failed) ||
               Main.<Boolean>await(k->test.start("other",1L,goals,4,null,k)) ||
               !events.getLast().equals("verify"))throw new AssertionError(events);
        }else{
            if(!(resumed instanceof LabyrinthBatchResumeRunResult.Resumed) ||
                !running.getCurrentEnterId().equals(now.getCurrentEnterId()) ||
                now.getRunsStarted()!=1 || now.getCurrentRunId().equals(running.getCurrentRunId()))
                throw new AssertionError(events);
            Main.<Unit>await(k->test.onRunTerminal(new LabyrinthRunTerminalEvent.Cleared(running.getCurrentRunId(),null),k));
            if(test.getState().getValue().getActiveGoal().getCompletedCount()!=0)throw new AssertionError("old event");
            Main.<Unit>await(k->test.onRunTerminal(new LabyrinthRunTerminalEvent.Cleared(now.getCurrentRunId(),null),k));
            if(test.getState().getValue().getActiveGoal().getCompletedCount()!=1)throw new AssertionError("missing clear");
        }
        if(Collections.frequency(events,"map3")!=1||test.getState().getValue().getStage()!=LabyrinthBatchStage.PAUSED)
            throw new AssertionError(events);
        System.out.println("Release/resume abrupt="+abrupt+" changed="+changed+" "+events);
    }
    void interrupted()throws Exception{
        var c=new LabyrinthBatchController(this,System::currentTimeMillis,b->UUID.randomUUID().toString());
        var goals=List.of(new LabyrinthBatchGoal(3,1,LabyrinthBatchGoalMode.CLEARS,0,0));
        Main.<Boolean>await(k->c.start("offline",1L,goals,4,null,k));
        Main.<Unit>await(k->c.stop("应用退出",k));
        var checkpoint=c.getState().getValue();
        var next=new LabyrinthBatchController(this,System::currentTimeMillis,b->UUID.randomUUID().toString());
        if(next.restoreForVerification(checkpoint,2L,goals,4) ||
           next.restoreForVerification(checkpoint,1L,goals,5) ||
           !next.restoreForVerification(checkpoint,1L,goals,4) ||
           next.getState().getValue().getCurrentRunOutcome()!=LabyrinthRunOutcome.ABORTED_UNKNOWN ||
           !events.equals(List.of("map3","sync","run3","stop"))) throw new AssertionError(events);
        System.out.println("Offline interruption awaits server verification");
    }
    void settlement()throws Exception{
        var module=new SettlementDomainModule(new KernelRuntime());
        var controller=new LabyrinthBatchController(this,System::currentTimeMillis,b->"settlement-test");
        var goal=new LabyrinthBatchGoal(3,1,LabyrinthBatchGoalMode.CLEARS,0,0);
        Main.<Boolean>await(k->controller.start("offline",1L,List.of(goal),4,null,k));
        module.beginFinalSettlement(0,null);
        // Tablet observation order, including a reward dismissed by an earlier tap.
        long now=0;
        for(var page:List.of(DAWN_REALM_HOME_IDLE,RUN_CLEAR_RESULT,NODE_SELECTION,
                RUN_CLEAR_RESULT,UNKNOWN,RUN_CLEAR_CHEST_RESULT,ITEM_REWARD,UNKNOWN)){
            now+=2000;
            if(module.onPageObserved(page,3,now-1000,now,null).getDecision()
                instanceof KernelDecision.FinishRun)throw new AssertionError("early completion "+page);
        }
        if(module.onPageObserved(DAWN_REALM_HOME_IDLE,1,now,now+500,null).getDecision()
            instanceof KernelDecision.FinishRun)throw new AssertionError("unstable home");
        var result=module.onPageObserved(DAWN_REALM_HOME_IDLE,3,now,now+3000,null).getDecision();
        if(!(result instanceof KernelDecision.FinishRun ended && ended.getCleared()))throw new AssertionError(result);
        var event=new LabyrinthRunTerminalEvent.Cleared("settlement-test",null);
        Main.<Unit>await(k->controller.onRunTerminal(event,k));
        Main.<Unit>await(k->controller.onRunTerminal(event,k));
        var state=controller.getState().getValue();
        if(state.getStage()!=LabyrinthBatchStage.COMPLETED||state.getGoals().getFirst().getCompletedCount()!=1)
            throw new AssertionError(state);
        System.out.println("Offline settlement replay 1/1 COMPLETED");
    }
    public static void main(String[] args)throws Exception{
        new BatchCheck().settlement();
        var captures=new java.util.concurrent.atomic.AtomicInteger();
        var gate=new TransitionCapture[1];
        var service=com.landosol.toolbox.desktop.device.DeviceService.class;
        var stub=service.cast(java.lang.reflect.Proxy.newProxyInstance(service.getClassLoader(),
            new Class<?>[]{service}, (proxy,method,arguments)->{
                if(!method.getName().equals("capture"))throw new AssertionError(method);
                int sequence=captures.incrementAndGet();
                if(sequence==1)gate[0].pageChanging();
                return new com.landosol.toolbox.desktop.device.DeviceFrame(1,1,new int[]{0},sequence);
            }));
        gate[0]=new TransitionCapture(stub);
        var current=Main.<com.landosol.toolbox.desktop.device.DeviceFrame>await(gate[0]::capture);
        if(current.getTimestampMillis()!=2||captures.get()!=2)throw new AssertionError("stale frame");
        var receipt=new com.landosol.toolbox.labyrinth.LabyrinthBossTabReceipt(1,2,0,4000);
        var page=com.landosol.toolbox.labyrinth.vision.LabyrinthEntryPageState.BATTLE_TEAM_SELECTION;
        receipt.inputFinished(100);
        if(!receipt.observe(page,true,1,2900).name().equals("WAIT") ||
           !receipt.observe(page,true,2,4800).name().equals("WAIT") ||
           !receipt.observe(page,true,2,6800).name().equals("ACKNOWLEDGED"))throw new AssertionError();
        var stale=new com.landosol.toolbox.labyrinth.LabyrinthBossTabReceipt(1,2,0,4000);
        stale.inputFinished(100);
        if(!stale.observe(page,true,1,15000).name().equals("TIMED_OUT"))throw new AssertionError();
        new BatchCheck().cutoff();
        for(int count=1;count<=3;count++)new BatchCheck().trialStop(count);
        for(boolean abrupt:new boolean[]{false,true})for(boolean moved:new boolean[]{false,true})
            new BatchCheck().release(abrupt,moved);
        new BatchCheck().legacyStart(false);new BatchCheck().legacyStart(true);
        new BatchCheck().coldStart(1,true);new BatchCheck().coldStart(2,true);new BatchCheck().coldStart(1,false);
        new BatchCheck().check();new BatchCheck().defeat();new BatchCheck().interrupted();new BatchCheck().reconnect(false);new BatchCheck().reconnect(true);
        new BatchCheck().retryNetwork(1,"网络连接超时",2,true);
        new BatchCheck().retryNetwork(4,"unknown host",3,false);
        new BatchCheck().retryNetwork(3,"授权失败",1,false);
        var broken=new BatchCheck(); broken.fail=true; broken.check();
    }
}
