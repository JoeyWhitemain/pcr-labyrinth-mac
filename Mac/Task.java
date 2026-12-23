import java.util.*;
import com.landosol.toolbox.labyrinth.*;
import com.landosol.toolbox.labyrinth.batch.*;

record Task(List<LabyrinthBatchGoal> goals, LabyrinthRerollSettings settings, boolean weighted) {
    static Task parse(String[] args) {
        int difficulty=Integer.parseInt(args[4]);
        var route=switch(args[5]){
            case "score" -> LabyrinthRouteEvaluationMode.OFFICIAL_SCORE_DP;
            case "value","weighted" -> LabyrinthRouteEvaluationMode.VALUE_ROUTE;
            case "classic" -> LabyrinthRouteEvaluationMode.LEGACY_TEMPLATE;
            default -> throw new IllegalArgumentException("未知筛图模式");
        };
        int allowance=Integer.parseInt(args[6]);
        String attempts=args[7];
        long target=Long.parseLong(args[8]);
        var mode=LabyrinthBatchGoalMode.valueOf(args[9]);
        List<LabyrinthBatchGoal> goals=new ArrayList<>();
        String[] counts=args[10].split(",",-1);
        if(counts.length!=10) throw new IllegalArgumentException("公会列表不完整");
        for(int i=0;i<10;i++){
            int n=Integer.parseInt(counts[i]);
            if(n<0||n>999) throw new IllegalArgumentException("每个公会次数应为 0 至 999");
            if(n>0) goals.add(new LabyrinthBatchGoal(i+1,n,mode,0,0));
        }
        if(goals.isEmpty()) throw new IllegalArgumentException("至少设置一个公会的次数");
        var defaults=new LabyrinthRerollSettings();
        var settings=new LabyrinthRerollSettings(goals.getFirst().getGuildId(),difficulty,true,
            route,
            allowance,args.length>12?LabyrinthThirdBlockChoice.valueOf(args[12]):defaults.getThirdBlockChoice(),
            args.length>13 && args[13].equals("all")?Set.of():defaults.getArea3BossIds(),
            args[11].equals("easy")?Set.of(310103,301701,319401):Set.of(),
            attempts,false,true,defaults.getCustomNodePlan(),target,target>0 && args.length>15 && args[15].equals("probability"));
        String problem=settings.validationError();
        if(problem!=null)throw new IllegalArgumentException(problem);
        return new Task(goals,settings,args[5].equals("weighted"));
    }
}
