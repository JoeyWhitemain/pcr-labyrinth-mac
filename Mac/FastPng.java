import com.landosol.toolbox.desktop.device.DeviceFrame;
import com.landosol.toolbox.vision.NativeBitmapCodec;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;

public final class FastPng {
    public static volatile boolean enabled=true;
    // Same Skia runtime as the desktop templates. Fall back to ImageIO on decoder failure.
    public static DeviceFrame decode(byte[] bytes,long timestamp){
        if(!enabled||bytes.length<45)return null;
        // A partial USB frame can otherwise decode as a partially filled image.
        var buffer=ByteBuffer.wrap(bytes);
        if(buffer.getLong(0)!=0x89504e470d0a1a0aL||buffer.getInt(bytes.length-12)!=0||
                buffer.getLong(bytes.length-8)!=0x49454e44ae426082L)return null;
        try{
            var bitmap=NativeBitmapCodec.INSTANCE.decodeStream(new ByteArrayInputStream(bytes),null);
            if(bitmap==null)return null;
            int w=bitmap.getWidth(),h=bitmap.getHeight();
            return new DeviceFrame(w,h,bitmap.borrowPixelImage$core().getPixels(),timestamp);
        }catch(RuntimeException|LinkageError failure){
            enabled=false;
            Monitor.log("原生截图解码不可用，回退至标准解码");
            return null;
        }
    }
}
