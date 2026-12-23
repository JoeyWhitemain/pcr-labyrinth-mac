import com.landosol.toolbox.automation.session.*;
import com.landosol.toolbox.labyrinth.batch.LabyrinthBatchStage;
import com.landosol.toolbox.labyrinth.vision.LabyrinthEntryPageState;
import com.landosol.toolbox.desktop.device.TouchResult;

// 4399 cold-start coupon overlay. No screen taps, web interaction or acceptance actions.
// Samples measured in the 352x198 retained preview, normalized to 1920x1080 CENTER.
final class ChannelCoupon {
    private long first,last;
    private int count;
    private boolean sent;
    private Object launch;

    record Color(int y,int cb,int cr) {}
    static Color sample(int[] p,int x,int y,int w,int h) {
        int r=0,g=0,b=0,n=0;
        int left=(x*1920+176)/352, top=(y*1080+99)/198;
        int right=((x+w)*1920+176)/352, bottom=((y+h)*1080+99)/198;
        for(int j=top;j<bottom;j+=2)for(int i=left;i<right;i+=2){
            int c=p[j*1920+i];
            r+=c>>16&255;g+=c>>8&255;b+=c&255;n++;
        }
        int luma=(299*r+587*g+114*b)/(1000*n);
        return new Color(luma,128+(b/n-luma)*564/1000,128+(r/n-luma)*713/1000);
    }

    static boolean matches(int[] p,double logo,double prompt){
        if(p.length!=1920*1080 || !(logo>=.24 && prompt>=.24))return false;
        if(sample(p,127,82,8,34).y>110 || sample(p,217,82,8,34).y>110 ||
            sample(p,145,142,62,6).y>120)return false;
        var header=sample(p,141,62,43,11);
        var button=sample(p,145,125,62,9);
        if(header.y<169 || header.y>245 || header.cr>123 ||
            button.y<112 || button.y>199 || button.cr>105 || button.cb-button.cr<13)return false;
        // Each of the six coupons has an orange value above a near-white footer.
        for(int x:new int[]{143,167,190})for(int y:new int[]{76,99}){
            var value=sample(p,x,y,18,8);
            var footer=sample(p,x,y+8,18,11);
            if(value.y<177 || value.y>244 || value.cr-value.cb<14 || value.cb>121 ||
               footer.y<209 || footer.y-value.y<4 || footer.cb<105 || footer.cr>148)return false;
        }
        return true;
    }

    synchronized void observe(Object run,boolean matched,long stamp){
        if(launch!=run){launch=run;sent=false;count=0;}
        if(!matched){count=0;return;}
        if(count!=0 && stamp<=last)return;
        if(count==0 || stamp-last>1600){first=stamp;count=0;}
        last=stamp;count++;
    }
    synchronized boolean take(Object run,long now){
        if(run==null || launch!=run || sent || count<3 || last-first<650 ||
           now<last || now-last>900)return false;
        sent=true;
        return true;
    }
    private static boolean waiting(){
        var state=Main.app.getGameSessionResetWorkflow().getState().getValue();
        return state.getRunning() && !state.getPaused() && state.getActionCount()==0 &&
            state.getStage()==GameSessionResetStage.WAITING_LOGIN && state.getLastBlock()==SessionBlockKind.NONE;
    }
    void frame(Viewport.Choice frame,long stamp){
        var batch=Main.app.getLabyrinthBatchController().getState().getValue();
        if(batch==null || batch.getStage()!=LabyrinthBatchStage.INVALIDATING_OLD_CLIENT_SESSION ||
            frame.layout()!=Viewport.Layout.CENTER || frame.page().getState()!=LabyrinthEntryPageState.UNKNOWN || !waiting()){
            observe(batch,false,stamp);
            return;
        }
        var scores=frame.page().getAnchorScores();
        observe(batch,matches(frame.pixels(),scores.get("entry.title.logo"),scores.get("entry.title.tap_prompt")),stamp);
    }
    void dispatch(Tablet tablet)throws Exception{
        var batch=Main.app.getLabyrinthBatchController().getState().getValue();
        if(batch==null || batch.getStage()!=LabyrinthBatchStage.INVALIDATING_OLD_CLIENT_SESSION ||
            !tablet.permitted(Main.pkg) || !waiting() || !Main.pkg.equals(tablet.getForegroundPackage()) ||
            tablet.page!=LabyrinthEntryPageState.UNKNOWN || !take(batch,System.currentTimeMillis()))return;
        // DeviceService.back additionally verifies the device lease and foreground package.
        var result=Main.<TouchResult>await(k->tablet.back(Main.pkg,k));
        String message=result instanceof TouchResult.Completed ?
            "识别到 4399 六格优惠券弹窗，已发送一次系统返回，等待标题页复核" :
            "优惠券弹窗返回未执行，等待标题页，不重复发送";
        com.landosol.toolbox.core.logging.AppLogger.INSTANCE.i("ChannelCoupon",message,null);
        Monitor.log(message);
    }
}
