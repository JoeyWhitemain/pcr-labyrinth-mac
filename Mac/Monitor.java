import com.landosol.toolbox.desktop.app.*;
import com.landosol.toolbox.labyrinth.batch.*;
import java.util.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;

class Monitor {
    private static volatile String[] sensitive={};
    static void hide(String... values){sensitive=values.clone();}
    static String sanitize(String input){
        for(String secret:sensitive)if(!secret.isEmpty())input=input.replace(secret,"[已隐藏]");
        return com.landosol.toolbox.core.logging.AppLogger.INSTANCE.redact(input);
    }
    static void send(String kind, String text) {
        if(text!=null && !kind.equals("frame"))text=sanitize(text);
        if(text!=null&&!text.isBlank())
            System.out.println(kind+"\t"+text.replace('\n',' ').replace('\r',' ').replace('\t',' '));
    }
    static void log(String text) { send("log",text); }
    // UserLog evicts its oldest normal row at capacity. Its size can remain
    // constant while new actions arrive, so track the last actual row as well.
    static final class LogCursor {
        private int size;
        private UserLogLine previous;
        int take(List<UserLogLine> lines){
            int count=lines.size();
            int start=0;
            if(previous!=null && count>0){
                for(int i=Math.min(size,count)-1;i>=0;i--){
                    var row=lines.get(i);
                    if(row==previous || (row.getTime().equals(previous.getTime()) &&
                        row.getText().equals(previous.getText()) && row.getKind()==previous.getKind())){
                        start=i+1;
                        break;
                    }
                }
            }
            size=count;
            previous=count==0?null:lines.getLast();
            return start;
        }
    }
    final LogCursor cursor=new LogCursor();
    String lastPause="";
    String lastInfo="", lastStage="";
    long lastImage;
    long roleUntil;
    int artFrames;
    long shopExitUntil;
    int exitFrames;
    // Exact ink mask of the two exit questions and the red one-way warning,
    // measured on two independent 2880x1800 frames after the center crop.
    // A translated, animated, refresh or purchase prompt must fail closed.
    static boolean shopExit(int[] p){
        if(p.length!=1920*1080 || (p[744*1920+1080]&0xffffff)!=0x4a8cfe)return false;
        var signature=new java.util.zip.CRC32();
        for(int y=370;y<688;y+=2)for(int x=535;x<1385;x+=2){
            int color=p[1920*y+x], r=color>>16&255,g=color>>8&255,b=color&255;
            signature.update(r<160&&g<160&&b<180?1:r>210&&g<150&&b<140?2:0);
        }
        return signature.getValue()==0xca5eef10L;
    }
    static boolean roleArt(int[] pixels){
        // Blue nameplate on a full-screen role illustration. Coordinates
        // refer to the centre-cropped protocol frame, not tablet input.
        int light=0,dark=0;
        int[][] edge={{638,451},{647,480},{703,513},{774,442},{894,479},{781,513}};
        for(int i=0;i<edge.length;i++){
            int v=pixels[(2*edge[i][1]-60)*1920+2*edge[i][0]];
            int r=(v>>16)&255,g=(v>>8)&255,b=v&255;
            if(i<3 ? !(g>133 && b>170 && b-r>55) : !(b>80 && b-r>44 && b-g>55))return false;
        }
        for(int y=425;y<=517;y+=3)for(int x=615;x<=932;x+=3){
            int v=pixels[(2*y-60)*1920+2*x];
            int r=(v>>16)&255,g=(v>>8)&255,b=v&255;
            if(b>168&&b-r>70&&b-g>45)light++;
            if(b>85&&r<80&&g<65&&b-r>60)dark++;
        }
        return light>390&&dark>420;
    }
    void tick(DesktopAppGraph app) throws Exception {
        if(Main.tablet!=null && Main.tablet.allowed && !Main.tablet.readOnly)Main.tablet.coupon.dispatch(Main.tablet);
        var entries=app.getLog().getLines().getValue();
        for(int index=cursor.take(entries);index<entries.size();index++){
            var entry=entries.get(index);
            log(entry.getText());
            if(entry.getText().startsWith("执行操作：关闭商店："))shopExitUntil=System.nanoTime()+35_000_000_000L;
            if(entry.getText().contains("选择角色："))roleUntil=System.nanoTime()+26_000_000_000L;
        }
        var rec=app.getLabyrinthEntryRecognitionSession().getState().getValue();
        String pause=rec.getRunning()?(rec.getPaused()?"yes":"no"):"off";
        if(!pause.equals(lastPause)){send("pause",pause);lastPause=pause;}
        var batch=app.getLabyrinthBatchController().getState().getValue();
        String info=rec.getRunning()?rec.getMessage():Main.state().getProgress();
        if(info!=null && !info.equals(lastInfo)){send("info",info); lastInfo=info;}
        if(batch!=null) {
            int done=batch.getGoals().stream().mapToInt(LabyrinthBatchGoal::getCompletedCount).sum();
            String stage=batch.getStage()+" "+done+" "+batch.getRunsStarted();
            if(!stage.equals(lastStage)){
                send("batch",stage);
                log(batch.getMessage());
                if(batch.getLastRunSummary()!=null)log("上局得分  "+batch.getLastRunSummary().getScore());
                lastStage=stage;
            }
        }
        var preview=app.getPreview().getValue();
        if(preview!=null && preview.getTimestampMillis()>lastImage+900 && Main.pkg.equals(app.getDevice().getForegroundPackage())){
            lastImage=preview.getTimestampMillis();
            int w=preview.getWidth(),h=preview.getHeight();
            if(w<h)return;
            var result=rec.getLastResult();
            var dialog=result==null?null:result.getShopRefreshDialog();
            if(w==1920&&h==1080&&System.nanoTime()<shopExitUntil&&rec.getRunning()&&!rec.getPaused()
                    &&dialog!=null&&dialog.getKind().name().equals("UNKNOWN")&&dialog.getFee()==null
                    &&!dialog.isErrorPrompt()&&(dialog.getText()==null||dialog.getText().isBlank())
                    &&result.getObservation().getState().name().equals("SHOP_EXIT_CONFIRMATION")
                    &&Main.tablet.current==Viewport.Layout.CENTER&&shopExit(preview.getPixels())){
                if(++exitFrames>=7 && Main.tablet.permitted(Main.pkg)){
                    shopExitUntil=0;
                    Main.<com.landosol.toolbox.desktop.device.TouchResult>await(k->Main.tablet.tap(1176,740,Main.pkg,k));
                    log("商店退出文字识别为空，已按原版关闭决定核对退出提示并点击确认");
                }
            }else exitFrames=0;
            if(w==1920&&h==1080&&System.nanoTime()<roleUntil&&rec.getRunning()&&!rec.getPaused()
                    &&rec.getLastResult()!=null&&rec.getLastResult().getObservation().getState().name().equals("UNKNOWN")
                    &&Main.tablet.current==Viewport.Layout.CENTER&&roleArt(preview.getPixels())){
                if(++artFrames>=2 && Main.tablet.permitted(Main.pkg)){
                    roleUntil=0;
                    Main.<com.landosol.toolbox.desktop.device.TouchResult>await(k->Main.tablet.tap(930,526,Main.pkg,k));
                    log("已核对角色名牌，推进全屏加入动画");
                }
            }else artFrames=0;
            var small=thumbnail(preview.getPixels(),w,h);
            var bytes=new ByteArrayOutputStream();
            ImageIO.write(small,"jpg",bytes);
            send("frame",Base64.getEncoder().encodeToString(bytes.toByteArray()));
        }
    }
    static BufferedImage thumbnail(int[] pixels,int w,int h){
        var small=new BufferedImage(640,640*h/w,BufferedImage.TYPE_INT_RGB);
        if(w==1920 && h==1080){
            // At exactly 3:1 the bilinear sampling points are integer pixel centers.
            int[] dst=((java.awt.image.DataBufferInt)small.getRaster().getDataBuffer()).getData();
            for(int y=1,i=0;y<h;y+=3)for(int x=1;x<w;x+=3)dst[i++]=pixels[y*w+x];
        }else{
            var image=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);
            image.setRGB(0,0,w,h,pixels,0,w);
            var g=small.createGraphics();
            g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(image,0,0,640,640*h/w,null);
            g.dispose();
        }
        return small;
    }
}
