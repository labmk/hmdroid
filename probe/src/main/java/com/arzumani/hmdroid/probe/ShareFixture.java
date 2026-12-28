package com.arzumani.hmdroid.probe;

import android.app.Activity;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

/** Real Android sender: ClipData + a URI read grant establish provider visibility for the receiver. */
public final class ShareFixture extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        Uri uri = getIntent().getData();
        if (uri != null && "content".equals(uri.getScheme()) && "com.arzumani.hmdroid.probe.fixtures".equals(uri.getAuthority())) {
            Intent share = new Intent(Intent.ACTION_SEND).setType(getContentResolver().getType(uri))
                .setComponent(new ComponentName("com.arzumani.hmdroid", "com.arzumani.hmdroid.ShareActivity"))
                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (getIntent().getBooleanExtra("clipOnly", false)) share.removeExtra(Intent.EXTRA_STREAM);
            share.setClipData(ClipData.newRawUri("Invented fixture", uri));
            startActivity(share);
        }
        finish();
    }
}
