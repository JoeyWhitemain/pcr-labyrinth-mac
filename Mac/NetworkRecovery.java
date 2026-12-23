import com.landosol.toolbox.labyrinth.batch.*;
import java.util.zip.CRC32;
import java.util.*;
import kotlin.Unit;

// No generic "OK" or "return" taps. Check the title, error line and return-to-title
// button independently on the 1920 x 1200 frame before the page classifier runs.
final class NetworkRecovery {
    private volatile boolean blocked;
    private volatile boolean confirmed;
    private long first=-1;
    private int attempts;
    private Long enter;
    static boolean matches(int[] pixels){
        return pixels.length==1920*1200 &&
            ink(pixels,895,326,1025,380,true)==0x026f1275L &&
            ink(pixels,750,540,1170,595,false)==0x387a81bfL &&
            ink(pixels,835,773,1085,830,true)==0x628865f5L;
    }
    static long ink(int[] p,int left,int top,int right,int bottom,boolean light){
        var crc=new CRC32();
        for(int y=top;y<bottom;y++)for(int x=left;x<right;x++){
            int c=p[y*1920+x],r=(c>>16)&255,g=(c>>8)&255;
            crc.update((light?r>215 && g>216:r<145 && g<158)?1:0);
        }
        return crc.getValue();
    }
    synchronized void observe(int[] pixels,long stamp){
        if(confirmed)return;
        blocked=matches(pixels);
        if(!blocked)first=-1;
        else if(first<0)first=stamp;
        else if(stamp>first)confirmed=true;
    }
    boolean blocked(){return blocked;}
    boolean confirmed(){return confirmed;}
    synchronized void reset(){first=-1;confirmed=false;blocked=false;}
    int next(Long current){
        if(!Objects.equals(current,enter)){attempts=0;enter=current;}
        return ++attempts;
    }
    static List<LabyrinthBatchGoal> remaining(LabyrinthBatchCheckpoint c){
        return c.getGoals().subList(c.getActiveGoalIndex(),c.getGoals().size());
    }
    boolean recover(LabyrinthBatchCheckpoint previous,long account)throws Exception{
        var app=Main.app;
        var batch=app.getLabyrinthBatchController();
        Main.tablet.allowed=false;
        Monitor.log("确认游戏网络报错，已阻止地图操作，保留本局");
        Main.<Unit>await(app.stopAll("检测到网络错误，暂停识别")::join);
        Main.checkStop();
        if(!batch.prepareReconnect(previous))return false;
        int attempt=next(previous.getCurrentEnterId());
        if(attempt>3)return false;
        Monitor.log("第 "+attempt+"/3 次断线重连，正在等待网络恢复");
        Thread.sleep(new long[]{0,4000,10000,20000}[attempt]);
        Main.checkStop();
        if(!Main.pkg.equals(Main.<String>await(Main.tablet::queryForeground)))return false;
        reset();
        Main.verifyingResume=true;
        Main.tablet.allowed=true;
        Main.checkStop();
        if(app.startLabyrinthAutoRun(account,remaining(previous)))return true;
        Main.tablet.allowed=false;
        Main.verifyingResume=false;
        return false;
    }
}
