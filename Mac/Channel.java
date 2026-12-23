import com.landosol.toolbox.labyrinth.*;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

final class Channel {
    static void configure(Task task) throws Exception {
        WeightedRoute.enabled=task.weighted();
        var settings=task.settings();
        var error=Main.app.getLabyrinthController().saveSettingsChecked(settings);
        if(error!=null)throw new IllegalStateException(error);
        Main.waitUntil(()->Main.state().getSettingsReady()
            && LabyrinthRerollSettingsKt.rerollSettings(Main.state()).equals(settings),8);
    }

    // This operation may invalidate a running client's session, but never invokes
    // enter, retire, batch start, or device input. Check status in the same process
    // as batch startup so the original one-use opening check can be consumed.
    static LabyrinthUiState read() throws Exception {
        Main.checkStop();
        Monitor.send("info","正在通过 4399 渠道登录并读取黎明界");
        var controller=Main.app.getLabyrinthController();
        controller.checkStatus();
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(100);
        while(System.nanoTime()<end){
            Main.checkStop();
            var state=Main.state();
            if(state.getCaptcha()!=null) throw new IllegalStateException("请先在游戏客户端完成验证，再重新读取。");
            var status=state.getCurrentOpeningReadStatus();
            if(!state.isWorking() && status!=LabyrinthCurrentOpeningReadStatus.NOT_READ &&
                    status!=LabyrinthCurrentOpeningReadStatus.READING) {
                switch(status) {
                    case TARGET, NOT_TARGET, NO_ACTIVE_OPENING -> {
                        if(Main.leased==null)throw new IllegalStateException("未确认游戏账号，已停止");
                        return state;
                    }
                    default -> throw new IllegalStateException("登录或读取失败，未发起开局。"+
                        Objects.toString(state.getCurrentOpeningReadMessage(),"请核对渠道授权及网络。"));
                }
            }
            Thread.sleep(110);
        }
        controller.stop();
        throw new IllegalStateException("登录读取超时，未发起开局。");
    }
    static String describe(LabyrinthUiState state) {
        String id=Main.leased;
        String prefix="渠道登录成功 · 玩家 ID 尾号 "+id.substring(Math.max(0,id.length()-4))+" · ";
        if(state.getCurrentOpeningReadStatus()==LabyrinthCurrentOpeningReadStatus.NO_ACTIVE_OPENING)
            return prefix+"当前没有进行中的对局";
        String guild=state.getGuildOptions().stream()
            .filter(g->Objects.equals(g.getGuildId(),state.getCurrentGuildId()))
            .map(LabyrinthGuildOption::getName).findFirst().orElse("未知公会");
        String route=state.getCurrentOpeningReadStatus()==LabyrinthCurrentOpeningReadStatus.TARGET
            ?"符合条件，路线 "+state.getRouteBlockIds().size()+" 格":"未匹配筛图条件";
        return prefix+guild+" · 难度 "+Objects.toString(state.getCurrentDifficulty(),"?")+" · "+route;
    }
    static void checkBatch(LabyrinthUiState state,Task task,boolean replace) {
        if(!state.getAvailableDifficulties().contains(task.settings().getDifficulty()))
            throw new IllegalStateException("该账号尚未解锁所选难度");
        if(state.getCurrentOpeningReadStatus()!=LabyrinthCurrentOpeningReadStatus.NO_ACTIVE_OPENING && !replace)
            throw new IllegalStateException("发现进行中的对局，已保留。仅在愿意放弃本局时勾选允许重刷。");
    }
}
