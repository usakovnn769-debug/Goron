package ru.doronkino.garden;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.UUID;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/**
 * Облачный помощник через GigaChat (Сбер).
 * Доверяет системным CA и Russian Trusted Root CA (сертификаты Сбера).
 */
final class GigaChatClient {
    private static final String OAUTH_URL =
            "https://ngw.devices.sberbank.ru:9443/api/v2/oauth";
    private static final String CHAT_URL =
            "https://gigachat.devices.sberbank.ru/api/v1/chat/completions";
    private static final String SCOPE = "GIGACHAT_API_PERS";
    private static final long TOKEN_TTL_MS = 25 * 60 * 1000L;

    /** Корневой сертификат Минцифры РФ — без него Android часто не доверяет API Сбера. */
    private static final String RUSSIAN_TRUSTED_ROOT_PEM =
            "-----BEGIN CERTIFICATE-----\n"+
            "MIIFwjCCA6qgAwIBAgICEAAwDQYJKoZIhvcNAQELBQAwcDELMAkGA1UEBhMCUlUx\n"+
            "PzA9BgNVBAoMNlRoZSBNaW5pc3RyeSBvZiBEaWdpdGFsIERldmVsb3BtZW50IGFu\n"+
            "ZCBDb21tdW5pY2F0aW9uczEgMB4GA1UEAwwXUnVzc2lhbiBUcnVzdGVkIFJvb3Qg\n"+
            "Q0EwHhcNMjIwMzAxMjEwNDE1WhcNMzIwMjI3MjEwNDE1WjBwMQswCQYDVQQGEwJS\n"+
            "VTE/MD0GA1UECgw2VGhlIE1pbmlzdHJ5IG9mIERpZ2l0YWwgRGV2ZWxvcG1lbnQg\n"+
            "YW5kIENvbW11bmljYXRpb25zMSAwHgYDVQQDDBdSdXNzaWFuIFRydXN0ZWQgUm9v\n"+
            "dCBDQTCCAiIwDQYJKoZIhvcNAQEBBQADggIPADCCAgoCggIBAMfFOZ8pUAL3+r2n\n"+
            "qqE0Zp52selXsKGFYoG0GM5bwz1bSFtCt+AZQMhkWQheI3poZAToYJu69pHLKS6Q\n"+
            "XBiwBC1cvzYmUYKMYZC7jE5YhEU2bSL0mX7NaMxMDmH2/NwuOVRj8OImVa5s1F4U\n"+
            "zn4Kv3PFlDBjjSjXKVY9kmjUBsXQrIHeaqmUIsPIlNWUnimXS0I0abExqkbdrXbX\n"+
            "YwCOXhOO2pDUx3ckmJlCMUGacUTnylyQW2VsJIyIGA8V0xzdaeUXg0VZ6ZmNUr5Y\n"+
            "Ber/EAOLPb8NYpsAhJe2mXjMB/J9HNsoFMBFJ0lLOT/+dQvjbdRZoOT8eqJpWnVD\n"+
            "U+QL/qEZnz57N88OWM3rabJkRNdU/Z7x5SFIM9FrqtN8xewsiBWBI0K6XFuOBOTD\n"+
            "4V08o4TzJ8+Ccq5XlCUW2L48pZNCYuBDfBh7FxkB7qDgGDiaftEkZZfApRg2E+M9\n"+
            "G8wkNKTPLDc4wH0FDTijhgxR3Y4PiS1HL2Zhw7bD3CbslmEGgfnnZojNkJtcLeBH\n"+
            "BLa52/dSwNU4WWLubaYSiAmA9IUMX1/RpfpxOxd4Ykmhz97oFbUaDJFipIggx5sX\n"+
            "ePAlkTdWnv+RWBxlJwMQ25oEHmRguNYf4Zr/Rxr9cS93Y+mdXIZaBEE0KS2iLRqa\n"+
            "OiWBki9IMQU4phqPOBAaG7A+eP8PAgMBAAGjZjBkMB0GA1UdDgQWBBTh0YHlzlpf\n"+
            "BKrS6badZrHF+qwshzAfBgNVHSMEGDAWgBTh0YHlzlpfBKrS6badZrHF+qwshzAS\n"+
            "BgNVHRMBAf8ECDAGAQH/AgEEMA4GA1UdDwEB/wQEAwIBhjANBgkqhkiG9w0BAQsF\n"+
            "AAOCAgEAALIY1wkilt/urfEVM5vKzr6utOeDWCUczmWX/RX4ljpRdgF+5fAIS4vH\n"+
            "tmXkqpSCOVeWUrJV9QvZn6L227ZwuE15cWi8DCDal3Ue90WgAJJZMfTshN4OI8cq\n"+
            "W9E4EG9wglbEtMnObHlms8F3CHmrw3k6KmUkWGoa+/ENmcVl68u/cMRl1JbW2bM+\n"+
            "/3A+SAg2c6iPDlehczKx2oa95QW0SkPPWGuNA/CE8CpyANIhu9XFrj3RQ3EqeRcS\n"+
            "AQQod1RNuHpfETLU/A2gMmvn/w/sx7TB3W5BPs6rprOA37tutPq9u6FTZOcG1Oqj\n"+
            "C/B7yTqgI7rbyvox7DEXoX7rIiEqyNNUguTk/u3SZ4VXE2kmxdmSh3TQvybfbnXV\n"+
            "4JbCZVaqiZraqc7oZMnRoWrXRG3ztbnbes/9qhRGI7PqXqeKJBztxRTEVj8ONs1d\n"+
            "WN5szTwaPIvhkhO3CO5ErU2rVdUr89wKpNXbBODFKRtgxUT70YpmJ46VVaqdAhOZ\n"+
            "D9EUUn4YaeLaS8AjSF/h7UkjOibNc4qVDiPP+rkehFWM66PVnP1Msh93tc+taIfC\n"+
            "EYVMxjh8zNbFuoc7fzvvrFILLe7ifvEIUqSVIC/AzplM/Jxw7buXFeGP1qVCBEHq\n"+
            "391d/9RAfaZ12zkwFsl+IKwE/OZxW8AHa9i1p4GO0YSNuczzEm4=\n"+
            "-----END CERTIFICATE-----\n";

    private static volatile SSLSocketFactory sslSocketFactory;

    private GigaChatClient() {}

    static String generate(Context context, String prompt) throws Exception {
        String saved = CloudAIStorage.get(context, "giga_credentials");
        if (saved == null || saved.trim().isEmpty()) {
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
                .put("model", "GigaChat-2-Max")
                .put("messages", new JSONArray()
                        .put(new JSONObject()
                                .put("role", "system")
                                .put("content", "Ты помощник по приусадебному участку в деревне Доронкино (Вологодская область). Отвечай по-русски, конкретно, без выдуманных цифр. Если данных мало — скажи об этом."))
                        .put(new JSONObject()
                                .put("role", "user")
                                .put("content", prompt)))
                .put("temperature", 0.35)
                .put("max_tokens", 1200);

        try {
            return generateOnce(accessToken, body);
        } catch (Exception first) {
            // токен мог протухнуть
            String msg = first.getMessage() == null ? "" : first.getMessage();
            if (msg.contains("401") || msg.contains("403") || msg.contains("нет доступа")) {
                accessToken = requestAccessToken(authKey);
                credentials.put("access_token", accessToken);
                credentials.put("expires_at", System.currentTimeMillis() + TOKEN_TTL_MS);
                CloudAIStorage.put(context, "giga_credentials", credentials.toString());
                return generateOnce(accessToken, body);
            }
            throw first;
        }
    }

    private static String generateOnce(String accessToken, JSONObject body) throws Exception {
        HttpURLConnection connection = open(CHAT_URL);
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

    private static String requestAccessToken(String authorizationKey) throws Exception {
        HttpURLConnection connection = open(OAUTH_URL);
        connection.setConnectTimeout(25000);
        connection.setReadTimeout(45000);
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("RqUID", UUID.randomUUID().toString());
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

    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        if (connection instanceof HttpsURLConnection) {
            ((HttpsURLConnection) connection).setSSLSocketFactory(sslFactory());
        }
        return connection;
    }

    private static SSLSocketFactory sslFactory() throws Exception {
        if (sslSocketFactory != null) {
            return sslSocketFactory;
        }
        synchronized (GigaChatClient.class) {
            if (sslSocketFactory != null) {
                return sslSocketFactory;
            }
            // Системные доверенные центры
            TrustManagerFactory systemTmf =
                    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            systemTmf.init((KeyStore) null);
            final X509TrustManager systemTm = findX509(systemTmf.getTrustManagers());

            // Russian Trusted Root CA
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            X509Certificate russianRoot = (X509Certificate) cf.generateCertificate(
                    new ByteArrayInputStream(RUSSIAN_TRUSTED_ROOT_PEM.getBytes(StandardCharsets.US_ASCII)));
            KeyStore extraStore = KeyStore.getInstance(KeyStore.getDefaultType());
            extraStore.load(null, null);
            extraStore.setCertificateEntry("russian_trusted_root_ca", russianRoot);
            TrustManagerFactory extraTmf =
                    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            extraTmf.init(extraStore);
            final X509TrustManager extraTm = findX509(extraTmf.getTrustManagers());

            X509TrustManager combined = new X509TrustManager() {
                @Override
                public void checkClientTrusted(X509Certificate[] chain, String authType)
                        throws java.security.cert.CertificateException {
                    systemTm.checkClientTrusted(chain, authType);
                }

                @Override
                public void checkServerTrusted(X509Certificate[] chain, String authType)
                        throws java.security.cert.CertificateException {
                    try {
                        systemTm.checkServerTrusted(chain, authType);
                    } catch (java.security.cert.CertificateException primary) {
                        try {
                            extraTm.checkServerTrusted(chain, authType);
                        } catch (java.security.cert.CertificateException secondary) {
                            throw new java.security.cert.CertificateException(
                                    "Сертификат GigaChat/Сбер не прошёл проверку. "
                                            + primary.getMessage(),
                                    primary);
                        }
                    }
                }

                @Override
                public X509Certificate[] getAcceptedIssuers() {
                    X509Certificate[] a = systemTm.getAcceptedIssuers();
                    X509Certificate[] b = extraTm.getAcceptedIssuers();
                    X509Certificate[] all = new X509Certificate[a.length + b.length];
                    System.arraycopy(a, 0, all, 0, a.length);
                    System.arraycopy(b, 0, all, a.length, b.length);
                    return all;
                }
            };

            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[]{combined}, null);
            sslSocketFactory = context.getSocketFactory();
            return sslSocketFactory;
        }
    }

    private static X509TrustManager findX509(TrustManager[] managers) throws Exception {
        for (TrustManager manager : managers) {
            if (manager instanceof X509TrustManager) {
                return (X509TrustManager) manager;
            }
        }
        throw new IllegalStateException("Не найден X509TrustManager.");
    }

    private static String readBody(InputStream stream) throws Exception {
        if (stream == null) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        try (BufferedReader reader =
                     new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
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
