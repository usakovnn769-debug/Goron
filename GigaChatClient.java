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
import java.util.UUID;

/**
 * Облачный помощник через GigaChat (Сбер).
 * Ключ: Authorization Key из кабинета GigaChat.
 * Токен доступа запрашивается перед каждым ответом (или из короткого кэша).
 */
final class GigaChatClient {
    private static final String OAUTH_URL =
            "https://ngw.devices.sberbank.ru:9443/api/v2/oauth";
    private static final String CHAT_URL =
            "https://gigachat.devices.sberbank.ru/api/v1/chat/completions";
    private static final String SCOPE = "GIGACHAT_API_PERS";
    private static final long TOKEN_TTL_MS = 25 * 60 * 1000L;

    private GigaChatClient() {}

    static String generate(Context context, String prompt) throws Exception {
        String saved = CloudAIStorage.get(context, "giga_credentials");
        if (saved == null || saved.trim().isEmpty()) {
            // совместимость со старым сохранением через saveYandexCredentials
            saved = CloudAIStorage.get(context, "yandex_credentials");
        }
        if (saved == null || saved.trim().isEmpty()) {
            throw new IllegalStateException("Сначала сохраните Authorization Key GigaChat в приложении.");
        }

        JSONObject credentials = new JSONObject(saved);
        String authKey = credentials.optString("auth_key", "");
        if (authKey.isEmpty()) {
            authKey = credentials.optString("api_key", "");
        }
        if (authKey.isEmpty()) {
            throw new IllegalStateException("В сохранённых настройках нет Authorization Key GigaChat.");
        }

        String accessToken = credentials.optString("access_token", "");
        long expiresAt = credentials.optLong("expires_at", 0L);
        if (accessToken.isEmpty() || System.currentTimeMillis() > expiresAt) {
            accessToken = requestAccessToken(authKey);
            credentials.put("access_token", accessToken);
            credentials.put("expires_at", System.currentTimeMillis() + TOKEN_TTL_MS);
            credentials.put("auth_key", authKey);
            CloudAIStorage.put(context, "giga_credentials", credentials.toString());
        }

        JSONObject body = new JSONObject()
                .put("model", "GigaChat")
                .put("messages", new JSONArray()
                        .put(new JSONObject()
                                .put("role", "system")
                                .put("content", "Ты помощник по приусадебному участку в деревне Доронкино (Вологодская область). Отвечай по-русски, конкретно, без выдуманных цифр. Если данных мало — скажи об этом."))
                        .put(new JSONObject()
                                .put("role", "user")
                                .put("content", prompt)))
                .put("temperature", 0.35)
                .put("max_tokens", 1200);

        HttpURLConnection connection = (HttpURLConnection) new URL(CHAT_URL).openConnection();
        connection.setConnectTimeout(25000);
        connection.setReadTimeout(90000);
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/json");
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("Authorization", "Bearer " + accessToken);

        byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
        try (OutputStream output = connection.getOutputStream()) {
            output.write(payload);
        }

        int code = connection.getResponseCode();
        String response = readBody(code >= 400 ? connection.getErrorStream() : connection.getInputStream());
        connection.disconnect();

        if (code == 401 || code == 403) {
            // токен протух — один повтор
            accessToken = requestAccessToken(authKey);
            credentials.put("access_token", accessToken);
            credentials.put("expires_at", System.currentTimeMillis() + TOKEN_TTL_MS);
            CloudAIStorage.put(context, "giga_credentials", credentials.toString());
            return generateOnce(accessToken, body);
        }
        if (code < 200 || code >= 300) {
            throw new IllegalStateException(readableHttpError("GigaChat", code, response));
        }

        JSONObject json = new JSONObject(response);
        JSONArray choices = json.optJSONArray("choices");
        if (choices == null || choices.length() == 0) {
            throw new IllegalStateException("GigaChat вернул пустой ответ. Попробуйте короче вопрос.");
        }
        JSONObject message = choices.getJSONObject(0).optJSONObject("message");
        String text = message == null ? "" : message.optString("content", "").trim();
        if (text.isEmpty()) {
            throw new IllegalStateException("GigaChat не сформировал текст ответа.");
        }
        return text;
    }

    private static String generateOnce(String accessToken, JSONObject body) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(CHAT_URL).openConnection();
        connection.setConnectTimeout(25000);
        connection.setReadTimeout(90000);
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/json");
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("Authorization", "Bearer " + accessToken);
        byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
        try (OutputStream output = connection.getOutputStream()) {
            output.write(payload);
        }
        int code = connection.getResponseCode();
        String response = readBody(code >= 400 ? connection.getErrorStream() : connection.getInputStream());
        connection.disconnect();
        if (code < 200 || code >= 300) {
            throw new IllegalStateException(readableHttpError("GigaChat", code, response));
        }
        JSONObject json = new JSONObject(response);
        JSONArray choices = json.optJSONArray("choices");
        JSONObject message = choices.getJSONObject(0).optJSONObject("message");
        return message.optString("content", "").trim();
    }

    private static String requestAccessToken(String authorizationKey) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(OAUTH_URL).openConnection();
        connection.setConnectTimeout(20000);
        connection.setReadTimeout(30000);
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("RqUID", UUID.randomUUID().toString());
        // Authorization Key из кабинета — в заголовке Authorization как есть (обычно уже Base64 / Basic ...)
        String header = authorizationKey.trim();
        if (!header.regionMatches(true, 0, "Basic ", 0, 6)) {
            header = "Basic " + header;
        }
        connection.setRequestProperty("Authorization", header);

        byte[] payload = ("scope=" + SCOPE).getBytes(StandardCharsets.UTF_8);
        try (OutputStream output = connection.getOutputStream()) {
            output.write(payload);
        }

        int code = connection.getResponseCode();
        String response = readBody(code >= 400 ? connection.getErrorStream() : connection.getInputStream());
        connection.disconnect();
        if (code < 200 || code >= 300) {
            throw new IllegalStateException(readableHttpError("GigaChat OAuth", code, response));
        }
        String token = new JSONObject(response).optString("access_token", "");
        if (token.isEmpty()) {
            throw new IllegalStateException("GigaChat не выдал access_token. Проверьте Authorization Key.");
        }
        return token;
    }

    private static String readBody(InputStream stream) throws Exception {
        if (stream == null) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                builder.append(line);
            }
        }
        return builder.toString();
    }

    private static String readableHttpError(String where, int code, String body) {
        String shortBody = body == null ? "" : body.replaceAll("\\s+", " ").trim();
        if (shortBody.length() > 180) {
            shortBody = shortBody.substring(0, 180) + "…";
        }
        if (code == 401 || code == 403) {
            return where + ": нет доступа (код " + code + "). Проверьте ключ и срок действия.";
        }
        if (code == 429) {
            return where + ": слишком много запросов. Подождите минуту и повторите.";
        }
        if (code >= 500) {
            return where + ": сервис временно недоступен (код " + code + ").";
        }
        return where + " ошибка " + code + (shortBody.isEmpty() ? "" : ": " + shortBody);
    }
}
