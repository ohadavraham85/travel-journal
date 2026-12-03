package io.github.ohadavraham85.traveljournal;

import android.content.Intent;
import android.os.Bundle;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    /** Whether the journal is on screen (questions then appear in the app instead of as a notification). */
    static volatile boolean visible;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        // Local plugins must be registered before the bridge starts.
        registerPlugin(GalleryPlugin.class);
        registerPlugin(NotifyPlugin.class);
        registerPlugin(TrackerPlugin.class);
        registerPlugin(GoogleAuthPlugin.class);
        registerPlugin(SharePlugin.class);
        SharePlugin.fromIntent(getIntent());
        super.onCreate(savedInstanceState);
    }

    /** A place shared from Google Maps while the app is already open. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        SharePlugin.fromIntent(intent);
    }

    @Override
    public void onResume() {
        super.onResume();
        visible = true;
    }

    @Override
    public void onPause() {
        visible = false;
        super.onPause();
    }
}
