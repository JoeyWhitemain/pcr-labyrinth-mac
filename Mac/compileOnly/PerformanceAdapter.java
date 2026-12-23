// Build-only dispatch into Mac adapters. Keep the supplied 2.1.2 jars unchanged.
import java.nio.file.*;
import java.util.jar.JarFile;
import org.jetbrains.org.objectweb.asm.*;
import org.jetbrains.org.objectweb.asm.tree.*;
import static org.jetbrains.org.objectweb.asm.Opcodes.*;

public class PerformanceAdapter {
    static final String ROOT="com/landosol/toolbox/";
    static void bind(String jarPath,String className,String name,String descriptor,boolean route)throws Exception{
        String file=ROOT+className+".class";
        var tree=new ClassNode();
        try(var jar=new JarFile(jarPath)){
            new ClassReader(jar.getInputStream(jar.getJarEntry(file)).readAllBytes()).accept(tree,0);
        }
        if(!route){
            // Keep the Mac transport benchmark and inflater on the companion.
            tree=new ClassNode();
            new ClassReader(Files.readAllBytes(Path.of(".build/classes",file))).accept(tree,0);
        }
        int count=0;
        for(var method:tree.methods)if(method.name.equals(name)&&method.desc.equals(descriptor)){
            var hook=new InsnList();
            var original=new LabelNode();
            if(route){
                hook.add(new FieldInsnNode(GETSTATIC,"WeightedRoute","enabled","Z"));
                hook.add(new JumpInsnNode(IFEQ,original));
                hook.add(new VarInsnNode(LLOAD,1));
                hook.add(new VarInsnNode(ALOAD,3));
                hook.add(new VarInsnNode(ILOAD,4));
                hook.add(new VarInsnNode(ALOAD,5));
                hook.add(new VarInsnNode(ALOAD,6));
                hook.add(new MethodInsnNode(INVOKESTATIC,"WeightedRoute","search",descriptor,false));
            }else{
                hook.add(new VarInsnNode(ALOAD,1));
                hook.add(new VarInsnNode(LLOAD,2));
                hook.add(new MethodInsnNode(INVOKESTATIC,"FastPng","decode",descriptor,false));
                hook.add(new InsnNode(DUP));
                hook.add(new JumpInsnNode(IFNULL,original));
            }
            hook.add(new InsnNode(ARETURN));
            hook.add(original);
            if(route)hook.add(new FrameNode(F_SAME,0,null,0,null));
            else {
                hook.add(new FrameNode(F_SAME1,0,null,1,new Object[]{ROOT+"desktop/device/DeviceFrame"}));
                hook.add(new InsnNode(POP));
            }
            method.instructions.insert(hook);
            count++;
        }
        if(count!=1)throw new IllegalStateException("Unexpected 2.1.2 method "+name);
        var writer=new ClassWriter(ClassWriter.COMPUTE_MAXS);
        tree.accept(writer);
        var out=Path.of(".build/classes",file);
        Files.createDirectories(out.getParent());
        Files.write(out,writer.toByteArray());
    }
    static void counters(String core)throws Exception{
        String file=ROOT+"labyrinth/vision/LabyrinthNodeRelicStackResolver.class";
        var tree=new ClassNode();
        try(var jar=new JarFile(core)){
            new ClassReader(jar.getInputStream(jar.getJarEntry(file)).readAllBytes()).accept(tree,0);
        }
        int rects=0,checks=0,records=0;
        for(var m:tree.methods){
            int crop=-1;
            for(var op:m.instructions.toArray()){
                if(m.name.equals("<clinit>") && op instanceof FieldInsnNode f && f.getOpcode()==PUTSTATIC && f.name.endsWith("_RECTS")){
                    var setup=new InsnList();
                    setup.add(new InsnNode(POP));
                    setup.add(new LdcInsnNode(f.name));
                    setup.add(new MethodInsnNode(INVOKESTATIC,"RelicDigits","rects","(Ljava/lang/String;)Ljava/util/List;",false));
                    m.instructions.insertBefore(op,setup);
                    rects++;
                }
                if(!m.name.equals("resolve")||!(op instanceof MethodInsnNode call))continue;
                if(call.owner.equals("java/util/Map")&&call.name.equals("put")&&records==0){
                    m.instructions.set(op,new MethodInsnNode(INVOKESTATIC,"RelicDigits","record",
                        "(Ljava/util/Map;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",false));
                    records++;
                }else if(call.owner.endsWith("/RelicRoiOcr")&&call.name.equals("read$default")){
                    var a=op.getPrevious();
                    while(a!=null&&a.getOpcode()!=ALOAD)a=a.getPrevious();
                    if(a instanceof VarInsnNode v)crop=v.var;
                }else if(call.name.equals("resolveStackValue$core")&&crop>=0){
                    var verify=new InsnList();
                    verify.add(new VarInsnNode(ALOAD,1));
                    verify.add(new VarInsnNode(ALOAD,crop));
                    verify.add(new MethodInsnNode(INVOKESTATIC,"RelicDigits","check","(Ljava/lang/Integer;L"+ROOT+
                        "vision/NativeBitmap;L"+ROOT+"labyrinth/vision/EntryPixelRect;)Ljava/lang/Integer;",false));
                    m.instructions.insert(op,verify);
                    checks++;
                }
            }
        }
        if(rects!=3||checks!=1||records!=1)throw new IllegalStateException("Unexpected 2.1.2 counter layout");
        var writer=new ClassWriter(ClassWriter.COMPUTE_MAXS);
        tree.accept(writer);
        var out=Path.of(".build/classes",file);
        Files.createDirectories(out.getParent());
        Files.write(out,writer.toByteArray());
    }
    public static void main(String[] args)throws Exception{
        counters(args[0]);
        bind(args[0],"labyrinth/LabyrinthOpeningRouteMatcher","searchValueRoute",
            "(JLjava/util/List;IL"+ROOT+"labyrinth/LabyrinthRoutePolicy;Ljava/lang/Long;)L"+ROOT+"labyrinth/RouteSearchResult;",true);
        bind(args[1],"desktop/device/ScreenCapturer$Companion","decodePng","([BJ)L"+ROOT+"desktop/device/DeviceFrame;",false);
    }
}
