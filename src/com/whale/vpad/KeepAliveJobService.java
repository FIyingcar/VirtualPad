package com.whale.vpad;

import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

/** 保活：定时检查悬浮层服务是否存活，被系统清掉时拉起来；划掉任务卡片后也会尽快拉起。 */
public class KeepAliveJobService extends JobService {
    private static final int JOB_RESTART = 7002;

    /** 划掉最近任务后尽快拉起一次。 */
    public static void scheduleNow(Context c) {
        try {
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            android.app.job.JobInfo job = new android.app.job.JobInfo.Builder(
                    JOB_RESTART, new ComponentName(c, KeepAliveJobService.class))
                    .setExpedited(true)
                    .build();
            js.schedule(job);
        } catch (Exception e) { /* ignore */ }
    }

    @Override public boolean onStartJob(final JobParameters params) {
        if (Prefs.shouldRun(this) && OverlayService.inst == null) {
            new Handler(Looper.getMainLooper()).post(new Runnable() {
                @Override public void run() {
                    try {
                        startForegroundService(new Intent(KeepAliveJobService.this, OverlayService.class));
                    } catch (Exception e) { /* ignore */ }
                    jobFinished(params, false);
                }
            });
            return true;
        }
        return false;
    }

    @Override public boolean onStopJob(JobParameters params) { return false; }
}
