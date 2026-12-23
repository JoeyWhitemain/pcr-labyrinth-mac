import java.nio.file.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.*;
import com.landosol.toolbox.desktop.app.*;

class ReleaseCheck {
    public static void main(String[] args)throws Exception{
        var cursor=new Monitor.LogCursor();
        var rows=new ArrayList<UserLogLine>();
        for(int i=0;i<2000;i++)rows.add(new UserLogLine("12:00:00","row"+i,false,UserLogKind.NORMAL,1));
        if(cursor.take(rows)!=0 || cursor.take(rows)!=2000)throw new AssertionError("initial log");
        rows.removeFirst();
        rows.add(new UserLogLine("12:00:01","new",false,UserLogKind.NORMAL,1));
        if(cursor.take(rows)!=1999)throw new AssertionError("log rollover");
        rows.set(1999,new UserLogLine("12:00:01","new",false,UserLogKind.NORMAL,2));
        if(cursor.take(rows)!=2000 || cursor.take(List.of())!=0)throw new AssertionError("log repeat");
        System.out.println("Log rollover OK: 2000 rows, eviction and repeated message");
        Path home=Files.createTempDirectory(Path.of(args[0]),"mockMac");
        Path dir=Files.createDirectories(home.resolve("Library/Application Support/DawnLabyrinth/Control"));
        var calls=new AtomicInteger();
        var latch=new CountDownLatch(1);
        Process process;
        try(var signal=ReleaseSignal.listen(dir,()->{ calls.incrementAndGet();latch.countDown(); })){
            if(signal==null)throw new AssertionError();
            var pb=new ProcessBuilder("/bin/zsh","-f","暂停并释放平板.command");
            pb.environment().put("HOME",home.toAbsolutePath().toString());
            process=pb.start();
            if(!latch.await(3,TimeUnit.SECONDS))throw new AssertionError("no stop");
        }
        if(process.waitFor()!=0 || calls.get()!=1)throw new AssertionError("release");
        Files.createFile(dir.resolve("run-previous.ready.hold"));
        try(var signal=ReleaseSignal.listen(dir,calls::incrementAndGet)){
            Thread.sleep(300);
            if(signal==null || calls.get()!=1)throw new AssertionError("stale stop");
        }
        System.out.println("Release checks OK: isolated HOME, single request, no stale signal");
    }
}
