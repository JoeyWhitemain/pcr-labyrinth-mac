import com.landosol.toolbox.labyrinth.*;
import com.landosol.toolbox.labyrinth.kernel.planning.*;
import com.landosol.toolbox.protocol.labyrinth.LabyrinthMapNode;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.Supplier;

// Called only at the last live mid-run retirement decision, after the score lock is released.
public final class FifthArea {
    static final long FALLBACK=49_000;
    static final int threshold=Integer.getInteger("dawn.fifthPercent",70);
    static final FifthArea current=new FifthArea();
    private long protectedId=-1;
    private String message;

    synchronized boolean retain(long id,int area,long target,int percent,Supplier<Double> forecast){
        message=null;
        if(id<=0||area!=5||target!=50000||percent<1||percent>100)return false;
        if(protectedId==id)return true;
        Double probability=forecast.get();
        boolean valid=probability!=null&&Double.isFinite(probability)&&probability>=0&&probability<=1;
        boolean keep=valid&&probability>=percent/100.0;
        if(keep)protectedId=id;
        message="第五区保护复核 · 49,000 分达标概率 "+(valid?ScoreTargetGateKt.formatReachProbability(probability):"未算出")+
                " · 门槛 "+percent+"% · "+(keep?"本局保留至结算":"按原规则撤退");
        return keep;
    }

    static PlanningState lower(PlanningState s){
        return s.copy(s.getDifficulty(),s.getCurrentArea(),s.getOwnedCharacterIds(),s.getRelicIds(),
            s.getMarkStacks(),s.getRemainingShops(),s.getEnhanceNode21(),s.getReviveAvailable(),
            s.getAlphaRupee(),FALLBACK,s.getConfirmedPts(),s.getScoreRemainder(),s.getEnhanceNodeIds(),
            s.getWalletEvidence(),s.getCursorBlockId(),s.getOpenShop(),s.getPendingEventId(),s.getReviveUsed(),
            s.getGuildId(),s.getConfirmedAreaIds(),s.getCheckCancelled(),s.getRemainingPolicy(),
            s.getOpeningRandomRelicObserved(),s.getConcreteAssets());
    }

    static Double forecast(LabyrinthRouteJson route,Long node,ScoreCounts counts,PlanningState state,
            List<LabyrinthMapNode> remaining,ScoreTargetGateConfig config,BattlePassEstimator estimator){
        var planning=lower(state);
        var settings=ScoreSettings.Companion.currentOfficial();
        long started=System.nanoTime();
        kotlin.jvm.functions.Function0<kotlin.Unit> check=()->{
            if(Thread.currentThread().isInterrupted())throw new CancellationException();
            if(System.nanoTime()-started>3_000_000_000L)throw new Deadline();
            return kotlin.Unit.INSTANCE;
        };
        ScoreTargetEvaluation retry=null;
        try{
            if(route.getEvaluationMode$core()==LabyrinthRouteEvaluationMode.OFFICIAL_SCORE_DP &&
                    !route.getAllNodes().isEmpty() && node!=null)
                retry=ScoreTargetGateKt.evaluateMidRunScoreTargetOnDag(route.toFullMap(),node,counts,route.getDifficulty(),
                    FALLBACK,planning,estimator,new HashSet<>(route.getArea3BossIds()),new HashSet<>(route.getArea5BossIds()),
                    settings,config,null,600_000,false,check);
            if(retry==null)retry=ScoreTargetGateKt.evaluateMidRunScoreTarget(remaining,counts,route.getDifficulty(),
                    FALLBACK,planning,estimator,settings,config,null,600_000,false,check);
            check.invoke();
        }catch(Deadline timeout){return null;}
        return retry.getTargetScore()==FALLBACK&&retry.getHardUpperBound()>=FALLBACK?retry.getProbReachTarget():0.0;
    }
    private static final class Deadline extends RuntimeException {}

    public static ScoreTargetEvaluation review(ScoreTargetEvaluation original,LabyrinthRouteJson route,Long node,
            ScoreCounts counts,PlanningState state,List<LabyrinthMapNode> remaining,ScoreTargetGateConfig config,
            BattlePassEstimator estimator){
        if(original==null || !original.getShouldRetire() || original.getStage()!=ScoreTargetStage.MID_RUN ||
                original.getTargetScore()!=50000 || state.getTargetScore()!=50000 || state.getCurrentArea()!=5)
            return original;
        boolean keep=current.retain(route.getEnterId(),5,original.getTargetScore(),threshold,
                ()->forecast(route,node,counts,state,remaining,config,estimator));
        if(current.message!=null){
            String line=original.getGate().getReason()+" · "+current.message;
            com.landosol.toolbox.core.logging.AppLogger.INSTANCE.i("FifthArea",line,null);
            Monitor.log(line);
        }
        return keep?null:original;
    }
}
