package io.github.ohadavraham85.traveljournal;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import com.google.android.gms.location.ActivityTransition;
import com.google.android.gms.location.ActivityTransitionEvent;
import com.google.android.gms.location.ActivityTransitionResult;
import com.google.android.gms.location.DetectedActivity;

/** The phone's motion sensor: standing still → GPS off now; moving again → GPS on (see TrackerService.onActivity). */
public class ActivityReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (!ActivityTransitionResult.hasResult(intent)) return;
        ActivityTransitionResult r = ActivityTransitionResult.extractResult(intent);
        TrackerService svc = TrackerService.instance;
        if (r == null || svc == null) return;
        ActivityTransitionEvent last = null;
        for (ActivityTransitionEvent e : r.getTransitionEvents()) last = e;
        if (last == null) return;
        boolean still = last.getActivityType() == DetectedActivity.STILL && last.getTransitionType() == ActivityTransition.ACTIVITY_TRANSITION_ENTER;
        svc.onActivity(!still);
    }
}
