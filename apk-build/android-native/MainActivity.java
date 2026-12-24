package com.miskatwire.chat;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PictureInPictureParams;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Rational;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;

import com.getcapacitor.BridgeActivity;
import com.getcapacitor.BridgeWebViewClient;

public class MainActivity extends BridgeActivity {
    private static final String DEFAULT_SERVER_URL = "https://mishkat-bd-8900.ai.studio";
    private volatile boolean isCallActive = false;
    private volatile String activeCallType = "audio";
    private volatile String activeCallName = "MISKAT WIRE";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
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

        try {
            if (this.bridge != null && this.bridge.getWebView() != null) {
                final WebView webView = this.bridge.getWebView();
                final String rawUrl = this.bridge.getServerUrl();
                final String targetUrl = (rawUrl != null && !rawUrl.isEmpty()) ? rawUrl : DEFAULT_SERVER_URL;
                webView.getSettings().setMediaPlaybackRequiresUserGesture(false);
                webView.addJavascriptInterface(new MiskatNativeBridge(), "MiskatNative");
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
            runOnUiThread(() -> syncCallForegroundService(active, activeCallType, activeCallName));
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
