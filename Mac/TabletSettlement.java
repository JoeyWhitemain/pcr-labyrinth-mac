import com.landosol.toolbox.labyrinth.*;
import com.landosol.toolbox.labyrinth.vision.LabyrinthEntryPageState;

public final class TabletSettlement {
    // An in-flight chest tap may close the reward before a separate close
    // action. Keep the original stable-home check and clear event delivery.
    public static LabyrinthPostBossStage labyrinthPostBossStageOnPage(
            LabyrinthPostBossStage current, LabyrinthEntryPageState page, boolean chestObserved){
        if(current==LabyrinthPostBossStage.FINAL_ITEM_REWARD && chestObserved &&
                page==LabyrinthEntryPageState.DAWN_REALM_HOME_IDLE)
            return LabyrinthPostBossStage.WAITING_FOR_DAWN_HOME;
        return LabyrinthSessionNavigationPoliciesKt.labyrinthPostBossStageOnPage(current,page,chestObserved);
    }
}
