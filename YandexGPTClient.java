package ru.doronkino.garden;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.util.Collections;
import java.util.UUID;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/** Запросы к GigaChat. Имя класса оставлено прежним, чтобы не менять остальной код. */
final class YandexGPTClient {
    private static final String AUTH = "https://ngw.devices.sberbank.ru:9443/api/v2/oauth";
    private static final String CHAT = "https://api.giga.chat/v1/chat/completions";
    private static final String MODEL = "GigaChat-2-Pro";
    private static String token, tokenKey;
    private static long expiresAt;

    private YandexGPTClient() {}

    // synchronized: бесплатный тариф разрешает только один запрос одновременно
    static synchronized String generate(Context context, String prompt) throws Exception {
        String saved = CloudAIStorage.get(context, "yandex_credentials");
        String key = saved == null ? "" : new JSONObject(saved).optString("api_key", "");
        if (key.isEmpty()) throw new IllegalStateException("Сначала введите ключ GigaChat.");

        if (token == null || !key.equals(tokenKey) || System.currentTimeMillis() > expiresAt - 60_000) {
            JSONObject auth = post(context, AUTH, "Basic " + key,
                    "application/x-www-form-urlencoded", "scope=GIGACHAT_API_PERS");
            token = auth.getString("access_token");
            expiresAt = auth.getLong("expires_at");
            tokenKey = key;
        }

        JSONObject body = new JSONObject()
                .put("model", MODEL)
                .put("temperature", 0.35)
                .put("max_tokens", 700)
                .put("messages", new JSONArray()
                        .put(new JSONObject().put("role", "user").put("content", prompt)));
        String answer = post(context, CHAT, "Bearer " + token, "application/json", body.toString())
                .getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").optString("content", "").trim();
        if (answer.isEmpty()) throw new IllegalStateException("GigaChat вернул пустой ответ.");
        return answer;
    }

    private static JSONObject post(Context context, String url, String authorization,
                                   String type, String body) throws Exception {
        HttpsURLConnection c = (HttpsURLConnection) new URL(url).openConnection();
        c.setSSLSocketFactory(ssl(context).getSocketFactory());
        c.setRequestMethod("POST");
        c.setConnectTimeout(20_000);
        c.setReadTimeout(90_000);
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", type);
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("Authorization", authorization);
        c.setRequestProperty("RqUID", UUID.randomUUID().toString());
        try {
            try (OutputStream out = c.getOutputStream()) {
                out.write(body.getBytes(StandardCharsets.UTF_8));
            }
            int status = c.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                if (status == 401) token = null;
                throw new IllegalStateException(status == 401 || status == 403
                        ? "GigaChat не принял ключ (код " + status + ")."
                        : status == 429 ? "GigaChat занят или лимит исчерпан. Повторите позже."
                        : "Ошибка GigaChat, код " + status + ".");
            }
            StringBuilder text = new StringBuilder();
            try (BufferedReader in = new BufferedReader(
                    new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = in.readLine()) != null) text.append(line);
            }
            return new JSONObject(text.toString());
        } finally {
            c.disconnect();
        }
    }

    /** Системные сертификаты плюс корневой сертификат Минцифры, только для этих запросов. */
    private static SSLContext ssl(Context context) throws Exception {
        KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
        store.load(null, null);
        KeyStore system = KeyStore.getInstance("AndroidCAStore");
        system.load(null, null);
        for (String alias : Collections.list(system.aliases())) {
            store.setCertificateEntry(alias, system.getCertificate(alias));
        }
        try (InputStream in = context.getAssets().open("russian_ca.cer")) {
            store.setCertificateEntry("russian_ca",
                    CertificateFactory.getInstance("X.509").generateCertificate(in));
        }
        TrustManagerFactory trust =
                TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(store);
        SSLContext result = SSLContext.getInstance("TLS");
        result.init(null, trust.getTrustManagers(), null);
        return result;
    }
}
