package site.aymen.passload;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

final class DeviceWire {
    static final int PORT = 47832;
    static final int FRAME = 256 * 1024;
    static final int MAX_FILES = 64;
    static final int MAX_TEXT = 32_000;
    static final int CONTROL = 4096;
    private static final String HEX = "0123456789abcdef";
    private static final SecureRandom RANDOM = new SecureRandom();

    static byte[] random(int size) {
        byte[] bytes = new byte[size];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    static byte[] key(byte[] root, String purpose) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(root, "HmacSHA256"));
            return mac.doFinal(utf8("passload/device/v1/" + purpose));
        } catch (GeneralSecurityException ex) { throw new IllegalStateException(ex); }
    }

    static byte[] utf8(String value) { return value.getBytes(StandardCharsets.UTF_8); }

    static String hex(byte[] value) {
        StringBuilder text = new StringBuilder(value.length * 2);
        for (byte b : value) text.append(HEX.charAt((b & 0xf0) >>> 4)).append(HEX.charAt(b & 0x0f));
        return text.toString();
    }

    static byte[] root(String value) {
        if (!value.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("Invalid device key");
        byte[] bytes = new byte[32];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        return bytes;
    }

    static void send(DataOutputStream output, byte[] key, int index, byte[] bytes, int length) throws IOException {
        byte[] nonce = random(12);
        byte[] encrypted;
        try { encrypted = cipher(Cipher.ENCRYPT_MODE, key, index, nonce).doFinal(bytes, 0, length); }
        catch (GeneralSecurityException ex) { throw new IOException(ex); }
        output.writeInt(nonce.length + encrypted.length);
        output.write(nonce);
        output.write(encrypted);
    }

    static byte[] read(DataInputStream input, byte[] key, int index, int limit) throws IOException {
        int size = input.readInt();
        if (size < 28 || size > limit + 28) throw new IOException("Invalid frame size");
        byte[] nonce = new byte[12], encrypted = new byte[size - nonce.length];
        input.readFully(nonce);
        input.readFully(encrypted);
        try { return cipher(Cipher.DECRYPT_MODE, key, index, nonce).doFinal(encrypted); }
        catch (GeneralSecurityException ex) { throw new IOException("Unverified message", ex); }
    }

    private static Cipher cipher(int operation, byte[] key, int index, byte[] nonce) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(operation, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        cipher.updateAAD(ByteBuffer.allocate(4).putInt(index).array());
        return cipher;
    }

    private DeviceWire() {}
}
