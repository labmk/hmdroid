package com.arzumani.hmdroid.probe;

import android.app.Activity;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

/** Test-only scanner result sender with a real cross-package content grant. */
public final class ScanFixture extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        Uri uri = getIntent().getData();
        if (uri != null && "content".equals(uri.getScheme()) && "com.arzumani.hmdroid.probe.fixtures".equals(uri.getAuthority())) {
            Intent scan = new Intent("com.arzumani.hmdroid.SCAN")
                .setComponent(new ComponentName("com.arzumani.hmdroid", "com.arzumani.hmdroid.ScanActivity"))
                .putExtra("origin", getIntent().getStringExtra("origin"))
                .putExtra("account", getIntent().getStringExtra("account"))
                .putExtra("fixtureScanPdf", uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            scan.setClipData(ClipData.newRawUri("Invented scanner PDF", uri));
            startActivity(scan);
        }
        finish();
    }
}
