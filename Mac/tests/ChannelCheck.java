import com.landosol.toolbox.desktop.app.DesktopAppGraph;
import com.landosol.toolbox.desktop.app.adapters.storage.WindowsSecretProtector;
import com.landosol.toolbox.account.*;
import com.landosol.toolbox.protocol.bilibili.*;
import com.landosol.toolbox.labyrinth.*;
import java.nio.file.*;
import java.util.*;
import kotlin.Unit;
import kotlin.coroutines.Continuation;

// Only the game gateway is simulated. Use the shipped login coordinator,
// account repository, API parsers, route matcher and controller.
public class ChannelCheck implements BilibiliGameGateway,BilibiliGameSession {
    final GameAccountProfile profile=new GameAccountProfile(1234567L,"offline",100,"test");
    final List<String> calls=new ArrayList<>();
    boolean reject,active,large,weighted;
    String expected="test-local";
    public GameAccountProfile getProfile(){return profile;}
    public Object loginAndLoadProfile(SdkSession session,String seed,CaptchaSolution challenge,Continuation<? super GameLoginResult> k){
        if(!session.getUid().equals("12345")||!seed.equals("12345")||!session.getAccessKey().equals(expected))throw new AssertionError();
        calls.add("login");
        return reject?new GameLoginResult.SessionRejected("offline rejected"):new GameLoginResult.Success(profile,this);
    }
    public Object request(String path,LinkedHashMap<String,Object> data,Continuation<? super GameSessionResult> k){
        calls.add(path);
        if(path.equals("labyrinth/top")){
            Map<String,Object> top=new HashMap<>();
            top.put("guild_cleared_difficulty_list",List.of(Map.of("guild_id",3,"difficulty",5)));
            if(active)top.putAll(Map.of("enter_id",42L,"guild_id",3,"difficulty",5));
            return new GameSessionResult.Success(top);
        }
        if(path.equals("labyrinth/resume")&&active){
            int[][] areas={{1,2,4,2,4,6},{1,4,2,6,3,4,6},{1,2,5,4,3,7,8},{1,4,3,5,3,2,4,7},{1,2,5,3,6,3,7,8}};
            var nodes=new ArrayList<Map<String,Object>>();
            for(int a=0;a<areas.length;a++)for(int c=0;c<areas[a].length;c++){
                boolean last=c+1==areas[a].length;
                int id=nodes.size()+1;
                nodes.add(Map.of("area",a+1,"column",c+1,"row",1,"block_id",id,"block_type",areas[a][c],
                    "next_block_id_list",id==36?List.of():List.of(id+1),"is_area_last_point",last));
            }
            return new GameSessionResult.Success(Map.of("guild_id",3,"map_list",nodes));
        }
        throw new AssertionError("Unexpected operation "+path);
    }
    void check(Path root)throws Exception{
        try(var g=new DesktopAppGraph(root,null,null,false,null,false,s->{
            if(s!=GameServer.CN_4399)throw new AssertionError();
            return this;
        },null)){
            Main.app=g;
            g.setAuthenticatedAccountGuard((s,id)->{Main.leased=id.toString();return Unit.INSTANCE;});
            WindowsSecretProtector.unlock(new byte[32]);
            var acc=g.getAccountRepository();
            if(large){
                expected=" \t\uFEFFxY+9/= %#|\\\"中文😀e\u0301\u200b\r\n".repeat(4096);
                long id=Main.account(Main.input);
                if(Main.account(Main.input)!=id || Main.account(Main.input)!=id)throw new AssertionError("account changed");
                if(Monitor.sanitize("prefix"+expected+"suffix").contains("xY+9"))throw new AssertionError("redaction failed");
            }else{
                long id=Main.<Long>await(k->acc.create(new NormalizedAccountInput("test","12345","test-local",null,Main.server),k));
                Main.<Unit>await(k->acc.select(id,k));
            }
            Main.waitUntil(()->Main.state().getSettingsReady()&&Main.state().getSelectedAccount()!=null,10);
            var task=Task.parse(new String[]{"","","","","5",weighted?"weighted":"classic","0","100","0","CLEARS","0,0,1,0,0,0,0,0,0,0","all","EITHER","all","keep"});
            Channel.configure(task);
            if(reject){
                try{Channel.read();throw new AssertionError("accepted invalid credential");}
                catch(IllegalStateException e){if(!e.getMessage().contains("offline rejected"))throw e;}
                if(!calls.equals(List.of("login")))throw new AssertionError(calls);
            }else{
                var result=Channel.read();
                System.out.println(Channel.describe(result));
                if(active){
                    if(!calls.equals(List.of("login","labyrinth/top","labyrinth/resume"))||result.getRouteBlockIds().size()!=36)
                        throw new AssertionError(calls+" "+result.getCurrentOpeningReadMessage());
                    try{Channel.checkBatch(result,task,false);throw new AssertionError("active run not protected");}
                    catch(IllegalStateException e){if(!e.getMessage().contains("保留"))throw e;}
                }else{
                    Channel.checkBatch(result,task,false);
                    if(!calls.equals(List.of("login","labyrinth/top")))throw new AssertionError(calls);
                }
            }
            System.out.println("Offline 4399 "+calls);
        }
    }
    public static void main(String[] a)throws Exception{
        var check=new ChannelCheck();
        check.weighted=a[1].equals("weighted");
        check.large=a[1].equals("large");check.reject=a[1].equals("reject");check.active=a[1].equals("active")||check.weighted;
        check.check(Files.createDirectories(Path.of(a[0])));
        System.exit(0);
    }
}
