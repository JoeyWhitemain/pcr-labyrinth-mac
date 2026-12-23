import java.nio.file.*;
import java.util.jar.JarFile;
import org.jetbrains.org.objectweb.asm.*;
import org.jetbrains.org.objectweb.asm.tree.*;
import static org.jetbrains.org.objectweb.asm.Opcodes.*;

// Bind the two 2.1.2 recognition callbacks in the Mac copy. Original jars stay unchanged.
public class RecognitionAdapter {
    static final String ROOT="com/landosol/toolbox/", LAB=ROOT+"labyrinth/";
    static void patch(JarFile jar,boolean joined)throws Exception{
        String file=LAB+(joined?"vision/LabyrinthCharacterRecognizer":"kernel/shop/ShopDomainModule")+".class";
        var tree=new ClassNode();
        new ClassReader(jar.getInputStream(jar.getJarEntry(file)).readAllBytes()).accept(tree,0);
        int found=0;
        for(var method:tree.methods)for(var op:method.instructions.toArray()){
            var code=new InsnList();
            if(joined && method.name.equals("hasJoinedScrollbar")&&method.desc.equals("(L"+ROOT+"vision/PixelImage;D)Z")&&op.getOpcode()==IRETURN){
                code.add(new VarInsnNode(ALOAD,1));
                code.add(new MethodInsnNode(INVOKESTATIC,"JoinedRows","keep","(ZL"+ROOT+"vision/PixelImage;)Z",false));
            }else if(!joined&&method.name.equals("onImprintRewardClosed$core")&&op instanceof MethodInsnNode m
                &&m.owner.equals(tree.name)&&m.name.equals("resetShopScrollState$core")&&m.desc.equals("(J)V")){
                code.add(new VarInsnNode(ALOAD,0));
                code.add(new FieldInsnNode(GETFIELD,tree.name,"shopScan","L"+LAB+"LabyrinthShopScanController;"));
                code.add(new MethodInsnNode(INVOKEVIRTUAL,LAB+"LabyrinthShopScanController","markImprintClose","()V",false));
            }else continue;
            method.instructions.insertBefore(op,code);
            found++;
        }
        if(found!=(joined?2:1))throw new IllegalStateException("Unexpected recognition callback count "+file+" "+found);
        var writer=new ClassWriter(ClassWriter.COMPUTE_MAXS);
        tree.accept(writer);
        var output=Path.of(".build/classes",file);
        Files.createDirectories(output.getParent());
        Files.write(output,writer.toByteArray());
    }
    static void score(JarFile jar)throws Exception{
        String session=LAB+"LabyrinthEntryRecognitionSession", file=session+".class";
        String planning=LAB+"kernel/planning/", snapshot=session+"$MidRunPlanningSnapshot";
        String eval="L"+planning+"ScoreTargetEvaluation;", config="L"+planning+"ScoreTargetGateConfig;";
        var tree=new ClassNode();
        new ClassReader(jar.getInputStream(jar.getJarEntry(file)).readAllBytes()).accept(tree,0);
        int found=0;
        for(var m:tree.methods)if(m.name.startsWith("evaluateMidRunScoreTargetIfNeeded-")){
            var vars=new java.util.HashMap<String,Integer>();
            for(var v:m.localVariables)vars.put(v.name,v.index);
            // 'retire' is null unless the live gate actually decided to end the run.
            for(var op:m.instructions.toArray())if(op instanceof VarInsnNode store &&
                    store.getOpcode()==ASTORE && store.var==vars.get("retire")){
                var code=new InsnList();
                code.add(new VarInsnNode(ALOAD,vars.get("route")));
                code.add(new VarInsnNode(ALOAD,vars.get("nodeState")));
                code.add(new MethodInsnNode(INVOKEVIRTUAL,LAB+"node/NodeSessionState","getCurrentNodeId","()Ljava/lang/Long;",false));
                for(String[] getter:new String[][]{{"getConfirmedCounts","L"+planning+"ScoreCounts;"},
                        {"getPlanningState","L"+planning+"PlanningState;"},{"getRemainingRouteNodes","Ljava/util/List;"}}){
                    code.add(new VarInsnNode(ALOAD,vars.get("snapshot")));
                    code.add(new MethodInsnNode(INVOKEVIRTUAL,snapshot,getter[0],"()"+getter[1],false));
                }
                code.add(new VarInsnNode(ALOAD,0));
                code.add(new VarInsnNode(LLOAD,vars.get("targetScore")));
                code.add(new MethodInsnNode(INVOKESPECIAL,session,"currentScoreTargetGateConfig","(J)"+config,false));
                code.add(new VarInsnNode(ALOAD,0));
                code.add(new FieldInsnNode(GETFIELD,session,"planningEstimator","L"+planning+"ModelBattlePassEstimator;"));
                code.add(new MethodInsnNode(INVOKESTATIC,"FifthArea","review","("+eval+"L"+LAB+
                    "LabyrinthRouteJson;Ljava/lang/Long;L"+planning+"ScoreCounts;L"+planning+"PlanningState;Ljava/util/List;"+
                    config+"L"+planning+"BattlePassEstimator;)"+eval,false));
                m.instructions.insertBefore(op,code);
                found++;
            }
        }
        if(found!=1)throw new IllegalStateException("Unexpected score callback count "+found);
        var writer=new ClassWriter(ClassWriter.COMPUTE_MAXS);
        tree.accept(writer);
        var output=Path.of(".build/classes",file);
        Files.createDirectories(output.getParent());
        Files.write(output,writer.toByteArray());
    }
    public static void main(String[] args)throws Exception{
        try(var jar=new JarFile(args[0])){patch(jar,true);patch(jar,false);score(jar);}
    }
}
