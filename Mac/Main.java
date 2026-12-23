import com.landosol.toolbox.desktop.app.DesktopAppGraph;
import com.landosol.toolbox.desktop.device.*;
import com.landosol.toolbox.desktop.ocr.*;
import com.landosol.toolbox.desktop.platform.UserResourceLeases;
import com.landosol.toolbox.protocol.bilibili.GameServer;
import com.landosol.toolbox.desktop.app.adapters.storage.WindowsSecretProtector;
import com.landosol.toolbox.account.*;
import com.landosol.toolbox.labyrinth.*;
import com.landosol.toolbox.labyrinth.batch.*;
import java.nio.file.*;
import com.landosol.toolbox.desktop.platform.ResourceLease;
import java.util.*;
import java.io.*;
import kotlin.Unit;
import kotlin.coroutines.*;
import kotlinx.coroutines.BuildersKt;
import java.util.function.*;

public class Main {
    static final GameServer server=GameServer.CN_4399;
    static final String pkg=server.getPackageName();
    static DesktopAppGraph app;
    static <T> T await(Function<Continuation<? super T>,Object> op) throws InterruptedException {
        return BuildersKt.<T>runBlocking(EmptyCoroutineContext.INSTANCE, (scope,k)->op.apply(k));
    }
    static void waitUntil(BooleanSupplier test,int seconds) throws InterruptedException {
        long end=System.nanoTime()+seconds*1000000000L;
        while(!test.getAsBoolean()) {
            if(System.nanoTime()>end) throw new IllegalStateException("等待超时，请查看日志");
            Thread.sleep(100);
        }
    }
    static LabyrinthUiState state(){return app.getLabyrinthController().getUiState().getValue();}
    static void test() throws Exception {
        app.getOcr().warmUp();
        var model=app.getBattleModelStatus().getValue();
        if(!model.getEnabled() || !Set.of("READY","LOADED").contains(model.getHealth().name())
                || !"r3_v3_a128_b128_dist4_s45".equals(model.getBundleId()))
            throw new AssertionError("Battle model unavailable: "+model.getHealth());
        System.out.println("Battle model "+model.getBundleId()+" "+model.getHealth());
        waitUntil(()-> app.getOcr().getStatus().getValue() instanceof OcrEngineStatus.Ready ||
            app.getOcr().getStatus().getValue() instanceof OcrEngineStatus.Failed,30);
        System.out.println(app.getOcr().getStatus().getValue());
        WindowsSecretProtector.unlock(new byte[32]);
        var acc=app.getAccountRepository();
        long id=Main.<Long>await(k->acc.create(new NormalizedAccountInput("Test","11111","offline",null,server),k));
        Main.<Unit>await(k->acc.select(id,k));
        if(Main.<com.landosol.toolbox.protocol.bilibili.AccountLoginMaterial>await(k->acc.loadLoginMaterial(id,k)).getServer()!=server) throw new AssertionError();
        waitUntil(()->state().getSettingsReady() && state().getSelectedAccount().getId()==id,10);
        var task=Task.parse(new String[]{"","","","","4","value","1","36","0","ATTEMPTS","0,2,0,0,0,0,0,1,0,0","easy"});
        String error=app.getLabyrinthController().saveSettingsChecked(task.settings());
        if(error!=null)throw new AssertionError(error);
        waitUntil(()->state().getSelectedDifficulty()==4 && state().getValueAllowance()==1,8);
        if(task.goals().size()!=2 || task.goals().get(1).getGuildId()!=8 || task.goals().getFirst().getTargetCount()!=2 ||
            state().getRerollUntilFound() || !state().getMaxAttempts().equals("36"))throw new AssertionError();
        if(!(app.getOcr().getStatus().getValue() instanceof OcrEngineStatus.Ready))throw new AssertionError();
        System.out.println("离线检查通过：OCR、凭据读写、两公会三局、难度 4、每区少拿 1 格、筛图上限 36");

        Main.<Unit>await(k->acc.delete(id,k));
    }
    static volatile boolean cancelled;
    static volatile boolean releasing;
    static synchronized void requestStop(boolean release){
        if(cancelled)return;
        releasing=release;
        cancelled=true;
        tablet.allowed=false;
        app.stopAll("已停止");
        if(release)Monitor.send("releasing","已关闭操作，正在核对存档");
    }
    static Tablet tablet;
    static final BufferedReader input=new BufferedReader(new InputStreamReader(System.in));
    static final Monitor monitor=new Monitor();
    static ResourceLease accountLease;
    static volatile String leased;
    // The recognition session can deliver a second, asynchronous reroll request
    // after its terminal event. Block both device actions and session requests.
    static volatile boolean verifyingResume;
    static boolean blocked(LabyrinthBatchCheckpoint batch){
        return cancelled || (batch!=null && ((batch.getStage()==LabyrinthBatchStage.PAUSED && !verifyingResume) ||
            batch.getCurrentRunOutcome()==LabyrinthRunOutcome.FAILED_MAX_RETRY));
    }
    static boolean blocked(){
        return blocked(app.getLabyrinthBatchController().getState().getValue());
    }
    static synchronized Unit guard(GameServer s,Long uid){
        if(cancelled || (blocked()&&!app.getLabyrinthBatchController().getVerifyingFailure()))
            throw new IllegalStateException("任务已停止或暂停，禁止继续请求");
        if(s!=server)throw new IllegalStateException("渠道不匹配");
        if(accountLease==null){
            leased=uid.toString();
            accountLease=new UserResourceLeases().acquireAccount(s.getStorageId(),leased);
        }
        if(!leased.equals(uid.toString())||!accountLease.isValid())throw new IllegalStateException("当前账号已变化");
        return Unit.INSTANCE;
    }
    static void checkStop() throws InterruptedException {
        if(cancelled)throw new InterruptedException("任务已停止");
    }
    // An event can start a nested EX encounter without changing the map cursor.
    // FAILED_MAX_RETRY establishes that a battle, not just the event, failed.
    static boolean trialBattle(LabyrinthRunOutcome outcome,int type,boolean last){
        return outcome==LabyrinthRunOutcome.FAILED_MAX_RETRY && !last &&
                (type==2 || type==3 || type==5);
    }
    static Long nonBossNode(LabyrinthBatchCheckpoint record){
        if(cancelled)return null;
        try {
            var route=Main.<LabyrinthRouteJson>await(k->app.getLabyrinthRouteStore().loadLatest(record.getAccountId(),k));
            if(route==null || !Objects.equals(route.getEnterId(),record.getCurrentEnterId()) ||
                !Objects.equals(route.getGuildId(),record.getCurrentGuildId()) ||
                route.getDifficulty()!=record.getCurrentDifficulty() || route.getCurrentBlockId()==null)return null;
            var nodes=route.getNodes().stream().filter(n->Objects.equals(n.getBlockId(),route.getCurrentBlockId())).toList();
            if(nodes.size()!=1)return null;
            var node=nodes.getFirst();
            if(!trialBattle(record.getCurrentRunOutcome(),node.getBlockType(),node.isAreaLastPoint()))return null;
            return node.getBlockId();
        } catch(InterruptedException e){ Thread.currentThread().interrupt();return null; }
    }
    static void controls() {
        Thread.startVirtualThread(()->{
            try {
                for(String line;(line=input.readLine())!=null;){
                    if(line.equals("hold")){requestStop(true);return;}
                    if(line.equals("stop"))break;
                    if(line.equals("pause")&&app.getLabyrinthEntryRecognitionSession().getState().getValue().getRunning())app.pauseTask();
                }
            } catch(IOException ignored){}
            requestStop(false);
        });
    }
    static long account(BufferedReader source) throws Exception {
        var acc=app.getAccountRepository();
        String line=source.readLine();
        if(line==null)throw new IllegalArgumentException("未收到本机账号资料");
        var parts=line.split(" ",-1);
        if(parts.length!=4 || !parts[0].equals("v2"))
            throw new IllegalArgumentException("账号资料格式不匹配，请完全退出并重新打开助手");
        var decoder=Base64.getDecoder();
        String uid=new String(decoder.decode(parts[2]),java.nio.charset.StandardCharsets.UTF_8);
        byte[] submitted=decoder.decode(parts[3]);
        String token=new String(submitted,java.nio.charset.StandardCharsets.UTF_8);
        if(!Arrays.equals(submitted,token.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
            throw new IllegalArgumentException("Token 文本编码无效，已停止");
        Monitor.hide(parts[1],parts[3],token);
        WindowsSecretProtector.unlock(decoder.decode(parts[1]));
        if(uid.isEmpty()||uid.length()>128||uid.codePoints().anyMatch(c->Character.isISOControl(c)||Character.isWhitespace(c)))
            throw new IllegalArgumentException("请核对渠道 UID，长度应为 1–128 个字符且不含空白");
        var accounts=Main.<List<AccountListItem>>await(k->kotlinx.coroutines.flow.FlowKt.first(acc.observeAccounts(),k));
        long id;
        if(accounts.isEmpty()){
            if(token.isBlank())throw new IllegalArgumentException("首次运行请填写 access_key");
            var value=new NormalizedAccountInput("4399",uid,token,null,server);
            id=Main.<Long>await(k->acc.create(value,k));
        }else{
            id=accounts.getFirst().getId();
            var saved=Main.<AccountEditorData>await(k->acc.loadEditor(id,k));
            if(!uid.equals(saved.getLoginId()))throw new IllegalArgumentException("当前数据目录与渠道 UID 不匹配");
            if(!token.isEmpty()){
                var value=new NormalizedAccountInput("4399",uid,token,saved.getGameUid().isEmpty()?null:saved.getGameUid(),server);
                Main.<Unit>await(k->acc.update(id,value,k));
            }
        }
        Main.<Unit>await(k->acc.select(id,k));
        waitUntil(()->state().getSettingsReady()&&state().getSelectedAccount()!=null&&state().getSelectedAccount().getId()==id,15);
        var stored=Main.<com.landosol.toolbox.protocol.bilibili.AccountLoginMaterial>await(k->acc.loadLoginMaterial(id,k));
        Monitor.hide(parts[1],parts[3],token,stored.getPassword());
        if(stored.getServer()!=server || !uid.equals(stored.getLoginId()) || stored.getPassword().isEmpty() ||
           (!token.isEmpty() && !Arrays.equals(submitted,stored.getPassword().getBytes(java.nio.charset.StandardCharsets.UTF_8))))
            throw new IllegalStateException("本机凭据回读不一致，未发送登录请求");
        if(!token.isEmpty())Monitor.log("Token 本机加密回读一致 · "+submitted.length+" 字节");
        Arrays.fill(submitted,(byte)0);
        Monitor.send("saved","ok");
        return id;
    }
    static void run(String[] args) throws Exception {
        String mode=args[2], serial=args[3];
        boolean probe=mode.equals("probe"), dry=mode.equals("dry")||probe;
        boolean inspect=mode.equals("login");
        if(!dry&&!inspect&&!mode.equals("run"))throw new IllegalArgumentException("任务类型无效");
        Task task=dry?null:Task.parse(args);
        boolean resumeOnly=args.length>14 && args[14].equals("resume");
        long id=dry?0:account(input);
        if(!probe)controls();
        tablet.readOnly=dry||inspect;
        app.setAuthenticatedAccountGuard(Main::guard);
        app.getOcr().warmUp();
        Monitor.log("正在连接平板，首次连接会校验游戏安装包");
        Main.<Unit>await(k->app.connectDevice(serial,false,k));
        checkStop();
        var connection=tablet.getState().getValue();
        if(!(connection instanceof DeviceConnectionState.Ready ready))throw new IllegalStateException("设备连接失败 "+connection);
        if(!ready.getDevice().getIdentity().getPackages().containsKey(pkg))throw new IllegalStateException("未检测到 4399 版公主连结");
        if(inspect){
            Channel.configure(task);
            var status=Channel.read();
            Monitor.send("finished",Channel.describe(status));
            return;
        }
        if(!ready.getDevice().getAwake())throw new IllegalStateException("请先唤醒并解锁平板");
        waitUntil(()->app.getOcr().getStatus().getValue() instanceof OcrEngineStatus.Ready ||
            app.getOcr().getStatus().getValue() instanceof OcrEngineStatus.Failed,30);
        if(app.getOcr().getStatus().getValue() instanceof OcrEngineStatus.Failed failure)throw new IllegalStateException(failure.getReason());
        Monitor.log("OCR 已就绪，战斗模型"+app.getBattleModelStatus().getValue().getHealth().getLabel());
        checkStop();
        String focus=Main.<String>await(tablet::queryForeground);
        if(dry && !pkg.equals(focus))throw new IllegalStateException("请把公主连结切到前台");
        if(!dry) {
            Channel.configure(task);
            boolean replace=args.length>14 && args[14].equals("replace");
            var prior=Main.<LabyrinthBatchCheckpoint>await(k->app.getLabyrinthBatchCheckpointStore().load(id,k));
            if(resumeOnly && System.getProperty("dawn.trial")!=null && Boolean.getBoolean("dawn.nonBossTrial")){
                app.getLabyrinthBatchController().allowTrialNonBoss(Main::nonBossNode);
                Monitor.log("本次限次续跑允许普通战和 EX 战重试耗尽后核验并重刷。首领失败保局。");
            }
            verifyingResume=(resumeOnly||replace) && prior!=null && app.getLabyrinthBatchController()
                .restoreForVerification(prior,id,task.goals(),task.settings().getDifficulty());
            if(resumeOnly && prior!=null && !verifyingResume){
                verifyingResume=app.getLabyrinthBatchController().restoreInterruptedForVerification(
                    prior,id,task.goals(),task.settings().getDifficulty());
                if(verifyingResume)Monitor.log("发现未正常退出的运行记录，仅核验同一局，核验失败不开新局");
            }
            if(resumeOnly){
                if(!verifyingResume)throw new IllegalStateException("没有匹配账号、公会、难度及队列的可恢复记录。未开新局。");
                app.getLabyrinthBatchController().requireSameRun();
                String trial=System.getProperty("dawn.trial");
                if(trial!=null)app.getLabyrinthBatchController().limitTrial(Integer.parseInt(trial));
            }
            if(verifyingResume) Monitor.log("发现原版暂停记录，将核对服务端对局后续跑");
            else {
                var status=Channel.read();
                Monitor.log(Channel.describe(status));
                Channel.checkBatch(status,task,replace);
            }
            checkStop();
            tablet.allowed=true;
            if(!pkg.equals(focus)&&!Main.<Boolean>await(k->tablet.launch(pkg,k)))throw new IllegalStateException("请手动打开 4399 版公主连结");
            for(int i=0;i<45;i++){
                checkStop();
                if(pkg.equals(Main.<String>await(tablet::queryForeground))&&Main.<DeviceFrame>await(tablet::capture).getWidth()==1920)break;
                Thread.sleep(650);
            }
            if(!pkg.equals(Main.<String>await(tablet::queryForeground)))throw new IllegalStateException("请完成平板登录并保持游戏在前台");
        }
        checkStop();
        if(dry)app.startRecognition(true);
        else if(!app.startLabyrinthAutoRun(id,verifyingResume ?
            NetworkRecovery.remaining(app.getLabyrinthBatchController().getState().getValue()) : task.goals()))
            throw new IllegalStateException("批量任务未启动，请检查账号、触控和设备状态");
        int idle=0;
        long start=System.nanoTime();
        do {
            var current=app.getLabyrinthBatchController().getState().getValue();
            if(current!=null && current.getStage()!=LabyrinthBatchStage.PAUSED)verifyingResume=false;
            if(!dry && tablet.network.confirmed() && current!=null &&
                current.getStage()==LabyrinthBatchStage.RUNNING_LABYRINTH &&
                !app.getLabyrinthEntryRecognitionSession().getState().getValue().getPaused()){
                if(!tablet.network.recover(current,id)){
                    Monitor.send("held","断线后无法安全恢复或重连次数已用尽，已暂停。请核对网络后选择「核验续跑」。");
                    return;
                }
                idle=0;
                continue;
            }
            monitor.tick(app);
            var rec=app.getLabyrinthEntryRecognitionSession().getState().getValue();
            if(probe && rec.getLastResult()!=null){
                var o=rec.getLastResult().getObservation();
                System.out.println("RESULT "+o.getState()+" "+o.getConfidence()+" "+tablet.current+" actions="+rec.getActionCount());
                break;
            }
            if(probe&&System.nanoTime()-start>30000000000L)throw new IllegalStateException("未取得识别结果");
            if(!app.getBusy()&&!app.getLabyrinthBatchController().getVerifyingFailure()){
                if(++idle>=5)break;
            }else idle=0;
            Thread.sleep(220);
        }while(!cancelled);
        tablet.allowed=false;
        monitor.tick(app);
        if(cancelled||dry)Main.<Unit>await(app.stopAll(cancelled?"已停止":"停止识别")::join);
        else {
            var b=app.getLabyrinthBatchController().getState().getValue();
            if(b!=null && b.getStage()==LabyrinthBatchStage.PAUSED){
                if("夜间循环到点，已停止开新局".equals(b.getMessage()) ||
                    String.valueOf(b.getMessage()).matches("本次新增通关 [1-3] 次，已停止开新局")){
                    Monitor.send("finished",b.getMessage());
                    return;
                }
                Monitor.send("held",b.getMessage()==null?"任务暂停，本局已保留":b.getMessage());
                return;
            }
            if(b==null||b.getStage()!=LabyrinthBatchStage.COMPLETED)throw new IllegalStateException(b!=null&&b.getMessage()!=null?b.getMessage():"任务已中止，详见日志");
            Monitor.send("finished","批量任务已完成");
        }
    }
    static AdbServerClient localServer(String[] args){
        // Never let the offline harness reach a real daemon. Respect custom ADB routing.
        if(args.length<3 || args[2].equals("replay") || args[1].equals("/usr/bin/false"))return null;
        for(String name:List.of("ANDROID_ADB_SERVER_ADDRESS","ANDROID_ADB_SERVER_PORT","ADB_SERVER_SOCKET"))
            if(System.getenv(name)!=null)return null;
        return new AdbServerClient();
    }
    public static void main(String[] args) {
        try {
            Path root=Files.createDirectories(Path.of(args[0]));
            var adb=new ProcessAdbExecutor(args[1], command->{
                try {return new ProcessBuilder(command).start();} catch(IOException e){throw new UncheckedIOException(e);}
            },localServer(args));
            var device=new AdbDeviceService(adb,root,Set.of(pkg),
                s->{if(!s.contains("模拟器")&&!s.contains("蓝叠")) Monitor.log(s);return Unit.INSTANCE;},
                s->{app.stopAll(s);return Unit.INSTANCE;},MaaTouchConnection.Companion,
                new UserResourceLeases(),null,root.resolveSibling("Preview").resolve("cache/verified-packages"));
            tablet=new Tablet(device);
            try(var graph=new DesktopAppGraph(root,null,tablet,false,null,false,null,null)) {
                app=graph;
                tablet.viewport=new Viewport(app.getContext());
                if(args.length==2)test();
                else if(args[2].equals("replay")){for(int i=3;i<args.length;i++){System.out.println(args[i]);tablet.viewport.replay(args[i]);}}
                else {
                    try(var release="run".equals(args[2]) ? ReleaseSignal.listen(root.getParent().resolve("Control"),
                            ()->requestStop(true)) : null){
                        try {run(args);}
                        finally {
                            if(releasing){
                                Main.<Unit>await(app.stopAll("已停止")::join);
                                var batch=app.getLabyrinthBatchController().getState().getValue();
                                if(batch!=null){
                                    var disk=Main.<LabyrinthBatchCheckpoint>await(k->app.getLabyrinthBatchCheckpointStore()
                                        .load(batch.getAccountId(),k));
                                    if(released(batch,disk))Monitor.send("released","已保存第 "+batch.getCurrentEnterId()+" 局，回来后请点「核验续跑」");
                                }
                            }
                        }
                    }
                }
            }finally{
                if(accountLease!=null)accountLease.close();
            }
        } catch(Throwable e){if(cancelled)System.exit(0);Monitor.send("error",e.getMessage()==null?e.getClass().getSimpleName():e.getMessage());if(args.length==2)e.printStackTrace();System.exit(1);}
        System.exit(0);
    }
    static boolean released(LabyrinthBatchCheckpoint batch,LabyrinthBatchCheckpoint disk){
        return batch!=null && batch.equals(disk) && batch.getStage()==LabyrinthBatchStage.PAUSED &&
            batch.getCurrentRunId()!=null && !batch.getCurrentRunId().equals(batch.getLastRecordedRunId()) &&
            batch.getCurrentEnterId()!=null && batch.getCurrentRunOutcome()==null &&
            !batch.getClientSessionNeedsInvalidation() && "已停止".equals(batch.getMessage());
    }
}
