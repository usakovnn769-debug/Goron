package ru.doronkino.garden;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

public final class DailyAnalysisJobService extends JobService {
    private static final String CHANNEL_ID = "daily_garden_analysis";
    private static final int NOTIFICATION_ID = 702;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    public boolean onStartJob(JobParameters parameters) {
        new Thread(() -> {
            try {
                String prompt = CloudAIStorage.get(this, "daily_prompt");
                String credentials = CloudAIStorage.get(this, "yandex_credentials");
                if (prompt == null || prompt.trim().isEmpty() || credentials == null || credentials.isEmpty()) {
                    postNotification("Ежедневный анализ не настроен",
                            "Откройте приложение и настройте YandexGPT для ежедневного отчёта.");
                    return;
                }
                String report = YandexGPTClient.generate(this, prompt);
                JSONObject saved = new JSONObject()
                        .put("text", report)
                        .put("time", System.currentTimeMillis());
                CloudAIStorage.put(this, "daily_report", saved.toString());
                postNotification("Ежедневный анализ участка готов",
                        "Откройте приложение, чтобы прочитать отчёт. Подробности сохранены на телефоне.");
            } catch (Exception error) {
                postNotification("Ежедневный анализ не выполнен",
                        error.getMessage() == null ? "Проверьте интернет и настройки YandexGPT." : error.getMessage());
            } finally {
                jobFinished(parameters, false);
                DailyAnalysisScheduler.scheduleNext(this);
            }
        }, "doronkino-daily-analysis").start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters parameters) {
        return true;
    }

    private void postNotification(String title, String text) {
        mainHandler.post(() -> {
            NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager == null) {
                return;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(new NotificationChannel(
                        CHANNEL_ID, "Ежедневный анализ участка", NotificationManager.IMPORTANCE_DEFAULT));
            }
            Intent openApp = new Intent(this, MainActivity.class);
            PendingIntent contentIntent = PendingIntent.getActivity(this, 703, openApp,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            android.app.Notification.Builder notification = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new android.app.Notification.Builder(this, CHANNEL_ID)
                    : new android.app.Notification.Builder(this);
            manager.notify(NOTIFICATION_ID, notification
                    .setSmallIcon(android.R.drawable.ic_menu_report_image)
                    .setContentTitle(title)
                    .setContentText(text.replace('\n', ' '))
                    .setStyle(new android.app.Notification.BigTextStyle().bigText(text))
                    .setContentIntent(contentIntent)
                    .setAutoCancel(true)
                    .build());
        });
    }
}
