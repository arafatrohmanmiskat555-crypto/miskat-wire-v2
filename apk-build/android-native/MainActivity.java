package com.miskatwire.chat;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PictureInPictureParams;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Rational;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.getcapacitor.BridgeActivity;
import com.getcapacitor.BridgeWebChromeClient;
import com.getcapacitor.BridgeWebViewClient;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends BridgeActivity {
    private static final String DEFAULT_SERVER_URL = "https://mishkat-bd-8900.ai.studio";
    private static final int REQ_CALL_PERMISSIONS = 4201;

    private volatile boolean isCallActive = false;
    private volatile String activeCallType = "audio";
    private volatile String activeCallName = "MISKAT WIRE";
    private volatile boolean preferredSpeakerOn = true;

    private AudioManager audioManager;
    private AudioFocusRequest audioFocusRequest;
    private PermissionRequest pendingWebPermissionRequest;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        createNotificationChannels();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED |
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            );
        }

        // Predictive & hardware Back button handler: delegates cleanly to JS before ever closing the app
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (MainActivity.this.bridge != null && MainActivity.this.bridge.getWebView() != null) {
                    MainActivity.this.bridge.getWebView().evaluateJavascript(
                        "(function(){try{return window.__mwHandleBack?window.__mwHandleBack():false;}catch(e){return false;}})()",
                        value -> {
                            if (!"true".equals(value)) {
                                if (isCallActive) {
                                    moveTaskToBack(true);
                                } else {
                                    finish();
                                }
                            }
                        }
                    );
                } else if (isCallActive) {
                    moveTaskToBack(true);
                } else {
                    finish();
                }
            }
        });

        try {
            if (this.bridge != null && this.bridge.getWebView() != null) {
                final WebView webView = this.bridge.getWebView();
                final String rawUrl = this.bridge.getServerUrl();
                final String targetUrl = (rawUrl != null && !rawUrl.isEmpty()) ? rawUrl : DEFAULT_SERVER_URL;

                WebSettings settings = webView.getSettings();
                settings.setMediaPlaybackRequiresUserGesture(false);
                settings.setJavaScriptEnabled(true);
                settings.setDomStorageEnabled(true);
                webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);

                webView.addJavascriptInterface(new MiskatNativeBridge(), "MiskatNative");

                // Subclass BridgeWebChromeClient so WebRTC getUserMedia (mic + camera) works reliably on all Android phones
                webView.setWebChromeClient(new BridgeWebChromeClient(this.bridge) {
                    @Override
                    public void onPermissionRequest(final PermissionRequest request) {
                        if (request == null) return;
                        runOnUiThread(() -> handleWebPermissionRequest(request));
                    }
                });

                webView.setWebViewClient(new BridgeWebViewClient(this.bridge) {
                    @Override
                    public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse errorResponse) {
                        super.onReceivedHttpError(view, request, errorResponse);
                        if (request != null && request.isForMainFrame() && errorResponse != null && errorResponse.getStatusCode() >= 400) {
                            showBrandedRetryScreen(view, targetUrl, "Server HTTP " + errorResponse.getStatusCode());
                        }
                    }

                    @Override
                    public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                        super.onReceivedError(view, request, error);
                        if (request != null && request.isForMainFrame()) {
                            showBrandedRetryScreen(view, targetUrl, "Connection unavailable");
                        }
                    }
                });
            }
        } catch (Exception ignored) {
        }
    }

    private void handleWebPermissionRequest(final PermissionRequest request) {
        String[] resources = request.getResources();
        if (resources == null || resources.length == 0) {
            request.deny();
            return;
        }
        List<String> missingAndroidPerms = new ArrayList<>();
        for (String res : resources) {
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(res)) {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    missingAndroidPerms.add(Manifest.permission.RECORD_AUDIO);
                }
            } else if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(res)) {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    missingAndroidPerms.add(Manifest.permission.CAMERA);
                }
            }
        }

        if (missingAndroidPerms.isEmpty()) {
            try {
                request.grant(resources);
            } catch (Exception ignored) {
            }
        } else {
            pendingWebPermissionRequest = request;
            ActivityCompat.requestPermissions(
                this,
                missingAndroidPerms.toArray(new String[0]),
                REQ_CALL_PERMISSIONS
            );
        }
    }

    private void requestMissingCallPermissions(boolean needsVideo) {
        List<String> perms = new ArrayList<>();
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            perms.add(Manifest.permission.RECORD_AUDIO);
        }
        if (needsVideo && ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            perms.add(Manifest.permission.CAMERA);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                perms.add(Manifest.permission.BLUETOOTH_CONNECT);
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS);
            }
        }
        if (!perms.isEmpty()) {
            ActivityCompat.requestPermissions(this, perms.toArray(new String[0]), REQ_CALL_PERMISSIONS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CALL_PERMISSIONS && pendingWebPermissionRequest != null) {
            final PermissionRequest pending = pendingWebPermissionRequest;
            pendingWebPermissionRequest = null;
            List<String> grantedResources = new ArrayList<>();
            for (String res : pending.getResources()) {
                if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(res)) {
                    if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        grantedResources.add(res);
                    }
                } else if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(res)) {
                    if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                        grantedResources.add(res);
                    }
                } else {
                    grantedResources.add(res);
                }
            }
            if (!grantedResources.isEmpty()) {
                try {
                    pending.grant(grantedResources.toArray(new String[0]));
                } catch (Exception ignored) {
                }
            } else {
                try {
                    pending.deny();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void configureAudioForCall(boolean active, boolean speakerOn) {
        if (audioManager == null) {
            audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        }
        if (audioManager == null) return;

        try {
            if (active) {
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    AudioAttributes attrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build();
                    audioFocusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                        .setAudioAttributes(attrs)
                        .setAcceptsDelayedFocusGain(false)
                        .build();
                    audioManager.requestAudioFocus(audioFocusRequest);
                } else {
                    audioManager.requestAudioFocus(null, AudioManager.STREAM_VOICE_CALL, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
                }
                audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
                applyAudioRouting(speakerOn);
            } else {
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    audioManager.clearCommunicationDevice();
                }
                audioManager.setSpeakerphoneOn(false);
                audioManager.setMode(AudioManager.MODE_NORMAL);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && audioFocusRequest != null) {
                    audioManager.abandonAudioFocusRequest(audioFocusRequest);
                    audioFocusRequest = null;
                } else {
                    audioManager.abandonAudioFocus(null);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void applyAudioRouting(boolean speakerOn) {
        if (audioManager == null) return;
        preferredSpeakerOn = speakerOn;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                List<AudioDeviceInfo> devices = audioManager.getAvailableCommunicationDevices();
                AudioDeviceInfo btOrWired = null;
                AudioDeviceInfo speakerDev = null;
                AudioDeviceInfo earpieceDev = null;
                for (AudioDeviceInfo dev : devices) {
                    int type = dev.getType();
                    if (type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                            || type == AudioDeviceInfo.TYPE_BLE_HEADSET
                            || type == AudioDeviceInfo.TYPE_WIRED_HEADSET
                            || type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                            || type == AudioDeviceInfo.TYPE_USB_HEADSET) {
                        btOrWired = dev;
                    } else if (type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                        speakerDev = dev;
                    } else if (type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) {
                        earpieceDev = dev;
                    }
                }
                // Always prefer connected Bluetooth/wired headset when user isn't explicitly forcing speaker
                if (!speakerOn && btOrWired != null) {
                    audioManager.setCommunicationDevice(btOrWired);
                } else if (speakerOn && speakerDev != null) {
                    audioManager.setCommunicationDevice(speakerDev);
                } else if (btOrWired != null) {
                    audioManager.setCommunicationDevice(btOrWired);
                } else if (earpieceDev != null) {
                    audioManager.setCommunicationDevice(earpieceDev);
                }
            } else {
                audioManager.setSpeakerphoneOn(speakerOn);
            }
        } catch (Exception ignored) {
            try {
                audioManager.setSpeakerphoneOn(speakerOn);
            } catch (Exception ignored2) {
            }
        }
    }

    private String detectAudioRouteName() {
        if (audioManager == null) return preferredSpeakerOn ? "speaker" : "earpiece";
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                AudioDeviceInfo dev = audioManager.getCommunicationDevice();
                if (dev != null) {
                    int t = dev.getType();
                    if (t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || t == AudioDeviceInfo.TYPE_BLE_HEADSET) return "bluetooth";
                    if (t == AudioDeviceInfo.TYPE_WIRED_HEADSET || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || t == AudioDeviceInfo.TYPE_USB_HEADSET) return "wired";
                    if (t == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) return "speaker";
                    if (t == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) return "earpiece";
                }
            }
            return audioManager.isSpeakerphoneOn() ? "speaker" : "earpiece";
        } catch (Exception ignored) {
            return preferredSpeakerOn ? "speaker" : "earpiece";
        }
    }

    private void showBrandedRetryScreen(final WebView view, final String retryUrl, final String reason) {
        final String safeUrl = ((retryUrl != null && !retryUrl.isEmpty()) ? retryUrl : DEFAULT_SERVER_URL)
                .replace("\\", "")
                .replace("'", "")
                .replace("\"", "");
        final String safeReason = (reason != null)
                ? reason.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                : "Connection error";
        final String html = "<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'>" +
                "<style>body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:radial-gradient(circle at 50% 20%,#2e1065,#07051a 70%);color:#fff;font-family:system-ui,sans-serif;text-align:center;padding:24px}" +
                ".card{max-width:340px;width:100%;background:rgba(255,255,255,.07);border:1px solid rgba(168,85,247,.35);border-radius:24px;padding:28px 22px;box-shadow:0 20px 60px rgba(0,0,0,.6)}" +
                "h1{margin:0 0 8px;font-size:22px}p{margin:0 0 18px;font-size:13px;color:#cbd5e1;line-height:1.5}" +
                "button{background:linear-gradient(135deg,#9333ea,#2563eb);color:#fff;border:none;border-radius:14px;padding:13px 28px;font-size:15px;font-weight:700;width:100%}</style></head>" +
                "<body><div class='card'><h1>MISKAT WIRE</h1><p>" + safeReason + "<br>Check internet connection or make sure the live app is published, then tap Retry.</p>" +
                "<button onclick=\"location.href='" + safeUrl + "'\">Retry Connection</button></div></body></html>";
        runOnUiThread(() -> {
            try {
                view.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null);
            } catch (Exception ignored) {
            }
        });
    }

    private void createNotificationChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager mgr = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (mgr == null) return;

        NotificationChannel msgChannel = new NotificationChannel(
                "mw_messages",
                "Messages",
                NotificationManager.IMPORTANCE_HIGH
        );
        msgChannel.setDescription("MISKAT WIRE message alerts");
        msgChannel.enableVibration(true);
        msgChannel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        mgr.createNotificationChannel(msgChannel);

        NotificationChannel callChannel = new NotificationChannel(
                "mw_calls",
                "Incoming Calls",
                NotificationManager.IMPORTANCE_HIGH
        );
        callChannel.setDescription("MISKAT WIRE incoming voice & video calls");
        callChannel.enableVibration(true);
        callChannel.setVibrationPattern(new long[]{0, 450, 150, 450, 150, 450});
        callChannel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        Uri ringtoneUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
        if (ringtoneUri != null) {
            AudioAttributes audioAttrs = new AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .build();
            callChannel.setSound(ringtoneUri, audioAttrs);
        }
        mgr.createNotificationChannel(callChannel);
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (isCallActive && "video".equals(activeCallType) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            enterVideoPip();
        }
    }

    @Override
    public void onDestroy() {
        if (isCallActive) {
            configureAudioForCall(false, false);
        }
        super.onDestroy();
    }

    private void enterVideoPip() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                PictureInPictureParams params = new PictureInPictureParams.Builder()
                        .setAspectRatio(new Rational(9, 16))
                        .build();
                enterPictureInPictureMode(params);
            } catch (Exception ignored) {
            }
        }
    }

    private void syncCallForegroundService(boolean active, String callType, String displayName) {
        Intent svcIntent = new Intent(this, MiskatCallForegroundService.class);
        if (active) {
            svcIntent.putExtra(MiskatCallForegroundService.EXTRA_CALL_TYPE, callType);
            svcIntent.putExtra(MiskatCallForegroundService.EXTRA_DISPLAY_NAME, displayName);
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(svcIntent);
                } else {
                    startService(svcIntent);
                }
            } catch (Exception ignored) {
            }
        } else {
            try {
                stopService(svcIntent);
            } catch (Exception ignored) {
            }
        }
    }

    private class MiskatNativeBridge {
        @JavascriptInterface
        public void setCallActive(boolean active, String callType, String displayName) {
            isCallActive = active;
            activeCallType = callType != null ? callType : "audio";
            activeCallName = displayName != null ? displayName : "MISKAT WIRE";
            runOnUiThread(() -> {
                configureAudioForCall(active, preferredSpeakerOn);
                syncCallForegroundService(active, activeCallType, activeCallName);
            });
        }

        @JavascriptInterface
        public void setSpeakerphone(boolean enabled) {
            runOnUiThread(() -> applyAudioRouting(enabled));
        }

        @JavascriptInterface
        public String getAudioRoute() {
            return detectAudioRouteName();
        }

        @JavascriptInterface
        public void ensureCallPermissions(boolean needsVideo) {
            runOnUiThread(() -> requestMissingCallPermissions(needsVideo));
        }

        @JavascriptInterface
        public void exitApp() {
            runOnUiThread(() -> {
                if (isCallActive) {
                    moveTaskToBack(true);
                } else {
                    finish();
                }
            });
        }

        @JavascriptInterface
        public void enterPipNow() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    enterVideoPip();
                }
            });
        }

        @JavascriptInterface
        public void openBatterySettings() {
            runOnUiThread(() -> {
                try {
                    Intent intent = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
                    intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(intent);
                } catch (Exception e) {
                    try {
                        Intent fallback = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                        fallback.setData(Uri.parse("package:" + getPackageName()));
                        fallback.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(fallback);
                    } catch (Exception ignored) {
                    }
                }
            });
        }

        @JavascriptInterface
        public void openNotificationSettings() {
            runOnUiThread(() -> {
                try {
                    Intent intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                    intent.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
                    intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(intent);
                } catch (Exception ignored) {
                }
            });
        }
    }
}
