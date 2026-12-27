# Доработки Android-части: речь, напоминания, фото для ИИ. Запускается при сборке APK.
J='app/src/main/java/ru/doronkino/garden/'
def edit(path,pairs):
    s=open(path,encoding='utf-8').read()
    for old,new in pairs:
        assert s.count(old)==1,'Не найдено место в '+path+': '+old
        s=s.replace(old,new)
    open(path,'w',encoding='utf-8').write(s)

edit(J+'MainActivity.java',[
('JSONObject.quote(words.get(0))','JSONObject.quote(best(words))'),
('startActivityForResult(intent, REQ_VOICE);','''intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
                    intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3000);
                    intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 3000);
                    startActivityForResult(intent, REQ_VOICE);'''),
('    private final class FileBridge {','''    private static String best(ArrayList<String> words) {
        for (String w : words) {
            if (w.toLowerCase().matches(".*(кг|килограмм|грамм).*")) return w;
        }
        return words.get(0);
    }

    private final class FileBridge {
        @JavascriptInterface
        public void setReminders(String json) {
            if (json == null || json.length() > 20000) return;
            getSharedPreferences("reminders", MODE_PRIVATE).edit().putString("list", json).apply();
            runOnUiThread(() -> {
                requestNotificationPermission();
                java.util.Calendar at = java.util.Calendar.getInstance();
                at.set(java.util.Calendar.HOUR_OF_DAY, 9);
                at.set(java.util.Calendar.MINUTE, 0);
                if (at.getTimeInMillis() <= System.currentTimeMillis()) at.add(java.util.Calendar.DATE, 1);
                android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(MainActivity.this, 801,
                        new Intent(MainActivity.this, ReminderReceiver.class),
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
                ((android.app.AlarmManager) getSystemService(ALARM_SERVICE)).setInexactRepeating(
                        android.app.AlarmManager.RTC_WAKEUP, at.getTimeInMillis(),
                        android.app.AlarmManager.INTERVAL_DAY, pi);
            });
        }

        @JavascriptInterface
        public void seePhoto(String id, String dataUrl, String prompt) {
            new Thread(() -> {
                String text = "", error = null;
                try {
                    text = GigaChatClient.vision(MainActivity.this, dataUrl, prompt);
                } catch (Exception e) {
                    error = String.valueOf(e.getMessage());
                }
                final String js = "window.onLocalModelReply&&window.onLocalModelReply(" + JSONObject.quote(id)
                        + "," + JSONObject.quote(text) + "," + (error == null ? "null" : JSONObject.quote(error)) + ")";
                runOnUiThread(() -> { if (web != null) web.evaluateJavascript(js, null); });
            }).start();
        }
''')])

edit(J+'GigaChatClient.java',[('    private static String generateOnce(','''    static String vision(Context context, String dataUrl, String prompt) throws Exception {
        generate(context, "Ответь одним словом: да");
        String token = new JSONObject(CloudAIStorage.get(context, "giga_credentials")).getString("access_token");
        byte[] image = android.util.Base64.decode(dataUrl.substring(dataUrl.indexOf(',') + 1), android.util.Base64.DEFAULT);
        String edge = "----" + UUID.randomUUID();
        HttpURLConnection c = open("https://api.giga.chat/v1/files");
        c.setConnectTimeout(25000);
        c.setReadTimeout(60000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Authorization", "Bearer " + token);
        c.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + edge);
        try (OutputStream out = c.getOutputStream()) {
            out.write(("--" + edge + "\\r\\nContent-Disposition: form-data; name=\\"purpose\\"\\r\\n\\r\\ngeneral\\r\\n--" + edge
                    + "\\r\\nContent-Disposition: form-data; name=\\"file\\"; filename=\\"leaf.jpg\\"\\r\\nContent-Type: image/jpeg\\r\\n\\r\\n")
                    .getBytes(StandardCharsets.UTF_8));
            out.write(image);
            out.write(("\\r\\n--" + edge + "--\\r\\n").getBytes(StandardCharsets.UTF_8));
        }
        int code = c.getResponseCode();
        String response = readBody(code >= 400 ? c.getErrorStream() : c.getInputStream());
        if (code >= 300) throw new IllegalStateException(readableHttpError("Загрузка фото", code, response));
        JSONObject message = new JSONObject().put("role", "user").put("content", prompt)
                .put("attachments", new JSONArray().put(new JSONObject(response).getString("id")));
        JSONObject body = new JSONObject().put("model", "GigaChat-2-Pro")
                .put("messages", new JSONArray().put(message)).put("max_tokens", 900);
        return generateOnce(token, body);
    }

    private static String generateOnce(''')])

edit('app/src/main/AndroidManifest.xml',[('</application>','    <receiver android:name="ru.doronkino.garden.ReminderReceiver" android:exported="false" />\n    </application>')])

open(J+'ReminderReceiver.java','w',encoding='utf-8').write('''package ru.doronkino.garden;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import org.json.JSONArray;

public class ReminderReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            String today = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(new java.util.Date());
            JSONArray list = new JSONArray(context.getSharedPreferences("reminders", Context.MODE_PRIVATE).getString("list", "[]"));
            StringBuilder text = new StringBuilder();
            for (int i = 0; i < list.length(); i++) {
                if (today.equals(list.getJSONObject(i).optString("d"))) text.append(list.getJSONObject(i).optString("t")).append("\\n");
            }
            if (text.length() == 0) return;
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                manager.createNotificationChannel(new NotificationChannel("garden", "Напоминания", NotificationManager.IMPORTANCE_DEFAULT));
            }
            Notification.Builder b = android.os.Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(context, "garden") : new Notification.Builder(context);
            manager.notify(801, b.setSmallIcon(android.R.drawable.ic_popup_reminder).setContentTitle("Доронкино")
                    .setStyle(new Notification.BigTextStyle().bigText(text)).setContentText(text).setAutoCancel(true).build());
        } catch (Exception e) {
            android.util.Log.w("Doronkino", "Напоминание не показано", e);
        }
    }
}
''')
