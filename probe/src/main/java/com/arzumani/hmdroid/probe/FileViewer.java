package com.arzumani.hmdroid.probe;

import android.app.Activity;
import android.os.Bundle;
import java.security.MessageDigest;
import org.json.JSONObject;

/** Receives the real file handoff and proves the URI grant, MIME and original bytes. */
public final class FileViewer extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        try {
            android.net.Uri uri = getIntent().getData();
            if (uri == null || !"content".equals(uri.getScheme()) || !"com.arzumani.hmdroid.files".equals(uri.getAuthority())) throw new IllegalArgumentException();
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long length = 0;
            try (java.io.InputStream input = getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IllegalArgumentException();
                byte[] buffer = new byte[65536]; int n;
                while ((n = input.read(buffer)) >= 0) { digest.update(buffer, 0, n); length += n; if (length > 1048576) throw new IllegalArgumentException(); }
            }
            StringBuilder hash = new StringBuilder();
            for (byte value : digest.digest()) hash.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
            JSONObject result = new JSONObject().put("mime", getIntent().getType()).put("sha256", hash.toString()).put("bytes", length);
            try (java.io.FileOutputStream output = new java.io.FileOutputStream(new java.io.File(getCacheDir(), "viewed.json"))) { output.write(result.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
        } catch (Exception failure) {
            android.util.Log.e("HMdroidProbe", "File handoff failed: " + failure.getClass().getSimpleName());
        }
        finish();
    }
}
