// Build-only adapter for Flysky701/LimingjieDesktop 2.1.2, CC BY-NC-SA 4.0.
// The desktop jar lacks Kotlin type aliases. Bind one observation callback
// in our copy, leaving the original jar and all terminal decisions intact.
import java.nio.file.*;
import java.util.jar.JarFile;
import org.jetbrains.org.objectweb.asm.*;
import org.jetbrains.org.objectweb.asm.tree.*;
public class SettlementAdapter {
    public static void main(String[] args)throws Exception{
        String pkg="com/landosol/toolbox/labyrinth/";
        String file=pkg+"kernel/settlement/SettlementDomainModule.class";
        var tree=new ClassNode();
        try(var jar=new JarFile(args[0])){
            new ClassReader(jar.getInputStream(jar.getJarEntry(file)).readAllBytes()).accept(tree,0);
        }
        int count=0;
        for(var method:tree.methods)if(method.name.equals("onPageObserved")){
            for(var instruction:method.instructions){
                if(instruction instanceof MethodInsnNode call&&call.getOpcode()==Opcodes.INVOKESTATIC&&
                    call.owner.equals(pkg+"LabyrinthSessionNavigationPoliciesKt")&&
                    call.name.equals("labyrinthPostBossStageOnPage")){
                    call.owner="TabletSettlement";
                    count++;
                }
            }
        }
        if(count!=1)throw new IllegalStateException("Unexpected settlement policy count "+count);
        var writer=new ClassWriter(0);
        tree.accept(writer);
        var out=Path.of(".build/classes",file);
        Files.createDirectories(out.getParent());
        Files.write(out,writer.toByteArray());
    }
}
