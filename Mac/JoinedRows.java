import com.landosol.toolbox.vision.PixelImage;
import java.util.concurrent.atomic.AtomicInteger;

public final class JoinedRows {
    static final AtomicInteger corrected=new AtomicInteger();
    // The tablet's single reward card has a one-pixel grey edge near x=1387.
    // The upstream detector accepts a single vertical line as a scroll thumb.
    // Veto only this short edge when the complete space below the portrait is blank.
    public static boolean keep(boolean thumb,PixelImage f){
        if(!thumb||f.getWidth()!=1920||f.getHeight()!=1080)return thumb;
        int portrait=0, edge=0;
        for(int y=350;y<437;y+=3)for(int x=532;x<618;x+=3)
            if(dark(f.get(x,y),180))portrait++;
        if(portrait<250)return true;
        for(int y=350;y<440;y++){
            for(int x=1370;x<=1384;x++)if(dark(f.get(x,y),198))return true;
            boolean found=false;
            for(int x=1386;x<=1388;x++)if(dark(f.get(x,y),201))found=true;
            if(found)edge++;
        }
        if(edge<45)return true;
        for(int y=484;y<803;y+=2)for(int x=520;x<1400;x+=3)
            if(dark(f.get(x,y),215))return true;
        // Preserve a measured rail, a wider thumb, or a cue outside this card.
        for(int y=265;y<855;y++)for(int x=1370;x<=1420;x++){
            if(y>=322&&y<=465&&x<=1389)continue;
            if(dark(f.get(x,y),198))return true;
        }
        corrected.incrementAndGet();
        return false;
    }
    private static boolean dark(int p,int threshold){
        return (p>>16&255)<threshold||(p>>8&255)<threshold||(p&255)<threshold;
    }
}
