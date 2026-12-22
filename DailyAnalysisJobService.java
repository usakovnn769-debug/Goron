package ru.doronkino.garden;

import android.app.Notification;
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
                String credentials = CloudAIStorage.get(this, "giga_credentials");
                if (credentials == null || credentials.isEmpty()) {
                    credentials = CloudAIStorage.get(this, "yandex_credentials");
                }
                if (prompt == null || prompt.trim().isEmpty()
                        || credentials == null || credentials.isEmpty()) {
                    postNotification(
                            "Ежедневный анализ не настроен",
                            "Откройте приложение и сохраните ключ GigaChat для ежедневного отчёта.");
                    return;
                }
                String report = GigaChatClient.generate(this, prompt);
                JSONObject saved = new JSONObject()
                        .put("text", report)
                        .put("time", System.currentTimeMillis());
                CloudAIStorage.put(this, "daily_report", saved.toString());
                postNotification(
                        "Ежедневный анализ участка готов",
                        "Откройте приложение, чтобы прочитать отчёт. Подробности сохранены на телефоне.");
            } catch (Exception error) {
                postNotification(
                        "Ежедневный анализ не выполнен",
                        error.getMessage() == null
                                ? "Проверьте интернет и ключ GigaChat."
                                : error.getMessage());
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
            NotificationManager manager =
                    (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager == null) {
                return;
            }
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel channel = new NotificationChannel(
                        CHANNEL_ID,
                        "Ежедневный анализ участка",
                        NotificationManager.IMPORTANCE_DEFAULT);
                manager.createNotificationChannel(channel);
            }
            Intent open = new Intent(this, MainActivity.class);
            PendingIntent pending = PendingIntent.getActivity(
                    this,
                    0,
                    open,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
            Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CHANNEL_ID)
                    : new Notification.Builder(this);
            Notification notification = builder
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setSmallIcon(android.R.drawable.ic_menu_info_details)
                    .setContentIntent(pending)
                    .setAutoCancel(true)
                    .build();
            manager.notify(NOTIFICATION_ID, notification);
        });
    }
}
