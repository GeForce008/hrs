package app.wochenplan.rs;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebChromeClient;
import android.webkit.ValueCallback;
import android.net.Uri;


/**
 * Wochenplan R&S als installierbare Android-App.
 *
 * Die Oberfläche ist die bestehende Web-App (index.html in den Assets),
 * damit Web- und App-Version identisch bleiben. Synchronisation läuft
 * wie bisher über Firebase Firestore, von überall mit Internet.
 *
 * Native Push-Nachrichten (FCM) kommen dazu, sobald die echte
 * google-services.json aus der Firebase-Konsole vorliegt; die
 * JS-Bridge unten ist die Übergabestelle für das native Token.
 */
public class MainActivity extends Activity {

    private WebView webView;
    private android.speech.tts.TextToSpeech tts;
    private boolean ttsReady = false;
    private String pendingSpeech = null;
    private ValueCallback<Uri[]> filePathCallback = null;
    private Uri cameraPhotoUri = null;

    /** Brücke zwischen nativer App und Web-Oberfläche. */
    public class NativeBridge {
        @JavascriptInterface
        public String getPlatform() {
            return "android";
        }

        /**
         * Natives FCM-Token, sobald Firebase Messaging nativ eingebunden ist.
         * Leer, solange google-services.json fehlt; die Web-App nutzt dann
         * den Web-Push-Weg bzw. In-App-Hinweise.
         */
        @JavascriptInterface
        public String getPushToken() {
            return "";
        }

        /** Native Sprachausgabe (deutsch) für das Unverschämt-Spiel. */
        @JavascriptInterface
        public void speak(String text) {
            runOnUiThread(() -> speakNative(text));
        }

        @JavascriptInterface
        public void stopSpeaking() {
            runOnUiThread(() -> {
                if (tts != null) tts.stop();
            });
        }

        @JavascriptInterface
        public void requestNotificationPermission() {
            runOnUiThread(() -> requestNotificationPermissionIfNeeded());
        }

        /** Fragt Kamera-/Foto-Berechtigung ab, bevor der Foto-Knopf gedrückt wird. */
        @JavascriptInterface
        public void requestCameraPermission() {
            runOnUiThread(() -> {
                java.util.List<String> needed = new java.util.ArrayList<>();
                if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    needed.add(Manifest.permission.CAMERA);
                }
                if (Build.VERSION.SDK_INT >= 33
                        && checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) != PackageManager.PERMISSION_GRANTED) {
                    needed.add(Manifest.permission.READ_MEDIA_IMAGES);
                }
                if (!needed.isEmpty()) {
                    requestPermissions(needed.toArray(new String[0]), 4712);
                }
            });
        }

        /** Echte Android-Benachrichtigung (auch wenn die App im Hintergrund läuft). */
        @JavascriptInterface
        public void showNotification(String title, String body) {
            runOnUiThread(() -> showNativeNotification(title, body));
        }

        /**
         * Holt eine URL nativ (z. B. Chefkoch-API) und gibt das Ergebnis
         * per Callback an die Web-App zurück. Nötig, weil Chefkoch
         * Browser-Anfragen aus der App per CORS blockt.
         */
        @JavascriptInterface
        public void fetchUrl(String url, String callbackId) {
            new Thread(() -> {
                String result = null;
                try {
                    java.net.HttpURLConnection conn = (java.net.HttpURLConnection)
                            new java.net.URL(url).openConnection();
                    conn.setConnectTimeout(8000);
                    conn.setReadTimeout(8000);
                    conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) WochenplanRS");
                    conn.setRequestProperty("Accept", "application/json");
                    conn.setRequestProperty("Accept-Encoding", "identity");
                    conn.setInstanceFollowRedirects(true);
                    int code = conn.getResponseCode();
                    if (code != 200) result = "__HTTP_" + code + "__";
                    if (code == 200) {
                        java.io.BufferedReader reader = new java.io.BufferedReader(
                                new java.io.InputStreamReader(conn.getInputStream(), "UTF-8"));
                        StringBuilder sb = new StringBuilder();
                        String line;
                        while ((line = reader.readLine()) != null) sb.append(line);
                        reader.close();
                        result = sb.toString();
                    }
                } catch (Exception ignored) {
                }
                final String payload = result;
                runOnUiThread(() -> {
                    if (webView == null) return;
                    String js = "window.__nativeFetchResult && window.__nativeFetchResult("
                            + org.json.JSONObject.quote(callbackId) + ", "
                            + (payload == null ? "null" : org.json.JSONObject.quote(payload)) + ")";
                    webView.evaluateJavascript(js, null);
                });
            }).start();
        }

        /** App neu laden und dabei nach Updates schauen (alle 6 Stunden). */
        @JavascriptInterface
        public void refreshApp() {
            runOnUiThread(() -> {
                checkForUpdate();
                if (webView != null) webView.reload();
            });
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        webView = new WebView(this);
        setContentView(webView);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);

        webView.addJavascriptInterface(new NativeBridge(), "NativeBridge");

        // Foto-/Dateiauswahl (Kamera oder Galerie) für den Lagerbestand.
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (filePathCallback != null) filePathCallback.onReceiveValue(null);
                filePathCallback = callback;
                try {
                    Intent gallery = new Intent(Intent.ACTION_GET_CONTENT);
                    gallery.addCategory(Intent.CATEGORY_OPENABLE);
                    gallery.setType("image/*");

                    Intent camera = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
                    try {
                        android.content.ContentValues values = new android.content.ContentValues();
                        values.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME,
                                "wochenplan_" + System.currentTimeMillis() + ".jpg");
                        values.put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                        if (Build.VERSION.SDK_INT >= 29) {
                            values.put(android.provider.MediaStore.Images.Media.RELATIVE_PATH,
                                    "Pictures/Wochenplan");
                        }
                        cameraPhotoUri = getContentResolver().insert(
                                android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                        if (cameraPhotoUri != null) {
                            camera.putExtra(android.provider.MediaStore.EXTRA_OUTPUT, cameraPhotoUri);
                            camera.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                                    | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        }
                    } catch (Exception ignored) {
                        cameraPhotoUri = null;
                    }

                    Intent chooser = Intent.createChooser(gallery, "Foto auswählen oder machen");
                    chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, new Intent[]{camera});
                    startActivityForResult(chooser, 4711);
                } catch (Exception e) {
                    filePathCallback = null;
                    return false;
                }
                return true;
            }
        });

        // Assets unter einer echten https-Origin ausliefern, damit
        // localStorage und Firebase-Sync wie im Browser funktionieren.
        // Bewusst ohne AndroidX-Abhängigkeit, nur Framework-Mittel.
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                android.net.Uri url = request.getUrl();
                if ("appassets.androidplatform.net".equals(url.getHost())
                        && url.getPath() != null && url.getPath().startsWith("/assets/")) {
                    String name = url.getPath().substring("/assets/".length());
                    if (!name.contains("..")) {
                        try {
                            // Heruntergeladenes Update hat Vorrang vor den Assets.
                            java.io.File update = new java.io.File(getFilesDir(), "update-index.html");
                            if ("index.html".equals(name) && update.exists()) {
                                return new WebResourceResponse("text/html", "UTF-8",
                                        new java.io.FileInputStream(update));
                            }
                            java.io.InputStream stream = getAssets().open(name);
                            return new WebResourceResponse(mimeType(name), "UTF-8", stream);
                        } catch (java.io.IOException ignored) {
                            // Fällt auf normales Laden zurück (404).
                        }
                    }
                }
                return null;
            }
        });

        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState);
        } else {
            webView.loadUrl("https://appassets.androidplatform.net/assets/index.html");
        }

        requestNotificationPermissionIfNeeded();
        initTts();
        checkForUpdate();
    }

    /**
     * Selbst-Update: Beim Öffnen wird die aktuelle index.html von GitHub
     * geprüft. Ist sie neuer als die installierte, wird sie gespeichert
     * und die App lädt sie sofort. So ist keine neue APK-Installation
     * für Oberflächen-/Spiellogik-Updates nötig.
     */
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 4711 && filePathCallback != null) {
            Uri[] result = null;
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                result = new Uri[]{data.getData()};
            } else if (resultCode == RESULT_OK && cameraPhotoUri != null) {
                result = new Uri[]{cameraPhotoUri};
            }
            cameraPhotoUri = null;
            filePathCallback.onReceiveValue(result);
            filePathCallback = null;
        }
    }

    private void showNativeNotification(String title, String body) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            String channelId = "wochenplan";
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel channel = new NotificationChannel(
                        channelId, "Wochenplan Hinweise", NotificationManager.IMPORTANCE_HIGH);
                channel.setDescription("Termine, neue Einträge und Partner-Aktivität");
                nm.createNotificationChannel(channel);
            }
            Intent intent = new Intent(this, MainActivity.class);
            intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pending = PendingIntent.getActivity(this, 0, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(this, channelId)
                    : new Notification.Builder(this);
            Notification notification = builder
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setStyle(new Notification.BigTextStyle().bigText(body))
                    .setContentIntent(pending)
                    .setAutoCancel(true)
                    .build();
            nm.notify((int) (System.currentTimeMillis() % 100000), notification);
        } catch (Exception ignored) {
        }
    }

    private void checkForUpdate() {
        new Thread(() -> {
            try {
                java.net.URL url = new java.net.URL(
                        "https://raw.githubusercontent.com/GeForce008/hrs/main/index.html");
                java.net.HttpURLConnection conn = (java.net.HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(10000);
                conn.setRequestProperty("Cache-Control", "no-cache");
                if (conn.getResponseCode() != 200) return;
                java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
                try (java.io.InputStream in = conn.getInputStream()) {
                    byte[] chunk = new byte[8192];
                    int n;
                    while ((n = in.read(chunk)) > 0) buffer.write(chunk, 0, n);
                }
                String html = buffer.toString("UTF-8");
                String remoteVersion = parseAppVersion(html);
                if (remoteVersion == null) return;
                String currentVersion = currentAppVersion();
                if (compareVersions(remoteVersion, currentVersion) <= 0) return;
                java.io.File update = new java.io.File(getFilesDir(), "update-index.html");
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(update)) {
                    out.write(buffer.toByteArray());
                }
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(
                        new java.io.File(getFilesDir(), "update-version.txt"))) {
                    out.write(remoteVersion.getBytes("UTF-8"));
                }
                runOnUiThread(() -> {
                    android.widget.Toast.makeText(this,
                            "Update " + remoteVersion + " geladen", android.widget.Toast.LENGTH_LONG).show();
                    webView.loadUrl("https://appassets.androidplatform.net/assets/index.html");
                });
            } catch (Exception ignored) {
                // Offline oder kein Update: installierte Version läuft weiter.
            }
        }).start();
    }

    private String currentAppVersion() {
        try {
            java.io.File versionFile = new java.io.File(getFilesDir(), "update-version.txt");
            if (versionFile.exists()) {
                return new String(java.nio.file.Files.readAllBytes(versionFile.toPath()), "UTF-8").trim();
            }
            try (java.io.InputStream in = getAssets().open("index.html")) {
                java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                int n;
                while ((n = in.read(chunk)) > 0 && buffer.size() < 200000) buffer.write(chunk, 0, n);
                String v = parseAppVersion(buffer.toString("UTF-8"));
                return v != null ? v : "0.0.0";
            }
        } catch (Exception e) {
            return "0.0.0";
        }
    }

    private static String parseAppVersion(String html) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("name=\"app-version\" content=\"([0-9.]+)\"").matcher(html);
        return m.find() ? m.group(1) : null;
    }

    private static int compareVersions(String a, String b) {
        String[] pa = a.split("\\.");
        String[] pb = b.split("\\.");
        for (int i = 0; i < Math.max(pa.length, pb.length); i++) {
            int va = i < pa.length ? Integer.parseInt(pa[i]) : 0;
            int vb = i < pb.length ? Integer.parseInt(pb[i]) : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        return 0;
    }

    private static String mimeType(String name) {
        if (name.endsWith(".html")) return "text/html";
        if (name.endsWith(".js")) return "text/javascript";
        if (name.endsWith(".css")) return "text/css";
        if (name.endsWith(".png")) return "image/png";
        if (name.endsWith(".mp3")) return "audio/mpeg";
        if (name.endsWith(".webmanifest") || name.endsWith(".json")) return "application/json";
        return "application/octet-stream";
    }

    private void initTts() {
        tts = new android.speech.tts.TextToSpeech(this, status -> {
            if (status == android.speech.tts.TextToSpeech.SUCCESS) {
                int result = tts.setLanguage(java.util.Locale.GERMANY);
                ttsReady = result != android.speech.tts.TextToSpeech.LANG_MISSING_DATA
                        && result != android.speech.tts.TextToSpeech.LANG_NOT_SUPPORTED;
                if (ttsReady && pendingSpeech != null) {
                    speakNative(pendingSpeech);
                    pendingSpeech = null;
                }
            }
        });
    }

    private void speakNative(String text) {
        if (text == null || text.isEmpty()) return;
        if (!ttsReady) {
            pendingSpeech = text;
            return;
        }
        tts.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "unv-tts");
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1001);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        webView.saveState(outState);
    }

    @Override
    public void onBackPressed() {
        if (webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (tts != null) {
            tts.stop();
            tts.shutdown();
        }
        if (webView != null) {
            webView.destroy();
        }
        super.onDestroy();
    }
}
