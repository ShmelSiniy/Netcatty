package io.github.shmelsiniy.netcatty.android;

import android.app.Activity;
import android.content.Intent;
import android.content.IntentSender;
import android.os.Handler;
import android.os.Looper;

import com.google.android.gms.auth.api.identity.AuthorizationClient;
import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.ClearTokenRequest;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.common.ConnectionResult;
import com.google.android.gms.common.GoogleApiAvailabilityLight;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.common.api.CommonStatusCodes;
import com.google.android.gms.common.api.Scope;

import java.io.IOException;
import java.net.URL;
import java.security.GeneralSecurityException;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.HttpsURLConnection;

/** Activity-owned, main-thread API. Google Play services manages the user's grant. */
final class DriveAuthorization implements AutoCloseable {
    interface Listener {
        void onDriveStatus(String message, boolean busy, boolean connected);
    }

    interface Operation {
        String run(String token) throws IOException, GeneralSecurityException;
        void clear();
    }

    private static final int REQUEST_DRIVE = 4021;
    private static final String APP_DATA = "https://www.googleapis.com/auth/drive.appdata";
    private static final String CHECK_URL = "https://www.googleapis.com/drive/v3/files"
            + "?spaces=appDataFolder&pageSize=1&fields=files%28id%29";
    private static final String CANCELLED = "Google Drive authorization canceled.";
    private static final String SETUP = "Check the Android OAuth registration for this package and signing certificate.";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Activity activity;
    private Listener listener;
    private AuthorizationClient client;
    private boolean busy;
    private boolean awaitingConsent;
    private Operation pendingOperation;
    private volatile boolean closed;

    DriveAuthorization(Activity activity, Listener listener) {
        this.activity = activity;
        this.listener = listener;
    }

    void connect() {
        authorize(null);
    }

    void authorize(Operation operation) {
        if (activity == null || busy) {
            if (operation != null) operation.clear();
            return;
        }
        pendingOperation = operation;
        int available = GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(activity);
        if (available != ConnectionResult.SUCCESS) {
            finish("Google Drive requires Google Play services. Enable or update it and try again.", false);
            return;
        }
        busy = true;
        listener.onDriveStatus("Requesting Google Drive access...", true, false);
        client = Identity.getAuthorizationClient(activity.getApplicationContext());
        AuthorizationRequest request = AuthorizationRequest.builder()
                .setRequestedScopes(Collections.singletonList(new Scope(APP_DATA)))
                .setOptOutIncludingGrantedScopes(true)
                .build();
        client.authorize(request).addOnSuccessListener(this::handleResult)
                .addOnFailureListener(this::authorizationFailed);
    }

    private void handleResult(AuthorizationResult result) {
        if (activity == null) return;
        if (result.hasResolution()) {
            try {
                activity.startIntentSenderForResult(result.getPendingIntent().getIntentSender(),
                        REQUEST_DRIVE, null, 0, 0, 0);
                awaitingConsent = true;
            } catch (IntentSender.SendIntentException failure) {
                finish("Could not open Google authorization. Please try again.", false);
            }
            return;
        }
        String token = result.getAccessToken();
        if (token == null || token.isEmpty() || !result.getGrantedScopes().contains(APP_DATA)) {
            finish("Google Drive app data access was not granted.", false);
            return;
        }
        Operation operation = pendingOperation;
        pendingOperation = null;
        listener.onDriveStatus(operation == null ? "Checking Google Drive access..."
                : "Syncing with Netcatty on the PC...", true, false);
        worker.execute(() -> {
            if (operation != null) {
                runOperation(operation, token);
                return;
            }
            int code = checkAccess(token);
            main.post(() -> {
                if (activity == null) return;
                if (code == 401) {
                    // Discard the expired cached token so the next attempt can get a fresh one.
                    client.clearToken(ClearTokenRequest.builder().setToken(token).build());
                }
                finish(statusForResponse(code), code == 200);
            });
        });
    }

    private void runOperation(Operation operation, String token) {
        try {
            if (closed) return;
            String message = operation.run(token);
            main.post(() -> {
                if (!closed) finish(message, true);
            });
        } catch (DriveVaultClient.HttpFailure failure) {
            main.post(() -> {
                if (closed) return;
                if (failure.status == 401) {
                    client.clearToken(ClearTokenRequest.builder().setToken(token).build());
                }
                finish(statusForResponse(failure.status), false);
            });
        } catch (DriveVaultClient.SyncFailure | GeneralSecurityException failure) {
            main.post(() -> {
                if (!closed) finish(failure.getMessage(), true);
            });
        } catch (IOException | RuntimeException failure) {
            main.post(() -> {
                if (!closed) finish("Could not finish syncing with Google Drive. Please try again.", false);
            });
        } finally {
            operation.clear();
        }
    }

    boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQUEST_DRIVE) return false;
        if (!awaitingConsent || activity == null) return true;
        awaitingConsent = false;
        if (resultCode != Activity.RESULT_OK || data == null) {
            finish(CANCELLED, false);
        } else {
            try {
                handleResult(client.getAuthorizationResultFromIntent(data));
            } catch (ApiException failure) {
                authorizationFailed(failure);
            }
        }
        return true;
    }

    private void authorizationFailed(Exception failure) {
        if (activity == null) return;
        int code = failure instanceof ApiException ? ((ApiException) failure).getStatusCode() : -1;
        switch (code) {
            case CommonStatusCodes.DEVELOPER_ERROR:
                finish(SETUP, false);
                break;
            case CommonStatusCodes.CANCELED:
                finish(CANCELLED, false);
                break;
            default:
                finish("Google authorization failed (" + code + "). Check your connection and account.", false);
        }
    }

    private static int checkAccess(String token) {
        try {
            HttpsURLConnection request = (HttpsURLConnection) new URL(CHECK_URL).openConnection();
            try {
                request.setInstanceFollowRedirects(false);
                request.setUseCaches(false);
                request.setConnectTimeout(10000);
                request.setReadTimeout(10000);
                request.setRequestProperty("Authorization", "Bearer " + token);
                return request.getResponseCode();
            } finally {
                request.disconnect();
            }
        } catch (IOException failure) {
            return -1;
        }
    }

    static String statusForResponse(int code) {
        switch (code) {
            case 200: return "Google Drive app data access verified.";
            case 401: return "Google Drive authorization expired. Please reconnect.";
            case 403: return "Access denied. Check Drive API activation and app data permission.";
            case -1: return "Could not reach Google Drive. Check your connection.";
            default: return "Google Drive access check failed (HTTP " + code + ").";
        }
    }

    private void finish(String message, boolean connected) {
        if (pendingOperation != null) {
            pendingOperation.clear();
            pendingOperation = null;
        }
        busy = false;
        listener.onDriveStatus(message, false, connected);
    }

    @Override public void close() {
        closed = true;
        if (pendingOperation != null) {
            pendingOperation.clear();
            pendingOperation = null;
        }
        activity = null;
        listener = null;
        client = null;
        worker.shutdown();
    }
}
