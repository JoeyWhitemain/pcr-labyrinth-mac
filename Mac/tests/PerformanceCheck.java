import com.landosol.toolbox.desktop.device.*;
import com.landosol.toolbox.labyrinth.*;
import com.landosol.toolbox.labyrinth.kernel.planning.ShopPlanningPolicy;
import com.landosol.toolbox.protocol.labyrinth.*;
import com.landosol.toolbox.vision.NativeBitmap;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;

public class PerformanceCheck {
    static final List<LabyrinthMapNode> map=new ArrayList<>();
    static RouteSearchResult match(String mode,int gap,Long cursor,int target,boolean strict){
        var task=Task.parse(new String[]{"","","","","5",mode,""+gap,"100",""+target,"CLEARS",
            "0,0,1,0,0,0,0,0,0,0","all","EITHER","easy","keep",strict?"probability":"ceiling"});
        WeightedRoute.enabled=task.weighted();
        var policy=task.settings().toConfig(1L,new ShopPlanningPolicy()).getRoutePolicy();
        if(policy.getStrictProbabilityScreening()!=strict || policy.getTargetScore()!=target)throw new AssertionError();
        return new LabyrinthOpeningRouteMatcher().search(1L,map,5,policy,cursor,3,
                IntStream.rangeClosed(1,41).boxed().collect(Collectors.toSet()),null,600000);
    }
    static void checkRoute(RouteSearchResult result){
        if(!(result instanceof RouteSearchResult.Found f))throw new AssertionError(result);
        var nodes=f.getRoute().getNodes();
        String types=nodes.stream().map(n->""+n.getBlockType()).collect(Collectors.joining());
        if(!types.equals("124246142734612553781635236712536378") ||
                nodes.stream().mapToInt(n->WeightedRoute.weight(n.getBlockType())).sum()!=17700)throw new AssertionError(types);
        for(int i=1;i<nodes.size();i++){
            var prev=nodes.get(i-1);
            if(!prev.getNextBlockIds().contains(nodes.get(i).getBlockId()))throw new AssertionError("broken path "+i);
        }
    }
    static void routes()throws Exception{
        // Synthetic five-area chain with an extra dead end in area 4.
        // The best per-column sum exceeds the reachable path by 100.
        String[] areas={"124246","1427346","1255378","16352367","12536378"};
        for (int a=1; a<=areas.length; a++) {
            String types=areas[a-1];
            for(int c=1;c<=types.length();c++){
                long id=a*10000L+c*100L+1;
                boolean last=c==types.length();
                Integer quest=null;
                if(last && a==3)quest=770331801;
                if(last && a==5)quest=770531901;
                List<Long> next=last ? (a==5?List.of():List.of((a+1)*10000L+101)) :
                    (id==40101L?List.of(id+100,id+101):List.of(id+100));
                map.add(new LabyrinthMapNode(a,c,1,id,types.charAt(c-1)-'0',quest,next,last));
            }
        }
        map.add(new LabyrinthMapNode(4,2,2,40202L,4,null,List.of(),false));
        for(int limit=0;limit<2;limit++)if(!(match("weighted",limit,null,0,false) instanceof RouteSearchResult.NoRoute))
            throw new AssertionError("accepted gap 100");
        checkRoute(match("weighted",3,null,0,false));
        if(!(match("weighted",0,50301L,0,false) instanceof RouteSearchResult.Found resumed) ||
            resumed.getRoute().getNodes().stream().noneMatch(n->n.getBlockId()==50301L))throw new AssertionError("lost cursor");
        checkRoute(match("score",0,null,0,false));
        for(boolean strict:new boolean[]{false,true})checkRoute(match("score",0,null,50000,strict));
        if(!(match("score",0,null,200000,false) instanceof RouteSearchResult.Rejected))
            throw new AssertionError("impossible score accepted");
        System.out.println("Offline routes 37 nodes, gap 100, resume, score thresholds passed");
    }
    static void pixels(String path)throws Exception{
        byte[] png=Files.readAllBytes(Path.of(path));
        FastPng.enabled=false;
        var ref=ScreenCapturer.Companion.decodePng(png,1L);
        FastPng.enabled=true;
        var actual=ScreenCapturer.Companion.decodePng(png,42L);
        if(!FastPng.enabled||FastPng.decode(png,1L)==null||FastPng.decode(Arrays.copyOf(png,png.length-1),1L)!=null||
            !Arrays.equals(ref.getPixels(),actual.getPixels())||actual.getTimestampMillis()!=42L)throw new AssertionError(path);
        int[] scaled=Viewport.resize(actual,1920,1200);
        if(Arrays.stream(scaled).anyMatch(x->(x>>>24)!=255))throw new AssertionError("transparent");
        boolean network=path.contains("断线提示")||path.contains("r13-map2")||path.contains("r13-recheck");
        var recovery=new NetworkRecovery();
        recovery.observe(scaled,1);
        if(recovery.blocked()!=network||recovery.confirmed())throw new AssertionError("first frame "+path);
        recovery.observe(scaled,1);
        if(recovery.confirmed())throw new AssertionError("cached frame");
        recovery.observe(scaled,2);
        if(recovery.confirmed()!=network)throw new AssertionError("network "+path);
        recovery.reset();
        if(recovery.blocked()||recovery.confirmed())throw new AssertionError("reset");
        int[] frame=Viewport.map(scaled,Viewport.Layout.CENTER);
        if(ChannelCoupon.matches(frame,.45,.45))throw new AssertionError("unexpected coupon "+path);
        var preview=Monitor.thumbnail(frame,1920,1080);
        for(int y=0;y<360;y++)for(int x=0;x<640;x++)
            if(preview.getRGB(x,y)!=frame[(y*3+1)*1920+x*3+1])throw new AssertionError("preview");
        if(path.contains("exit306")!=Monitor.shopExit(frame))throw new AssertionError("shop exit mask "+path);
        System.out.println("Offline image and preview passed "+path);
    }
    public static void main(String[] args)throws Exception{
        routes();
        CouponCheck.test();
        ScoreCheck.projections();
        int[] input=new int[9];
        Arrays.fill(input,0x33aaff);
        var source=new DeviceFrame(3,3,input,0L);
        for(int size:new int[]{2,4}){
            var scaled=Viewport.resize(source,size,size);
            var image=NativeBitmap.Companion.create(scaled,size,size);
            var zoom=NativeBitmap.Companion.createScaled(image,8,8,false);
            int[] argb=new int[64];
            zoom.getPixels(argb,0,8,0,0,8,8);
            if(Arrays.stream(argb).anyMatch(x->x!=0xff33aaff))throw new AssertionError("OCR crop");
        }
        for(String file:args)pixels(file);
    }
}
