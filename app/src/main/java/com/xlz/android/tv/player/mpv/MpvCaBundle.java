package com.xlz.android.tv.player.mpv;

import android.content.Context;
import android.util.Log;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.util.Base64;
import java.util.Enumeration;

/**
 * Export the Android system CA store into one PEM bundle FFmpeg/mbedTLS
 * can verify against. Reading /system/etc/security/cacerts directly
 * stopped working when the store moved into the Conscrypt APEX
 * (Android 14+); AndroidCAStore is the supported API across versions.
 * Ported from Easy-live's verified libmpv integration: without a CA
 * bundle every https line dies with a certificate error.
 */
final class MpvCaBundle {

    private static final String TAG = "MpvEngine";

    private MpvCaBundle() {
    }

    static String file(Context context) {
        try {
            File bundle = new File(context.getCacheDir(), "cacerts.pem");
            if (!isValid(bundle)) build(bundle);
            if (!isValid(bundle)) return null;
            Log.i(TAG, "mpv caBundle bytes=" + bundle.length());
            return bundle.getAbsolutePath();
        } catch (Exception e) {
            Log.e(TAG, "mpv caBundle failed", e);
            return null;
        }
    }

    private static boolean isValid(File bundle) {
        // A truncated bundle (killed mid-write) is non-empty and would
        // be reused forever, failing every https line; require the
        // closing marker.
        if (!bundle.isFile() || bundle.length() == 0) return false;
        try (FileInputStream input = new FileInputStream(bundle)) {
            long skip = Math.max(0, bundle.length() - 64);
            if (input.skip(skip) < skip) return false;
            byte[] tail = input.readAllBytes();
            return new String(tail, StandardCharsets.UTF_8).contains("END CERTIFICATE");
        } catch (Exception e) {
            return false;
        }
    }

    private static void build(File bundle) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidCAStore");
        store.load(null, null);
        Enumeration<String> aliases = store.aliases();
        if (!aliases.hasMoreElements()) return;
        Base64.Encoder encoder = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8));
        File tmp = new File(bundle.getParentFile(), "cacerts.pem.tmp");
        int written = 0;
        try (BufferedWriter out = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8))) {
            while (aliases.hasMoreElements()) {
                Certificate cert = store.getCertificate(aliases.nextElement());
                if (cert == null) continue;
                out.write("-----BEGIN CERTIFICATE-----\n");
                out.write(encoder.encodeToString(cert.getEncoded()));
                out.write("\n-----END CERTIFICATE-----\n");
                written++;
            }
        }
        if (written == 0) {
            tmp.delete();
            return;
        }
        Log.i(TAG, "mpv caBundle certs=" + written);
        if (!tmp.renameTo(bundle)) {
            try (FileInputStream in = new FileInputStream(tmp); FileOutputStream out = new FileOutputStream(bundle)) {
                in.transferTo(out);
            }
            tmp.delete();
        }
    }
}
