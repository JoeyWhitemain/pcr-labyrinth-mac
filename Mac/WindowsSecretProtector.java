package com.landosol.toolbox.desktop.app.adapters.storage;

import com.landosol.toolbox.desktop.shared.SecretProtector;
import java.security.*;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.*;

// Binary integration point of DesktopAppGraph. The Mac app supplies the random
// key via a private stdin pipe from the Keychain. No key in argv or preferences.
public final class WindowsSecretProtector implements SecretProtector {
    private static volatile SecretKeySpec key;
    public static void unlock(byte[] raw) {
        if (raw.length != 32) throw new IllegalArgumentException();
        key = new SecretKeySpec(raw, "AES");
        Arrays.fill(raw, (byte)0);
    }
    private Cipher cipher(int mode, byte[] iv, byte[] aad) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(128,iv));
        cipher.updateAAD(aad);
        return cipher;
    }
    public byte[] protect(byte[] plain, byte[] aad) {
        try {
            byte[] iv = new SecureRandom().generateSeed(12);
            byte[] encrypted = cipher(Cipher.ENCRYPT_MODE,iv,aad).doFinal(plain);
            byte[] result = Arrays.copyOf(iv,iv.length+encrypted.length);
            System.arraycopy(encrypted,0,result,iv.length,encrypted.length);
            return result;
        } catch (GeneralSecurityException e) { throw new IllegalStateException("凭据加密失败",e); }
    }
    public byte[] unprotect(byte[] blob, byte[] aad) {
        try {
            if (blob.length < 28) throw new GeneralSecurityException();
            return cipher(Cipher.DECRYPT_MODE,Arrays.copyOf(blob,12),aad).doFinal(blob,12,blob.length-12);
        } catch (GeneralSecurityException e) { throw new IllegalStateException("请检查钥匙串或重新配置账号",e); }
    }
}
