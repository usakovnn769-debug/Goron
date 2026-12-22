package ru.doronkino.garden;

import android.app.Activity;
import android.os.StatFs;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class LocalModelBridge {
    private static final long MODEL_SIZE = 986_048_768L;
    private static final String MODEL_URL =
            "https://huggingface.co/bartowski/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/Qwen2.5-1.5B-Instruct-Q4_K_M.gguf";
    private static final String MODEL_FILE = "Qwen2.5-1.5B-Instruct-Q4_K_M.gguf";

    private final Activity activity;
    private final WebView webView;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ExecutorService cloudExecutor = Executors.newSingleThreadExecutor();
    private final File modelFile;
    private volatile String phase = "checking";
    private volatile String message = "Проверяю локальную модель…";
    private volatile long downloadedBytes;
    private volatile boolean busy;
    private volatile boolean closed;

    static {
        System.loadLibrary("goron_llm");
    }

    private static native boolean nativeLoadModel(String path);
    private static native String nativeGenerate(String prompt, int maxTokens);
    private static native void nativeUnloadModel();

    LocalModelBridge(Activity activity, WebView webView) {
        this.activity = activity;
        this.webView = webView;
        File directory = new File(activity.getFilesDir(), "local-model");
        if (!directory.exists() && !directory.mkdirs()) {
            phase = "error";
            message = "Не удалось создать папку для модели.";
        }
        modelFile = new File(directory, MODEL_FILE);
        if (modelFile.isFile() && modelFile.length() == MODEL_SIZE) {
            loadExistingModel();
        } else {
            phase = "not_downloaded";
            message = "Модель ещё не скачана. Для первой загрузки нужен интернет.";
            if (modelFile.exists()) {
                modelFile.delete();
            }
        }
    }

    @JavascriptInterface
    public String getStatus() {
        JSONObject status = new JSONObject();
        try {
            status.put("phase", phase);
            status.put("message", message);
            status.put("downloadedBytes", downloadedBytes);
            status.put("modelBytes", MODEL_SIZE);
            status.put("progress", MODEL_SIZE == 0 ? 0 : Math.min(100, downloadedBytes * 100 / MODEL_SIZE));
            status.put("ready", "ready".equals(phase));
            status.put("downloaded", modelFile.isFile() && modelFile.length() == MODEL_SIZE);
            status.put("busy", busy);
        } catch (Exception ignored) {
            return "{\"phase\":\"error\",\"message\":\"Не удалось прочитать состояние модели.\"}";
        }
        return status.toString();
    }

    @JavascriptInterface
    public synchronized void downloadModel() {
        if (busy || closed || "ready".equals(phase)) {
            return;
        }
        busy = true;
        phase = "downloading";
        message = "Подготовка загрузки модели…";
        downloadedBytes = 0;
        executor.execute(() -> {
            File partial = new File(modelFile.getParentFile(), MODEL_FILE + ".part");
            try {
                StatFs storage = new StatFs(modelFile.getParent());
                long freeBytes = storage.getAvailableBytes();
                if (freeBytes < MODEL_SIZE + 150_000_000L) {
                    throw new IllegalStateException("Нужно освободить не менее 1,2 ГБ памяти и попробовать снова.");
                }

                HttpURLConnection connection = (HttpURLConnection) new URL(MODEL_URL).openConnection();
                connection.setConnectTimeout(20_000);
                connection.setReadTimeout(45_000);
                connection.setInstanceFollowRedirects(true);
                connection.setRequestProperty("User-Agent", "DoronkinoAndroid/1.3");
                try {
                    int response = connection.getResponseCode();
                    if (response != HttpURLConnection.HTTP_OK) {
                        throw new IllegalStateException("Сервер модели ответил кодом " + response + ".");
                    }
                    long contentLength = connection.getContentLengthLong();
                    if (contentLength > 0 && contentLength != MODEL_SIZE) {
                        throw new IllegalStateException("Размер модели на сервере изменился. Загрузка остановлена для проверки.");
                    }
                    try (InputStream input = new BufferedInputStream(connection.getInputStream());
                         FileOutputStream output = new FileOutputStream(partial)) {
                        byte[] buffer = new byte[1024 * 1024];
                        int count;
                        while (!closed && (count = input.read(buffer)) != -1) {
                            downloadedBytes += count;
                            if (downloadedBytes > MODEL_SIZE) {
                                throw new IllegalStateException("Файл больше ожидаемого размера. Загрузка остановлена.");
                            }
                            output.write(buffer, 0, count);
                        }
                        output.getFD().sync();
                    }
                } finally {
                    connection.disconnect();
                }

                if (closed) {
                    throw new IllegalStateException("Загрузка отменена.");
                }
                if (partial.length() != MODEL_SIZE || !hasGgufHeader(partial)) {
                    throw new IllegalStateException("Скачанный файл не прошёл проверку формата/размера. Удалите его и повторите загрузку.");
                }
                if (modelFile.exists() && !modelFile.delete()) {
                    throw new IllegalStateException("Не удалось заменить старый файл модели.");
                }
                if (!partial.renameTo(modelFile)) {
                    throw new IllegalStateException("Не удалось сохранить файл модели.");
                }
                phase = "loading";
                message = "Модель скачана. Запускаю на телефоне…";
                loadModel();
            } catch (Exception error) {
                partial.delete();
                phase = closed ? "not_downloaded" : "error";
                message = closed ? "Загрузка отменена." : error.getMessage();
            } finally {
                busy = false;
            }
        });
    }

    @JavascriptInterface
    public void generate(String requestId, String prompt) {
        if (closed || !"ready".equals(phase)) {
            postReply(requestId, "", "Сначала скачайте и запустите локальную модель.");
            return;
        }
        if (prompt == null || prompt.trim().isEmpty() || prompt.length() > 18_000) {
            postReply(requestId, "", "Запрос слишком длинный для локальной модели.");
            return;
        }
        executor.execute(() -> {
            try {
                String answer = nativeGenerate(prompt, 160);
                if (answer == null || answer.trim().isEmpty()) {
                    postReply(requestId, "", "Локальная модель не сгенерировала ответ. Попробуйте сократить вопрос.");
                } else {
                    postReply(requestId, answer, null);
                }
            } catch (Exception error) {
                postReply(requestId, "", error.getMessage() == null ? "Ошибка локальной генерации." : error.getMessage());
            }
        });
    }

    /** Совместимость со старым JS: сохраняет ключ GigaChat. */
    @JavascriptInterface
    public String saveYandexCredentials(String apiKey, String folderId) {
        return saveGigaChatKey(apiKey);
    }

    @JavascriptInterface
    public String saveGigaChatKey(String authorizationKey) {
        if (closed || authorizationKey == null || authorizationKey.trim().length() < 20
                || authorizationKey.length() > 2048) {
            return "{\"ok\":false,\"message\":\"Проверьте Authorization Key GigaChat: скопируйте ключ целиком.\"}";
        }
        try {
            JSONObject credentials = new JSONObject()
                    .put("auth_key", authorizationKey.trim())
                    .put("access_token", "")
                    .put("expires_at", 0L);
            CloudAIStorage.put(activity, "giga_credentials", credentials.toString());
            CloudAIStorage.remove(activity, "yandex_credentials");
            CloudAIStorage.remove(activity, "api_key");
            String dailyPrompt = CloudAIStorage.get(activity, "daily_prompt");
            if (dailyPrompt != null && !dailyPrompt.isEmpty()) {
                DailyAnalysisScheduler.scheduleNext(activity);
            }
            if (activity instanceof MainActivity) {
                ((MainActivity) activity).runOnUiThread(
                        ((MainActivity) activity)::requestNotificationPermission);
            }
            return "{\"ok\":true,\"message\":\"Ключ GigaChat сохранён в зашифрованном виде на этом телефоне.\"}";
        } catch (Exception error) {
            try {
                return new JSONObject().put("ok", false)
                        .put("message", error.getMessage() == null
                                ? "Не удалось сохранить ключ." : error.getMessage()).toString();
            } catch (Exception ignored) {
                return "{\"ok\":false,\"message\":\"Не удалось сохранить ключ.\"}";
            }
        }
    }

    @JavascriptInterface
    public boolean hasYandexCredentials() {
        return hasGigaChatCredentials();
    }

    @JavascriptInterface
    public boolean hasGigaChatCredentials() {
        try {
            String value = CloudAIStorage.get(activity, "giga_credentials");
            if (value == null || value.isEmpty()) {
                value = CloudAIStorage.get(activity, "yandex_credentials");
            }
            if (value == null || value.isEmpty()) {
                return false;
            }
            JSONObject credentials = new JSONObject(value);
            String key = credentials.optString("auth_key", "");
            if (key.isEmpty()) {
                key = credentials.optString("api_key", "");
            }
            return !key.isEmpty();
        } catch (Exception error) {
            return false;
        }
    }

    @JavascriptInterface
    public void deleteYandexCredentials() {
        deleteGigaChatCredentials();
    }

    @JavascriptInterface
    public void deleteGigaChatCredentials() {
        CloudAIStorage.remove(activity, "giga_credentials");
        CloudAIStorage.remove(activity, "yandex_credentials");
        CloudAIStorage.remove(activity, "api_key");
        CloudAIStorage.remove(activity, "daily_prompt");
        DailyAnalysisScheduler.cancel(activity);
    }

    @JavascriptInterface
    public String scheduleDailyAnalysis(String prompt) {
        if (closed || prompt == null || prompt.trim().isEmpty() || prompt.length() > 12_000) {
            return "{\"ok\":false,\"message\":\"Не удалось подготовить контекст ночного анализа.\"}";
        }
        try {
            CloudAIStorage.put(activity, "daily_prompt", prompt);
            if (hasGigaChatCredentials()) {
                DailyAnalysisScheduler.scheduleNext(activity);
                return "{\"ok\":true,\"message\":\"Ежедневный анализ запланирован около полуночи.\"}";
            }
            DailyAnalysisScheduler.cancel(activity);
            return "{\"ok\":false,\"message\":\"Сохраните ключ GigaChat, чтобы включить ночной анализ.\"}";
        } catch (Exception error) {
            try {
                return new JSONObject().put("ok", false)
                        .put("message", error.getMessage() == null
                                ? "Не удалось сохранить настройки ежедневного анализа." : error.getMessage()).toString();
            } catch (Exception ignored) {
                return "{\"ok\":false,\"message\":\"Не удалось сохранить настройки ежедневного анализа.\"}";
            }
        }
    }

    @JavascriptInterface
    public String getDailyReport() {
        try {
            String report = CloudAIStorage.get(activity, "daily_report");
            return report == null ? "" : report;
        } catch (Exception error) {
            return "";
        }
    }

    /** Совместимость со старым JS: внутри вызывается GigaChat. */
    @JavascriptInterface
    public void generateYandexGPT(String requestId, String prompt) {
        generateGigaChat(requestId, prompt);
    }

    @JavascriptInterface
    public void generateGigaChat(String requestId, String prompt) {
        if (closed || prompt == null || prompt.trim().isEmpty() || prompt.length() > 24_000) {
            postReply(requestId, "", "Запрос пустой или слишком длинный для GigaChat.");
            return;
        }
        cloudExecutor.execute(() -> {
            try {
                postReply(requestId, GigaChatClient.generate(activity, prompt), null);
            } catch (Exception error) {
                postReply(requestId, "", error.getMessage() == null
                        ? "Не удалось связаться с GigaChat." : error.getMessage());
            }
        });
    }

    @JavascriptInterface
    public synchronized void deleteModel() {
        if (busy || closed) {
            return;
        }
        busy = true;
        phase = "loading";
        message = "Закрываю модель…";
        executor.execute(() -> {
            try {
                nativeUnloadModel();
                if (modelFile.exists() && !modelFile.delete()) {
                    throw new IllegalStateException("Не удалось удалить файл модели.");
                }
                phase = "not_downloaded";
                message = "Модель удалена с телефона.";
                downloadedBytes = 0;
            } catch (Exception error) {
                phase = "error";
                message = error.getMessage();
            } finally {
                busy = false;
            }
        });
    }

    void close() {
        closed = true;
        executor.shutdownNow();
        cloudExecutor.shutdownNow();
    }

    private void loadExistingModel() {
        phase = "loading";
        message = "Загружаю модель с телефона…";
        busy = true;
        executor.execute(this::loadModel);
    }

    private void loadModel() {
        try {
            if (!nativeLoadModel(modelFile.getAbsolutePath())) {
                throw new IllegalStateException("Телефон не смог загрузить модель. Проверьте свободную память.");
            }
            phase = "ready";
            message = "Локальная модель готова. Вопросы и данные остаются на телефоне.";
        } catch (Exception error) {
            phase = "error";
            message = error.getMessage() == null ? "Не удалось запустить локальную модель." : error.getMessage();
        } finally {
            busy = false;
        }
    }

    private boolean hasGgufHeader(File file) {
        byte[] header = new byte[4];
        try (FileInputStream input = new FileInputStream(file)) {
            return input.read(header) == 4 && header[0] == 'G' && header[1] == 'G'
                    && header[2] == 'U' && header[3] == 'F';
        } catch (Exception ignored) {
            return false;
        }
    }

    private void postReply(String requestId, String answer, String error) {
        if (closed) {
            return;
        }
        webView.post(() -> {
            if (closed) {
                return;
            }
            String script = "window.onLocalModelReply&&window.onLocalModelReply("
                    + JSONObject.quote(requestId == null ? "" : requestId) + ","
                    + JSONObject.quote(answer == null ? "" : answer) + ","
                    + (error == null ? "null" : JSONObject.quote(error)) + ")";
            webView.evaluateJavascript(script, null);
        });
    }
}
