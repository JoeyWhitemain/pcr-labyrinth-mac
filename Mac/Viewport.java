import java.util.*;
import java.awt.*;
import java.awt.image.*;
import java.io.File;
import javax.imageio.ImageIO;
import com.landosol.toolbox.desktop.device.*;
import com.landosol.toolbox.labyrinth.vision.*;
import com.landosol.toolbox.vision.PixelImage;
import com.landosol.toolbox.core.AppContext;

final class Viewport {
    // Horizontal scale is shared. Centered dialogs and controls pinned to the
    // screen edges use different vertical anchors in the Android tablet layout.
    enum Layout {
        CENTER, EDGES, HEADER, MAP;
        float y(float y) {
            return switch(this) {
                case CENTER -> y+60;
                case EDGES -> y<185?y:y<285?y+0.6f*(y-185):y<795?y+60:y<895?y+60+0.6f*(y-795):y+120;
                case HEADER -> y<140?y:y<240?y+0.6f*(y-140):y+60;
                // Map nodes keep a fixed scale even on 16:10. Confine both
                // transitions to the gaps next to the title and footer.
                case MAP -> y<100?y:y<140?y+1.5f*(y-100):y<885?y+60:y<925?y+60+1.5f*(y-885):y+120;
            };
        }
    }
    final LabyrinthEntryTemplateSet templates;
    final GradientTemplateMatcher matcher=new GradientTemplateMatcher();
    final LabyrinthEntryPageClassifier classifier=new LabyrinthEntryPageClassifier();
    private final LabyrinthBattleFailureDetector defeat=new LabyrinthBattleFailureDetector();
    private final LabyrinthBattleEndConfirmationDetector endDialog=new LabyrinthBattleEndConfirmationDetector();
    // Reuse the engine's report, title, retry, overlay and victory vetoes.
    // Only choose the crop here. All actions remain owned by the combat planner.
    LabyrinthBattleFailureObservation failure(int[] pixels,LabyrinthEntryPageObservation page){
        var result=LabyrinthEntryFrameProcessorKt.resolveLabyrinthBattleFailureAndEndConfirmation(
            new PixelImage(1920,1080,pixels),page,page.getAnchorScores(),defeat,endDialog);
        return result.getSecond()==null ? result.getFirst() : null;
    }
    record Choice(Layout layout,int[] pixels,LabyrinthEntryPageObservation page) {}
    private LabyrinthBattleFailureLayout previousFailure;
    Choice select(int[] scaled){
        var last=previousFailure;
        previousFailure=null;
        var center=map(scaled,Layout.CENTER);
        var page=classify(center);
        if(page.getState()!=LabyrinthEntryPageState.UNKNOWN)
            return new Choice(Layout.CENTER,center,page);
        var edges=map(scaled,Layout.EDGES);
        var alternate=classify(edges);
        // The original session resolves this overlay only in boss combat
        // context. Keep its footer visible even when the page is UNKNOWN.
        if(alternate.getAnchorScores().get("battle.result.boss_summary.next_button")>=0.68)
            return new Choice(Layout.EDGES,edges,alternate);
        if(alternate.getState()==LabyrinthEntryPageState.NODE_SELECTION){
            var board=map(scaled,Layout.MAP);
            var checked=classify(board);
            if(checked.getState()==alternate.getState())return new Choice(Layout.MAP,board,checked);
        }
        if(alternate.getState()!=LabyrinthEntryPageState.UNKNOWN)
            return new Choice(Layout.EDGES,edges,alternate);
        // When both anchor classifiers say UNKNOWN, a failed battle may
        // still have a pinned damage report at the top and retry at the bottom.
        var candidate=failure(edges,alternate);
        if(candidate!=null){
            // A victory animation can resemble failure for a single frame.
            previousFailure=candidate.getLayout();
            if(last==previousFailure)return new Choice(Layout.EDGES,edges,alternate);
        }
        if(page.getAnchorScores().get("entry.adventure.labyrinth")>=0.45 &&
            alternate.getAnchorScores().get("entry.adventure.header_standard")>=0.45){
            var header=map(scaled,Layout.HEADER);
            var hybrid=classify(header);
            if(hybrid.getState()==LabyrinthEntryPageState.ADVENTURE)
                return new Choice(Layout.HEADER,header,hybrid);
        }
        return new Choice(Layout.CENTER,center,page);
    }
    Viewport(AppContext context){
        templates=new LabyrinthEntryTemplateLoader(context).load();
        // The second notice has an event banner instead of the calendar tabs.
        // Limit the shared reference to its invariant blue title and ornaments.
        var title=templates.get("entry.announcement.header");
        Arrays.fill(title.getPixels(),title.getWidth()*(title.getHeight()*45/100),title.getPixels().length,0);
    }
    static int[] resize(DeviceFrame frame, int w, int h) {
        // Exactly 3:2 downsampling. A destination pixel samples at .25
        // or .75 of a source interval. No full-size copy or Graphics2D
        // surface. All NativeBitmap OCR crops need opaque ARGB pixels.
        if(frame.getWidth()==w*3/2 && frame.getHeight()==h*3/2 && ((w|h)&1)==0){
            int stride=frame.getWidth(), dst=0;
            int[] src=frame.getPixels(), out=new int[w*h];
            for(int y=0;y<h;y+=2){
                int at=y/2*3*stride;
                for(int x=0;x<w;x+=2,at+=3,dst+=2){
                    int a=src[at], b=src[at+1], c=src[at+2];
                    int d=src[at+stride], e=src[at+stride+1], f=src[at+stride+2];
                    int g=src[at+2*stride], i=src[at+2*stride+1], j=src[at+2*stride+2];
                    out[dst]=bilinear(a,b,d,e);
                    out[dst+1]=bilinear(c,b,f,e);
                    out[dst+w]=bilinear(g,i,d,e);
                    out[dst+w+1]=bilinear(j,i,f,e);
                }
                dst+=w;
            }
            return out;
        }
        var src=new BufferedImage(frame.getWidth(),frame.getHeight(),BufferedImage.TYPE_INT_RGB);
        src.setRGB(0,0,frame.getWidth(),frame.getHeight(),frame.getPixels(),0,frame.getWidth());
        var dst=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);
        Graphics2D g=dst.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(src,0,0,w,h,null);
        g.dispose();
        int[] pixels=((DataBufferInt)dst.getRaster().getDataBuffer()).getData();
        for(int n=0;n<pixels.length;n++)pixels[n]|=0xff000000;
        return pixels;
    }
    private static int bilinear(int a,int b,int c,int d){
        final int rb=0xff00ff, g=0xff00;
        int redBlue=(a&rb)*9+((b&rb)+(c&rb))*3+(d&rb)+0x80008;
        int green=(a&g)*9+((b&g)+(c&g))*3+(d&g)+0x800;
        return 0xff000000|((redBlue>>>4)&rb)|((green>>>4)&g);
    }
    static int[] map(int[] src, Layout layout){
        int[] dst=new int[1920*1080];
        for(int y=0;y<1080;y++)
            System.arraycopy(src,Math.round(layout.y(y))*1920,dst,y*1920,1920);
        return dst;
    }
    LabyrinthEntryPageObservation classify(int[] pixels) {
        var frame=new PixelImage(1920,1080,pixels);
        var matches=LabyrinthEntryFrameProcessorKt.measureLabyrinthEntryAnchors(frame,templates,matcher,null);
        var scores=new HashMap<String,Double>();
        matches.forEach((k,v)->{if(v!=null)scores.put(k,v.getScore());});
        return classifier.classify(new LabyrinthAnchorScores(scores));
    }
    void replay(String path) throws Exception {
        var f=ImageIO.read(new File(path));
        int w=f.getWidth(),h=f.getHeight();
        var frame=new DeviceFrame(w,h,f.getRGB(0,0,w,h,null,0,w),0);
        var src=resize(frame,1920,1200);
        var choice=select(src);
        System.out.println(choice.layout()+" "+choice.page().getState()+" "+choice.page().getConfidence());
        if(choice.page().getState()==LabyrinthEntryPageState.UNKNOWN) throw new AssertionError("未识别");
    }
}
