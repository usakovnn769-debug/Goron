package ru.doronkino.garden;

import android.util.AtomicFile;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.ByteArrayOutputStream;
import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {
    private static final String TAG = "DoronkinoMain";
    private static final int REQ_CREATE = 9101;
    private static final int REQ_OPEN = 9102;

    private WebView web;
    private LocalModelBridge localModelBridge;
    private String pendingExportJson;

    void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 704);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setMediaPlaybackRequiresUserGesture(false);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if ("file".equals(uri.getScheme())
                        && uri.getPath() != null
                        && uri.getPath().startsWith("/android_asset/")) {
                    return false;
                }
                if ("https".equals(uri.getScheme()) || "http".equals(uri.getScheme())) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, uri));
                    } catch (ActivityNotFoundException error) {
                        Toast.makeText(MainActivity.this,
                                "Не найдено приложение для открытия ссылки.",
                                Toast.LENGTH_LONG).show();
                    }
                }
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient());

        localModelBridge = new LocalModelBridge(this, web);
        web.addJavascriptInterface(localModelBridge, "DoronkinoLocalAI");
        web.addJavascriptInterface(new FileBridge(), "DoronkinoFiles");

        web.loadUrl("file:///android_asset/index.html");

        // JobScheduler сохраняет задания, но при первом запуске/обновлении
        // восстанавливаем расписание из уже сохранённых зашифрованных настроек.
        restoreDailyAnalysisSchedule();
    }

    private void restoreDailyAnalysisSchedule() {
        Thread thread = new Thread(() -> {
            try {
                String prompt = CloudAIStorage.get(this, "daily_prompt");
                String rawCredentials = CloudAIStorage.get(this, "giga_credentials");

                if (prompt == null || prompt.trim().isEmpty()
                        || rawCredentials == null || rawCredentials.trim().isEmpty()) {
                    DailyAnalysisScheduler.cancel(this);
                    return;
                }

                JSONObject credentials = new JSONObject(rawCredentials);
                String authKey = credentials.optString("auth_key", "").trim();
                if (authKey.isEmpty()) {
                    DailyAnalysisScheduler.cancel(this);
                    return;
                }

                DailyAnalysisScheduler.scheduleNext(this);
            } catch (Exception error) {
                // Не удаляем сохранённые настройки и не сбрасываем базу при ошибке чтения.
                Log.w(TAG, "Не удалось восстановить расписание ежедневного анализа", error);
            }
        }, "doronkino-restore-daily-schedule");
        thread.setDaemon(true);
        thread.start();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null || web == null) {
            return;
        }
        Uri uri = data.getData();
        try {
            if (requestCode == REQ_CREATE) {
                if (pendingExportJson == null) {
                    return;
                }
                try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                    if (out == null) {
                        throw new IllegalStateException("Не удалось открыть файл для записи.");
                    }
                    out.write(pendingExportJson.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
                pendingExportJson = null;
                web.evaluateJavascript(
                        "window.onDoronkinoFile&&window.onDoronkinoFile('export-ok')", null);
            } else if (requestCode == REQ_OPEN) {
                StringBuilder sb = new StringBuilder();
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    if (in == null) {
                        throw new IllegalStateException("Не удалось открыть выбранный файл.");
                    }
                    try (BufferedReader br = new BufferedReader(
                            new InputStreamReader(in, StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = br.readLine()) != null) {
                            sb.append(line).append('\n');
                        }
                    }
                }
                String quoted = JSONObject.quote(sb.toString());
                web.evaluateJavascript(
                        "window.onDoronkinoFile&&window.onDoronkinoFile('import'," + quoted + ")",
                        null);
            }
        } catch (Exception e) {
            String msg = JSONObject.quote(
                    e.getMessage() == null ? "Ошибка файла" : e.getMessage());
            web.evaluateJavascript(
                    "window.onDoronkinoFile&&window.onDoronkinoFile('error'," + msg + ")", null);
        }
    }

    @Override
    protected void onDestroy() {
        if (localModelBridge != null) {
            localModelBridge.close();
        }
        if (web != null) {
            web.removeJavascriptInterface("DoronkinoLocalAI");
            web.removeJavascriptInterface("DoronkinoFiles");
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
        } else {
            super.onBackPressed();
        }
    }

    private final class FileBridge {
        @JavascriptInterface
        public void exportBackup(String json) {
            pendingExportJson = json;
            runOnUiThread(() -> {
                Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("application/json");
                intent.putExtra(Intent.EXTRA_TITLE, "doronkino-backup.json");
                try {
                    startActivityForResult(intent, REQ_CREATE);
                } catch (ActivityNotFoundException e) {
                    Toast.makeText(MainActivity.this,
                            "На телефоне нет приложения для сохранения файла.",
                            Toast.LENGTH_LONG).show();
                }
            });
        }

        @JavascriptInterface
        public void importBackup() {
            runOnUiThread(() -> {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                try {
                    startActivityForResult(intent, REQ_OPEN);
                } catch (ActivityNotFoundException e) {
                    Toast.makeText(MainActivity.this,
                            "На телефоне нет приложения для выбора файла.",
                            Toast.LENGTH_LONG).show();
                }
            });
        }

        @JavascriptInterface
        public boolean saveAutomaticBackup(String json) {
            if (json == null || json.isEmpty() || json.length() > 4_000_000) {
                return false;
            }

            AtomicFile backup = new AtomicFile(
                    new File(MainActivity.this.getFilesDir(), "garden-database-backup.json"));
            FileOutputStream output = null;

            try {
                output = backup.startWrite();
                output.write(json.getBytes(StandardCharsets.UTF_8));
                output.flush();
                output.getFD().sync();
                backup.finishWrite(output);
                return true;
            } catch (Exception error) {
                if (output != null) {
                    backup.failWrite(output);
                }
                Log.e(TAG, "Не удалось записать автоматическую резервную копию", error);
                return false;
            }
        }

        @JavascriptInterface
                @JavascriptInterface
        public String loadAutomaticBackup() {
            AtomicFile backup = new AtomicFile(
                    new File(MainActivity.this.getFilesDir(), "garden-database-backup.json"));

            try (InputStream input = backup.openRead();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    output.write(buffer, 0, count);
                    if (output.size() > 4_000_000) {
                        Log.e(TAG, "Автоматическая копия превышает допустимый размер");
                        return "";
                    }
                }
                return output.toString("UTF-8");
            } catch (Exception error) {
                Log.w(TAG, "Не удалось прочитать автоматическую резервную копию", error);
                return "";
            }
        }

        @JavascriptInterface
        public boolean saveUndoSnapshot(String json) {
            if (json == null || json.isEmpty() || json.length() > 4_000_000) {
                return false;
            }

            AtomicFile undo = new AtomicFile(
                    new File(MainActivity.this.getFilesDir(), "garden-database-undo.json"));
            FileOutputStream output = null;

            try {
                output = undo.startWrite();
                output.write(json.getBytes(StandardCharsets.UTF_8));
                output.flush();
                output.getFD().sync();
                undo.finishWrite(output);
                return true;
            } catch (Exception error) {
                if (output != null) undo.failWrite(output);
                Log.e(TAG, "Не удалось сохранить точку отмены", error);
                return false;
            }
        }

        @JavascriptInterface
        public String loadUndoSnapshot() {
            AtomicFile undo = new AtomicFile(
                    new File(MainActivity.this.getFilesDir(), "garden-database-undo.json"));

            try (InputStream input = undo.openRead();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    output.write(buffer, 0, count);
                    if (output.size() > 4_000_000) return "";
                }
                return output.toString("UTF-8");
            } catch (Exception error) {
                Log.d(TAG, "Снимок отмены пока отсутствует");
                return "";
            }
        }

        @JavascriptInterface
        public void clearUndoSnapshot() {
            AtomicFile undo = new AtomicFile(
                    new File(MainActivity.this.getFilesDir(), "garden-database-undo.json"));
            try {
                undo.delete();
            } catch (Exception error) {
                Log.w(TAG, "Не удалось удалить использованный снимок отмены", error);
            }
        }
            AtomicFile backup = new AtomicFile(
                    new File(MainActivity.this.getFilesDir(), "garden-database-backup.json"));

            try (InputStream input = backup.openRead();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    output.write(buffer, 0, count);
                    if (output.size() > 4_000_000) {
                        Log.e(TAG, "Автоматическая копия превышает допустимый размер");
                        return "";
                    }
                }
                return output.toString("UTF-8");
            } catch (Exception error) {
                Log.w(TAG, "Не удалось прочитать автоматическую резервную копию", error);
                return "";
            }
        }
    }
}
