import com.landosol.toolbox.labyrinth.*;
import com.landosol.toolbox.labyrinth.vision.*;
import java.util.*;
import java.lang.reflect.Method;
import static com.landosol.toolbox.labyrinth.LabyrinthBattleRosterSearchDecision.*;

class RosterCheck {
    static final List<String> EFFECT=List.of("__effective-effect-scan__");
    static LabyrinthBattleTeamObservation view(String mode){
        boolean boss=mode.equals("boss"),single=mode.equals("single")||mode.equals("ambiguous");
        int top=boss?377:235,height=boss?349:500,gap=mode.equals("middle")?44:12;
        var track=new EntryPixelRect(1825,top,28,height);
        var bar=new LabyrinthBattleScrollbarObservation(track,mode.equals("missing")?null:
            new EntryPixelRect(1825,top+gap,28,height-(single?20:108)),!mode.equals("missing"),
            !single,single?0.0:gap/108.0,mode.equals("single"));
        var match=new LabyrinthBattleCharacterMatch("slot",mode.equals("changed")?"2":"1","A",null,
            mode.equals("unsafe")?.6:.97,new EntryPixelRect(90,mode.equals("clipped")?211:boss?375:243,195,195),
            false,true,.9,null,null,null,null,List.of());
        return new LabyrinthBattleTeamObservation(mode.equals("all")?LabyrinthBattleElementFilter.ALL:
            LabyrinthBattleElementFilter.EFFECTIVE_EFFECT,List.of(),List.of(match),List.of(),bar,
            LabyrinthBattleTeamRecognitionState.STABLE,1L,boss?1:null,List.of());
    }
    public static void main(String[] args)throws Exception{
        Method observe=LabyrinthBattleRosterSearch.class.getMethod("observe-UotkPeo",long.class,
            LabyrinthBattleTeamObservation.class,List.class,long.class);
        for(String mode:List.of("boss","normal","single")){
            var search=new LabyrinthBattleRosterSearch();
            if(observe.invoke(search,1L,view(mode),EFFECT,100L)!=WAIT_FOR_SETTLE ||
                observe.invoke(search,1L,view(mode),EFFECT,530L)!=(mode.equals("single")?EXHAUSTED:NEXT_PAGE))
                throw new AssertionError(mode);
        }
        for(String mode:List.of("missing","unsafe","clipped","middle","all","ambiguous","changed","late","stale","ordinary","reset","session")){
            var search=new LabyrinthBattleRosterSearch();
            observe.invoke(search,1L,view("normal"),EFFECT,100L);
            if(mode.equals("reset"))search.reset();
            Object decision=observe.invoke(search,mode.equals("session")?2L:1L,view(mode),
                mode.equals("ordinary")?List.of("1"):EFFECT,mode.equals("stale")?100L:mode.equals("late")?3000L:530L);
            if(decision==EXHAUSTED || decision==NEXT_PAGE)throw new AssertionError(mode);
        }
        if(LabyrinthBattleRosterSearch.confirmedStarts.get()!=3)throw new AssertionError();
        System.out.println("Roster checks OK: 3 confirmed starts, 12 fallbacks");
    }
}
