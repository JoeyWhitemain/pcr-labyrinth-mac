import com.landosol.toolbox.desktop.device.*;
import com.landosol.toolbox.labyrinth.vision.*;
import java.util.List;
import kotlin.*;
import kotlin.coroutines.*;
import kotlinx.coroutines.flow.StateFlow;

// Keep the upstream foreground, device lease and cancellation checks. Only the
// screenshot and the two coordinate-bearing actions cross this transform.
final class Tablet implements DeviceService {
    final DeviceService raw;
    final TransitionCapture fresh;
    final NetworkRecovery network=new NetworkRecovery();
    final ChannelCoupon coupon=new ChannelCoupon();
    volatile LabyrinthEntryPageState page;
    volatile Viewport viewport;
    volatile Viewport.Layout current;
    volatile boolean allowed;
    volatile boolean readOnly;
    Tablet(DeviceService raw){
        this.raw=raw;
        fresh=new TransitionCapture(raw);
        fresh.reporter(summary->{
            int rows=com.landosol.toolbox.labyrinth.LabyrinthShopScanController.verifiedRevisits.getAndSet(0);
            if(rows>0)summary+=" · 货架复核命中 "+rows+" 次";
            int saved=com.landosol.toolbox.labyrinth.LabyrinthShopScanController.compactReads.getAndSet(0);
            if(saved>0)summary+=" · 购后核对免复扫 "+saved+" 次";
            int five=com.landosol.toolbox.labyrinth.LabyrinthShopScanController.fifthReads.getAndSet(0);
            if(five>0)summary+=" · 其中五区 "+five+" 次";
            String reasons=com.landosol.toolbox.labyrinth.LabyrinthShopScanController.drainFallbacks();
            if(!reasons.isEmpty())summary+=" · 五区复扫 "+reasons;
            int rewinds=com.landosol.toolbox.labyrinth.LabyrinthBattleRosterSearch.confirmedStarts.getAndSet(0);
            if(rewinds>0)summary+=" · 有效效果免回顶 "+rewinds+" 次";
            int single=JoinedRows.corrected.getAndSet(0);
            if(single>0)summary+=" · 角色单页边框纠正 "+single+" 帧";
            com.landosol.toolbox.core.logging.AppLogger.INSTANCE.i("TabletTiming",summary,null);
            Monitor.log(summary);
        });
    }
    DeviceFrame convert(DeviceFrame frame){
        long start=System.nanoTime();
        try{return normalize(frame);}finally{fresh.record("画面适配",start);}
    }
    private DeviceFrame normalize(DeviceFrame frame){
        int w=frame.getWidth(), h=frame.getHeight();
        if(w!=2880||h!=1800)coupon.observe(null,false,frame.getTimestampMillis());
        if(w==1800 && h==2880){
            current=null;
            return new DeviceFrame(1080,1920,Viewport.resize(frame,1080,1920),frame.getTimestampMillis());
        }
        if(w!=2880||h!=1800) {
            current=null;
            throw new IllegalStateException("平板画面尺寸变为 "+w+" × "+h+"，请使用原生分辨率并退出分屏");
        }
        int[] scaled=Viewport.resize(frame,1920,1200);
        if(allowed && !readOnly && Main.app!=null){
            var batch=Main.app.getLabyrinthBatchController().getState().getValue();
            if(batch!=null && batch.getStage()==com.landosol.toolbox.labyrinth.batch.LabyrinthBatchStage.RUNNING_LABYRINTH){
                network.observe(scaled,frame.getTimestampMillis());
                if(network.blocked()){
                    current=null;
                    page=LabyrinthEntryPageState.UNKNOWN;
                    return new DeviceFrame(1920,1080,Viewport.map(scaled,Viewport.Layout.CENTER),frame.getTimestampMillis());
                }
            }
        }
        var selected=viewport.select(scaled);
        page=selected.page().getState();
        current=selected.layout();
        if(page==LabyrinthEntryPageState.SHOP && current==Viewport.Layout.CENTER)
            com.landosol.toolbox.labyrinth.LabyrinthShelfRead.capture(frame.getTimestampMillis(),selected.pixels());
        if(allowed && !readOnly && Main.app!=null)coupon.frame(selected,frame.getTimestampMillis());
        return new DeviceFrame(1920,1080,selected.pixels(),frame.getTimestampMillis());
    }
    public Object capture(Continuation<? super DeviceFrame> k) {
        Object r=fresh.capture(new Continuation<DeviceFrame>(){
            public CoroutineContext getContext(){return k.getContext();}
            public void resumeWith(Object result){
                Object value=result;
                if(result instanceof DeviceFrame frame) {
                    try{ value=convert(frame); }
                    catch(Throwable t){ value=ResultKt.createFailure(t); }
                }
                k.resumeWith(value);
            }
        });
        return r instanceof DeviceFrame f ? convert(f) : r;
    }
    boolean permitted(String p){return !readOnly && allowed && !network.blocked() && p.equals(Main.pkg) && !Main.blocked();}
    static boolean valid(float x,float y){ return x>=0 && y>=0 && x<1920 && y<1080; }
    static TouchResult reject(){return new TouchResult.Rejected("当前画面或权限不允许触控");}
    // Original 2.1.2 sends the exact rect centre. In multi-team boss mode
    // y=182.5 holds team tabs and the seven element filters move to y=313.
    static boolean rosterFilter(float x,float y){
        if(Math.abs(y-180)>1 && Math.abs(y-313)>1)return false;
        return Math.abs(x-145)<=1 || Math.abs(x-1030)<=1 ||
                (x>=292 && x<=878 && Math.abs(x-(293+146*Math.round((x-293)/146)))<=1);
    }
    public Object tap(float x,float y,String p,Continuation<? super TouchResult> k){
        var m=current;
        if(!permitted(p)||m==null||!valid(x,y))return reject();
        if(page==LabyrinthEntryPageState.ADVENTURE ||
                (page==LabyrinthEntryPageState.BATTLE_CHALLENGE&&x>1400&&y>810))
            fresh.pageChanging();
        boolean filter=page==LabyrinthEntryPageState.BATTLE_TEAM_SELECTION &&
                rosterFilter(x,y);
        return fresh.tap(x*1.5f,m.y(y)*1.5f,p,filter,k);
    }
    public Object swipe(float x,float y,float u,float v,long d,long hold,String p,Continuation<? super TouchResult> k){
        var m=current;
        if(!permitted(p)||m==null||!valid(x,y)||!valid(u,v))return reject();
        return fresh.swipe(x*1.5f,m.y(y)*1.5f,u*1.5f,m.y(v)*1.5f,d,hold,p,k);
    }
    public Object back(String p,Continuation<? super TouchResult> k){return permitted(p)?raw.back(p,k):reject();}
    // The desktop engine starts and then closes the old client before verifying the
    // server snapshot. Keep all touches blocked on FAILED_MAX_RETRY during this step.
    boolean canPrepareClient(String p){
        return permitted(p) || (Boolean.getBoolean("dawn.nonBossTrial") &&
            !readOnly && allowed && !Main.cancelled && !network.blocked() && Main.pkg.equals(p) &&
            Main.app!=null && preparingFailure(Main.app.getLabyrinthBatchController().getState().getValue(),
                Main.verifyingResume,Main.app.getLabyrinthBatchController().getVerifyingFailure()));
    }
    static boolean preparingFailure(com.landosol.toolbox.labyrinth.batch.LabyrinthBatchCheckpoint b,
                                    boolean startup,boolean checking){
        if(b==null||b.getCurrentRunOutcome()!=com.landosol.toolbox.labyrinth.batch.LabyrinthRunOutcome.FAILED_MAX_RETRY)return false;
        return switch(b.getStage()){
            case PAUSED -> startup || checking;
            case RECORDING_RESULT -> checking;
            default -> false;
        };
    }
    public Object launch(String p,Continuation<? super Boolean> k){return canPrepareClient(p)?raw.launch(p,k):false;}
    public Object home(Continuation<? super Boolean> k){
        return permitted(Main.pkg) || (canPrepareClient(Main.pkg) && Main.pkg.equals(raw.getForegroundPackage()))
            ?raw.home(k):false;
    }
    public Object forceStop(String p,Continuation<? super Boolean> k){return canPrepareClient(p)?raw.forceStop(p,k):false;}
    public Object isPackageRunning(String p,Continuation<? super Boolean> k){return raw.isPackageRunning(p,k);}
    public StateFlow<DeviceConnectionState> getState(){return raw.getState();}
    public String getForegroundPackage(){return raw.getForegroundPackage();}
    public String getDiscoveryNotice(){return raw.getDiscoveryNotice();}
    public Object discover(Continuation<? super List<DeviceDescriptor>> k){return raw.discover(k);}
    public Object resolveDevice(String s,Continuation<? super DeviceDescriptor> k){return raw.resolveDevice(s,k);}
    public Object connect(String s,TouchMode mode,Continuation<? super Unit> k){return raw.connect(s,readOnly?TouchMode.Compatibility:mode,k);}
    public Object disconnect(Continuation<? super Unit> k){return raw.disconnect(k);}
    public Object queryForeground(Continuation<? super String> k){return raw.queryForeground(k);}
    public Object uiTree(Continuation<? super List<UiNode>> k){return raw.uiTree(k);}
    public void close() throws Exception {allowed=false;fresh.flush();raw.close();}
}
