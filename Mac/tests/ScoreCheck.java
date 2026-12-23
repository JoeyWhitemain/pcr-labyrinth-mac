import com.landosol.toolbox.labyrinth.*;
import com.landosol.toolbox.labyrinth.kernel.planning.*;
import com.landosol.toolbox.protocol.labyrinth.*;
import java.util.*;
import java.util.stream.*;
class ScoreCheck {
 static void fifth(ScoreTargetGateConfig config) {
   var gate=new FifthArea();
   java.util.function.Supplier<Double> never=()->{throw new AssertionError("unexpected forecast");};
   if(gate.retain(1,4,50000,70,never)||gate.retain(1,5,51000,70,never)||gate.retain(1,5,50000,0,never)
        ||gate.retain(1,5,50000,70,()->0.6999999)||gate.retain(1,5,50000,70,()->null)
        ||gate.retain(1,5,50000,70,()->Double.NaN)||!gate.retain(1,5,50000,70,()->.7)
        ||!gate.retain(1,5,50000,70,never)||gate.retain(2,5,50000,70,()->.69))
       throw new AssertionError("fifth gate");
   var plan=new PlanningState(5,5,Set.of(),Set.of(),Map.of(),0,true,true,30,50000L,45000L,0,
        Set.of(21),null,50701L,null,null,0,3,Set.of(1,2,3,4),null,null,true,true);
   var last=new LabyrinthMapNode(5,8,1,50801L,8,770531901,List.of(),true);
   var before=new LabyrinthNodeJson(5,7,1,50701L,7,null,List.of(50801L),false);
   var boss=new LabyrinthNodeJson(5,8,1,50801L,8,770531901,List.of(),true);
   var nodes=List.of(before,boss);
   var route=new LabyrinthRouteJson(5151L,3,5,1,true,false,"EITHER",List.of(),List.of(),
       nodes,nodes,50701L,"OFFICIAL_SCORE_DP",0,new LabyrinthCustomNodePlan(),null,50000L,
       Set.of(),Set.of(),Set.of(),Set.of(),new ShopPlanningPolicy(),true);
   var counts=new ScoreCounts(new AreaClears.Count(4),new BlockClears.Count(29),35,30,6,6,1);
   var original=ScoreTargetGateKt.evaluateMidRunScoreTarget(List.of(last),counts,5,50000L,
        plan,null,ScoreSettings.Companion.currentOfficial(),config,null,600000,false,null);
   var chance=FifthArea.forecast(route,50701L,counts,plan,List.of(last),config,null);
   if(!original.getShouldRetire()||chance==null||chance<.7||chance>1 ||
       FifthArea.review(original,route,50701L,counts,plan,List.of(last),config,null)!=null ||
       plan.getTargetScore()!=50000 || FifthArea.lower(plan).getTargetScore()!=49000)
      throw new AssertionError("fifth replay "+original.getHardUpperBound()+" "+chance);
   System.out.println("Fifth-area 49k replay OK: "+original.getHardUpperBound()+" "+chance);
 }
 static void projections(){
   // Fixed route projection, using the original opening model with strict probability screening.
   var path=((RouteSearchResult.Found)PerformanceCheck.match("score",0,null,50000,true)).getRoute().getNodes();
   var route=new ArrayList<LabyrinthMapNode>();
   for(int i=0;i<path.size();i++){
     var n=path.get(i);
     var next=i+1==path.size()?null:path.get(i+1);
     route.add(new LabyrinthMapNode(n.getArea(),n.getColumn(),n.getRow(),n.getBlockId(),n.getBlockType(),n.getQuestId(),next==null?List.of():List.of(next.getBlockId()),next==null||n.getArea()!=next.getArea()));
   }
   var graph=RouteGraphKt.toPlanningRouteGraph(route);
   var enhance=IntStream.rangeClosed(1,41).boxed().collect(Collectors.toSet());
   var config=new ScoreTargetGateConfig(0,.01,.02,.995,.98,.99,.995,.98,.99,true,new ShopPlanningPolicy(),1,90);
   fifth(config);
   for(int target:new int[]{48000,50000,51000,52000}){
     var result=ScoreTargetGateKt.evaluateOpeningScoreTarget(graph,5,target,ScoreSettings.Companion.currentOfficial(),3,enhance,config,600000,null);
     if(result.getShouldRetire()!=(target==52000))throw new AssertionError(result.getGate());
     System.out.println("Offline estimate "+result.getGate().getReason());
   }
 }
}
