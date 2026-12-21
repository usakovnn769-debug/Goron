package ru.doronkino.garden;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

final class YandexGPTClient {
    private static final String ENDPOINT =
            "https://llm.api.cloud.yandex.net/foundationModels/v1/completion";

    private YandexGPTClient() {}

    static String generate(Context context, String prompt) throws Exception {
        String savedCredentials = CloudAIStorage.get(context, "yandex_credentials");
        if (savedCredentials == null || savedCredentials.trim().isEmpty()) {
            throw new IllegalStateException("Сначала настройте YandexGPT.");
        }
        JSONObject credentials = new JSONObject(savedCredentials);
        String apiKey = credentials.optString("api_key", "");
        String folderId = credentials.optString("folder_id", "");
        if (apiKey.isEmpty() || folderId.isEmpty()) {
            throw new IllegalStateException("Проверьте API-ключ и ID каталога Yandex Cloud.");
        }

        JSONObject body = new JSONObject()
                .put("modelUri", "gpt://" + folderId + "/yandexgpt/latest")
                .put("completionOptions", new JSONObject()
                        .put("stream", false)
                        .put("temperature", 0.35)
                        .put("maxTokens", "700"))
                .put("messages", new JSONArray()
                        .put(new JSONObject().put("role", "user").put("text", prompt)));

        HttpURLConnection connection = (HttpURLConnection) new URL(ENDPOINT).openConnection();
        connection.setRequestMethod("POST");
        connection.setConnectTimeout(20_000);
        connection.setReadTimeout(90_000);
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        connection.setRequestProperty("Authorization", "Api-Key " + apiKey);
        connection.setRequestProperty("x-folder-id", folderId);
        try {
            byte[] request = body.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(request);
            }
            int status = connection.getResponseCode();
            InputStream responseStream = status >= 200 && status < 300
                    ? connection.getInputStream() : connection.getErrorStream();
            String response = readAll(responseStream);
            if (status < 200 || status >= 300) {
                throw new IllegalStateException(apiError(status, response));
            }

            JSONObject result = new JSONObject(response).optJSONObject("result");
            JSONArray alternatives = result == null ? null : result.optJSONArray("alternatives");
            JSONObject first = alternatives == null || alternatives.length() == 0
                    ? null : alternatives.optJSONObject(0);
            JSONObject message = first == null ? null : first.optJSONObject("message");
            String answer = message == null ? "" : message.optString("text", "").trim();
            if (answer.isEmpty()) {
                throw new IllegalStateException("YandexGPT вернула пустой ответ. Попробуйте изменить вопрос.");
            }
            return answer;
        } finally {
            connection.disconnect();
        }
    }

    private static String apiError(int status, String response) {
        String detail = "HTTP " + status;
        try {
            JSONObject error = new JSONObject(response);
            detail = error.optString("message", error.optString("error", detail));
        } catch (Exception ignored) {
            // The provider may return a non-JSON error body.
        }
        if (status == 401 || status == 403) {
            return "Yandex Cloud не принял ключ или у него нет доступа к каталогу. Проверьте ключ и роли.";
        }
        if (status == 402) {
            return "Yandex Cloud не разрешил запрос: проверьте платёжный аккаунт и доступный баланс.";
        }
        if (status == 429) {
            return "Лимит запросов YandexGPT исчерпан. Проверьте квоты Yandex Cloud и попробуйте позже.";
        }
        return "Ошибка YandexGPT (HTTP " + status + "): " + detail;
    }

    private static String readAll(InputStream input) throws Exception {
        if (input == null) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(input, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                text.append(line);
            }
        }
        return text.toString();
    }
}
