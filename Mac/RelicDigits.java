import com.landosol.toolbox.labyrinth.vision.*;
import com.landosol.toolbox.vision.NativeBitmap;
import java.util.*;

// Only the small counters on the native tablet map. Reward cards and shop
// titles use different fonts and remain on the original recognition paths.
public final class RelicDigits {
    private static final int[] UNITS={393,478,562,647,731};
    public static List<EntryReferenceRect> rects(String field){
        var out=new ArrayList<EntryReferenceRect>();
        for(int x:UNITS)out.add(switch(field){
            case "SLOT_RECTS" -> new EntryReferenceRect(x-80,930,82,110);
            case "OCR_DIGIT_RECTS" -> new EntryReferenceRect(x-22,977,34,29);
            case "TEMPLATE_DIGIT_RECTS" -> new EntryReferenceRect(x-14,976,29,33);
            default -> throw new IllegalArgumentException(field);
        });
        return List.copyOf(out);
    }
    // A newly discovered slot has no old OCR to evict. Changing the mark of
    // an existing slot must still invalidate the scheduler in the resolver.
    public static Object record(Map<String,String> marks,Object slot,Object label){
        String old=marks.put((String)slot,(String)label);
        return old==null?label:old;
    }
    static boolean ink(NativeBitmap b,int x,int y){
        int p=b.getPixel(x,y);
        return (p>>16&255)>175 && (p>>8&255)>175 && (p&255)>175;
    }
    private static int luma(NativeBitmap b,int x,int y){
        int p=b.getPixel(x,y);
        return ((p>>16&255)*3+(p>>8&255)*6+(p&255))/10;
    }
    // Relative contrast also works with antialiasing, unlike requiring
    // a near-black edge on each side of a narrow white stroke.
    private static boolean stroke(NativeBitmap b,int x,int y){
        if(!ink(b,x,y))return false;
        int limit=luma(b,x,y)-70;
        boolean left=false,right=false;
        for(int d=2;d<=6;d++){
            left|=luma(b,x-d,y)<=limit;
            right|=luma(b,x+d,y)<=limit;
        }
        return left&&right;
    }
    // In this font 4 has two light strokes separated by a dark valley
    // above its crossbar. A 1 or 2 cannot have that shape. Reject a weak
    // early template reading instead of guessing the replacement value.
    private static boolean splitStroke(NativeBitmap b,int x,int y){
        int valley=Math.min(luma(b,x-2,y),luma(b,x-1,y));
        int limit=Math.max(126,valley+46);
        boolean left=false,right=false;
        for(int dx=-7;dx<=-4;dx++)left|=pale(b,x+dx,y,limit);
        for(int dx=1;dx<=4;dx++)right|=pale(b,x+dx,y,limit);
        return left&&right;
    }
    private static boolean pale(NativeBitmap b,int x,int y,int threshold){
        int p=b.getPixel(x,y);
        return Math.min(p>>16&255,Math.min(p>>8&255,p&255))>=threshold;
    }
    // Refuse a spurious tens digit from a badge edge, or a units-only
    // template on a clearly two-digit counter. Never manufacture evidence.
    public static Integer check(Integer n,NativeBitmap bitmap,EntryPixelRect roi){
        if(n==null||bitmap.getWidth()!=1920||bitmap.getHeight()!=1080)return n;
        int rows=0;
        for(int y=roi.getTop()+5;y<roi.getTop()+23;y++){
            for(int x=roi.getLeft()+4;x<roi.getLeft()+14;x++){
                if(stroke(bitmap,x,y)){rows++;break;}
            }
        }
        if(n>=10 ? rows<4 : rows>=8)return null;
        if(n==1||n==2){
            int split=0;
            for(int y=roi.getTop()+13;y<=roi.getTop()+17;y++)
                if(splitStroke(bitmap,roi.getLeft()+22,y))split++;
            if(split>=3)return null;
        }
        return n;
    }
}
