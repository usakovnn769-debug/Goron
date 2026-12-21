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

final class GeminiClient {
    private static final String ENDPOINT =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent";

    private GeminiClient() {}

    static String generate(Context context, String prompt) throws Exception {
        String apiKey = CloudAIStorage.get(context, "api_key");
        if (apiKey == null || apiKey.trim().isEmpty()) {
            throw new IllegalStateException("Сначала настройте Gemini API.");
        }

        JSONObject textPart = new JSONObject().put("text", prompt);
        JSONArray parts = new JSONArray().put(textPart);
        JSONObject content = new JSONObject().put("parts", parts);
        JSONObject generationConfig = new JSONObject()
                .put("temperature", 0.35)
                .put("maxOutputTokens", 512);
        JSONObject body = new JSONObject()
                .put("contents", new JSONArray().put(content))
                .put("generationConfig", generationConfig);

        HttpURLConnection connection = (HttpURLConnection) new URL(ENDPOINT).openConnection();
        connection.setRequestMethod("POST");
        connection.setConnectTimeout(20_000);
        connection.setReadTimeout(90_000);
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        connection.setRequestProperty("x-goog-api-key", apiKey);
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
            JSONObject result = new JSONObject(response);
            JSONArray candidates = result.optJSONArray("candidates");
            if (candidates == null || candidates.length() == 0) {
                throw new IllegalStateException("Gemini не вернул ответ. Попробуйте повторить запрос.");
            }
            JSONObject candidate = candidates.getJSONObject(0);
            JSONObject answerContent = candidate.optJSONObject("content");
            JSONArray answerParts = answerContent == null ? null : answerContent.optJSONArray("parts");
            StringBuilder answer = new StringBuilder();
            if (answerParts != null) {
                for (int i = 0; i < answerParts.length(); i++) {
                    String text = answerParts.getJSONObject(i).optString("text", "");
                    if (!text.isEmpty()) {
                        if (answer.length() > 0) {
                            answer.append('\n');
                        }
                        answer.append(text);
                    }
                }
            }
            if (answer.toString().trim().isEmpty()) {
                String reason = candidate.optString("finishReason", "");
                throw new IllegalStateException(reason.isEmpty()
                        ? "Gemini вернул пустой ответ. Попробуйте изменить вопрос."
                        : "Gemini не подготовил текстовый ответ (" + reason + ").");
            }
            return answer.toString().trim();
        } finally {
            connection.disconnect();
        }
    }

    private static String apiError(int status, String response) {
        String detail = "HTTP " + status;
        try {
            JSONObject error = new JSONObject(response).optJSONObject("error");
            if (error != null) {
                detail = error.optString("message", detail);
            }
        } catch (Exception ignored) {
            // The provider may return a non-JSON error body.
        }
        if (status == 401 || status == 403) {
            return "Gemini не принял API-ключ. Проверьте ключ и доступ.";
        }
        if (status == 429) {
            return "Бесплатная квота Gemini временно исчерпана. Попробуйте позже.";
        }
        return "Ошибка Gemini (HTTP " + status + "): " + detail;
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
