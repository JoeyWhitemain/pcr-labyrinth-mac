import com.landosol.toolbox.labyrinth.*;
import com.landosol.toolbox.protocol.labyrinth.*;
import java.util.*;

// Independent implementation of the node weights and per-column upper bound
// described in nioehwrs/pcr-labyrinth-auto (Route.kt, RerollJudge.kt).
public final class WeightedRoute {
    // Each Mac worker handles a single task. Other route modes never use this callback.
    public static volatile boolean enabled;
    static final int[] gaps={0,50,200,500};
    private static final int[] weights={0,0,300,1200,400,350,300,100,1900};
    record Path(int score,List<LabyrinthMapNode> nodes) {}
    static int weight(int type){return weights[type];}
    public static RouteSearchResult search(long enter,List<LabyrinthMapNode> nodes,int difficulty,
                                            LabyrinthRoutePolicy policy,Long current){
        var reject=RouteSearchResult.NoRoute.INSTANCE;
        if(policy.getValueAllowance()<0||policy.getValueAllowance()>=gaps.length)return reject;
        Map<Long,LabyrinthMapNode> indexed=new HashMap<>();
        for(var n:nodes){
            if(n.getBlockType()<0||n.getBlockType()>=weights.length||n.getColumn()<1||
                    indexed.put(n.getBlockId(),n)!=null)return reject;
        }
        var cursor=current==null?null:indexed.get(current);
        if(current!=null && cursor==null)return reject;
        var result=new ArrayList<LabyrinthMapNode>();
        int score=0,upper=0;
        for(int area:policy.targetAreas(difficulty)){
            if(cursor!=null&&cursor.getArea()>area)continue;
            int last=nodes.stream().filter(n->n.getArea()==area).mapToInt(LabyrinthMapNode::getColumn).max().orElse(0);
            if(!Objects.equals(policy.lastColumn(area),last))return reject;
            Map<Long,Path> suffix=new HashMap<>();
            Path winner=null;
            for(int col=last;col>=1;col--){
                int bestRaw=-1;
                for(var n:nodes){
                    if(n.getArea()!=area||n.getColumn()!=col)continue;
                    int value=weight(n.getBlockType());
                    bestRaw=Math.max(bestRaw,value);
                    if(cursor!=null && cursor.getArea()==area && cursor.getColumn()==col && n!=cursor)continue;
                    if(col==3 && !policy.acceptsOfficialThirdBlock$core(area,n.getBlockType()))continue;
                    Path best=null;
                    if(col==last){
                        if((area==3||area==5)&&(n.getBlockType()!=8||!policy.bossMatches$core(area,n)))continue;
                        best=new Path(0,List.of());
                    }else for(long id:n.getNextBlockIds()){
                        var tail=suffix.get(id);
                        if(tail!=null&&tail.nodes.getFirst().getColumn()==col+1&&
                                (best==null||tail.score>best.score))best=tail;
                    }
                    if(best==null)continue;
                    var path=new ArrayList<LabyrinthMapNode>();
                    path.add(n);path.addAll(best.nodes);
                    var candidate=new Path(value+best.score,path);
                    suffix.put(n.getBlockId(),candidate);
                    if(col==1 && policy.accepts(path) && (winner==null||candidate.score>winner.score))winner=candidate;
                }
                if(bestRaw<0)return reject;
                upper+=bestRaw;
            }
            if(winner==null)return reject;
            result.addAll(winner.nodes);
            score+=winner.score;
        }
        if(result.isEmpty()||current!=null&&result.stream().noneMatch(n->current.equals(n.getBlockId())))return reject;
        int gap=upper-score;
        int limit=gaps[policy.getValueAllowance()];
        if(current==null&&gap>limit)return reject;
        Monitor.log("加权路线 "+score+" / "+upper+(current==null?"，全图差值 ":"，续跑区域差值 ")+gap+"，共 "+result.size()+" 格");
        return new RouteSearchResult.Found(new LabyrinthRoute(enter,result,null));
    }
}
