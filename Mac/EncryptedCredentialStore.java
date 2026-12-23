package com.landosol.toolbox.security;

import com.landosol.toolbox.core.AppContext;
import kotlin.Unit;
import kotlin.ResultKt;
import kotlin.coroutines.*;
import kotlin.jvm.internal.DefaultConstructorMarker;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

// Preserve the original encrypted store, file names and key bindings.
// Only the payload codec changes for values larger than writeUTF can encode.
public final class EncryptedCredentialStore implements CredentialStore {
    private final DpapiEncryptedStore store;
    public EncryptedCredentialStore(AppContext context,String name){
        store=new DpapiEncryptedStore(context,name);
    }
    public EncryptedCredentialStore(AppContext context,String name,int mask,DefaultConstructorMarker marker){
        this(context,(mask & 2)!=0?"account-credentials":name);
    }
    private static byte[] encode(AccountCredentials value){
        try {
            var bytes=new ByteArrayOutputStream();
            var out=new DataOutputStream(bytes);
            out.writeUTF(value.getLoginId());
            try {
                out.writeUTF(value.getPassword());
            } catch(UTFDataFormatException tooLong){
                // An empty UID cannot occur in a saved channel account.
                bytes.reset();
                out.writeUTF("");
                out.writeUTF(value.getLoginId());
                out.write(value.getPassword().getBytes(StandardCharsets.UTF_8));
            }
            return bytes.toByteArray();
        } catch(IOException e){throw new IllegalStateException("凭据编码失败");}
    }
    private static AccountCredentials decode(byte[] bytes){
        try {
            var in=new DataInputStream(new ByteArrayInputStream(bytes));
            String uid=in.readUTF();
            if(uid.isEmpty()){
                uid=in.readUTF();
                int length=in.available();
                return new AccountCredentials(uid,new String(bytes,bytes.length-length,length,StandardCharsets.UTF_8));
            }
            return new AccountCredentials(uid,in.readUTF());
        } catch(IOException e){throw new IllegalStateException("凭据读取失败，请重新填写");}
        finally {Arrays.fill(bytes,(byte)0);}
    }
    public Object save(String key,AccountCredentials value,Continuation<? super Unit> k){
        return store.save(key,encode(value),k);
    }
    public Object read(String key,Continuation<? super AccountCredentials> k){
        Object result=store.read(key,new Continuation<byte[]>(){
            public CoroutineContext getContext(){return k.getContext();}
            public void resumeWith(Object raw){
                Object next=raw;
                if(raw instanceof byte[] data){
                    try{next=decode(data);}
                    catch(Throwable error){next=ResultKt.createFailure(error);}
                }
                k.resumeWith(next);
            }
        });
        return result instanceof byte[] data ? decode(data) : result;
    }
    public Object delete(String key,Continuation<? super Unit> k){return store.delete(key,k);}
    public Object clearAllForTest(Continuation<? super Unit> k){return store.clearAllForTest(k);}
}
