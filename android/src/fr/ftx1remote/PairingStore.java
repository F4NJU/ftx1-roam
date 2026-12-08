package fr.ftx1remote;

import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class PairingStore {
    private static final String ALIAS = "ftx1-remote-pairing";
    private static final String FIELD = "encrypted_pairing";
    private final SharedPreferences preferences;

    PairingStore(SharedPreferences preferences) {
        this.preferences = preferences;
    }

    PairingProfile load() throws GeneralSecurityException, IOException {
        String entry = preferences.getString(FIELD, null);
        if (entry == null) return null;
        String[] fields = entry.split("\\.", 2);
        if (fields.length != 2) throw new GeneralSecurityException("Profil illisible.");
        SecretKey key = key(false);
        if (key == null) throw new GeneralSecurityException("Clé indisponible.");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, Base64.decode(fields[0], Base64.NO_WRAP)));
        byte[] decoded = cipher.doFinal(Base64.decode(fields[1], Base64.NO_WRAP));
        return PairingProfile.parse(new String(decoded, StandardCharsets.UTF_8));
    }

    void save(PairingProfile profile) throws GeneralSecurityException, IOException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key(true));
        byte[] encrypted = cipher.doFinal(profile.encode().getBytes(StandardCharsets.UTF_8));
        String entry = Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + "."
            + Base64.encodeToString(encrypted, Base64.NO_WRAP);
        preferences.edit().putString(FIELD, entry).apply();
    }

    void clear() {
        preferences.edit().remove(FIELD).apply();
    }

    private SecretKey key(boolean create) throws GeneralSecurityException, IOException {
        KeyStore keystore = KeyStore.getInstance("AndroidKeyStore");
        keystore.load(null);
        SecretKey existing = (SecretKey) keystore.getKey(ALIAS, null);
        if (existing != null || !create) return existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build());
        return generator.generateKey();
    }
}
