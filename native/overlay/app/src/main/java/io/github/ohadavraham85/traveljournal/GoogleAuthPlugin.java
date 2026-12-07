package io.github.ohadavraham85.traveljournal;

import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.IntentSenderRequest;
import androidx.activity.result.contract.ActivityResultContracts;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.common.api.Scope;

import java.util.Collections;

/**
 * Google sign-in for reading the trip's Drive folder. Google doesn't allow its sign-in page inside an app's
 * WebView, so the native Google Identity authorization (the Google account already on the phone) gives the
 * journal a short-lived access token with read-only Drive access; the journal then calls the Drive API itself.
 * Needs an OAuth client of type Android (this package + the signing key's SHA-1) in a Google Cloud project.
 */
@CapacitorPlugin(name = "GoogleAuth")
public class GoogleAuthPlugin extends Plugin {

    static final String DRIVE_READONLY = "https://www.googleapis.com/auth/drive";   // read and write: the trip syncs with the computer

    private ActivityResultLauncher<IntentSenderRequest> consent;
    private PluginCall waiting;

    @Override
    public void load() {
        // Registered while the activity is being created, as the Activity Result API requires.
        consent = getActivity().registerForActivityResult(new ActivityResultContracts.StartIntentSenderForResult(), this::onConsent);
    }

    private void onConsent(ActivityResult result) {
        PluginCall call = waiting;
        waiting = null;
        if (call == null) return;
        try {
            AuthorizationResult r = Identity.getAuthorizationClient(getActivity()).getAuthorizationResultFromIntent(result.getData());
            answer(call, r);
        } catch (ApiException e) {
            call.reject("Google sign-in was cancelled or failed (" + e.getStatusCode() + ")", "AUTH_FAILED");
        } catch (Exception e) {
            call.reject("Google sign-in failed: " + e.getMessage(), "AUTH_FAILED");
        }
    }

    private void answer(PluginCall call, AuthorizationResult r) {
        String token = r.getAccessToken();
        if (token == null) {
            call.reject("No access token", "AUTH_FAILED");
            return;
        }
        JSObject o = new JSObject();
        o.put("token", token);
        call.resolve(o);
    }

    /** {interactive?: boolean} → {token}. Without interactive, fails with NEEDS_CONSENT instead of showing Google's screen. */
    @PluginMethod
    public void authorize(PluginCall call) {
        boolean interactive = call.getBoolean("interactive", true);
        AuthorizationRequest req = AuthorizationRequest.builder()
            .setRequestedScopes(Collections.singletonList(new Scope(DRIVE_READONLY)))
            .build();
        try {
            Identity.getAuthorizationClient(getActivity())
                .authorize(req)
                .addOnSuccessListener(r -> {
                    if (r.hasResolution()) {
                        if (!interactive || r.getPendingIntent() == null) {
                            call.reject("Google needs your approval first", "NEEDS_CONSENT");
                            return;
                        }
                        if (waiting != null) waiting.reject("Replaced by a newer request", "AUTH_FAILED");
                        waiting = call;
                        consent.launch(new IntentSenderRequest.Builder(r.getPendingIntent().getIntentSender()).build());
                    } else {
                        answer(call, r);
                    }
                })
                .addOnFailureListener(e -> call.reject("Google sign-in failed: " + e.getMessage(), "AUTH_FAILED"));
        } catch (Exception e) {
            call.reject("Google sign-in is not available: " + e.getMessage(), "AUTH_FAILED");
        }
    }
}
