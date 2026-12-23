import java.io.IOException;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicBoolean;

// Independent of the SwiftUI event loop. A request is addressed to one
// launch only. There is deliberately no file command that resumes a run.
final class ReleaseSignal implements AutoCloseable {
    private final Path ready,request;
    private final AtomicBoolean open=new AtomicBoolean(true);
    private final Thread reader;
    static ReleaseSignal listen(Path dir,Runnable release) {
        try {return new ReleaseSignal(dir,release);}
        catch(IOException e){Monitor.log("独立暂停入口不可用，请使用窗口暂停");return null;}
    }
    private ReleaseSignal(Path dir,Runnable release)throws IOException{
        ready=Files.createTempFile(Files.createDirectories(dir),"run-",".ready");
        request=ready.resolveSibling(ready.getFileName()+".hold");
        reader=Thread.startVirtualThread(()->{
            try {
                while(open.get()){
                    if(Files.isRegularFile(request,LinkOption.NOFOLLOW_LINKS)){
                        if(open.compareAndSet(true,false))release.run();
                        return;
                    }
                    Thread.sleep(100);
                }
            }catch(InterruptedException e){Thread.currentThread().interrupt();}
        });
    }
    public void close(){
        open.set(false);
        reader.interrupt();
        try {Files.deleteIfExists(ready);Files.deleteIfExists(request);}
        catch(IOException ignored){}
    }
}
