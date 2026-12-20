package com.livia.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;

/** Roda de vez em quando, com o app fechado, para a Lívia decidir se quer mandar mensagem. */
public class ThinkJob extends JobService {

    static final int JOB_ID = 1;
    static final String CHANNEL = "livia_msgs";

    static void schedule(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js.getPendingJob(JOB_ID) != null) return;
        JobInfo job = new JobInfo.Builder(JOB_ID, new ComponentName(c, ThinkJob.class))
                .setPeriodic(60 * 60 * 1000L)      // mais ou menos de hora em hora
                .setPersisted(true)                // continua depois de reiniciar o celular
                .setRequiresBatteryNotLow(true)
                .build();
        js.schedule(job);
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        if (Brain.appVisible) return false; // com o app aberto, quem cuida disso é a tela
        new Thread(() -> {
            try {
                Context c = getApplicationContext();
                Brain.ensureModel(c, s -> {});
                Brain.Thought t = Brain.think(c);
                if (t != null && t.speech != null && !Brain.appVisible) notify(c, t.speech);
            } catch (Throwable ignored) {}
            jobFinished(params, false);
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        Llama.stop();
        return false;
    }

    static void notify(Context c, String text) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Mensagens da Lívia",
                NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent open = PendingIntent.getActivity(c, 0,
                new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_livia)
                .setContentTitle("Lívia")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build();
        nm.notify((int) (System.currentTimeMillis() & 0x7fffffff), n);
    }
}
