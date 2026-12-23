package ru.doronkino.garden;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;

import java.util.Calendar;

final class DailyAnalysisScheduler {
    private static final int JOB_ID = 701;

    private DailyAnalysisScheduler() {}

    static void scheduleNext(Context context) {
        JobScheduler scheduler = (JobScheduler)
                context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler == null) {
            return;
        }

        Calendar next = Calendar.getInstance();
        next.add(Calendar.DAY_OF_YEAR, 1);
        next.set(Calendar.HOUR_OF_DAY, 0);
        next.set(Calendar.MINUTE, 0);
        next.set(Calendar.SECOND, 0);
        next.set(Calendar.MILLISECOND, 0);

        long delay = Math.max(60_000L,
                next.getTimeInMillis() - System.currentTimeMillis());

        JobInfo job = new JobInfo.Builder(
                JOB_ID,
                new ComponentName(context, DailyAnalysisJobService.class))
                .setMinimumLatency(delay)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build();

        int result = scheduler.schedule(job);
        if (result != JobScheduler.RESULT_SUCCESS) {
            android.util.Log.e("DoronkinoScheduler",
                    "Android не принял задание ежедневного анализа");
        }
    }

    static void cancel(Context context) {
        JobScheduler scheduler = (JobScheduler)
                context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler != null) {
            scheduler.cancel(JOB_ID);
        }
    }
}
