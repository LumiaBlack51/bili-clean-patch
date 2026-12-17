package app.biliclean.diagnostics;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.Application;
import android.app.Instrumentation;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;

import java.nio.charset.StandardCharsets;

/** A separate playback trial with activity milestones delivered before a possible exit. */
public final class PlaybackBreadcrumbs extends Instrumentation implements Application.ActivityLifecycleCallbacks {
    private String video;
    private int seconds;
    private String lastResumedClass = "";

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        video = args == null ? "" : args.getString("video", "");
        try {
            seconds = Integer.parseInt(args == null ? "" : args.getString("seconds", "45"));
            if (!video.matches("BV[0-9A-Za-z]{10}") || seconds < 1 || seconds > 300)
                throw new IllegalArgumentException();
        } catch (IllegalArgumentException e) {
            Bundle error = new Bundle();
            error.putString("error", "Invalid video or observation time");
            finish(Activity.RESULT_CANCELED, error);
            return;
        }
        start();
    }

    @Override public void callApplicationOnCreate(Application app) {
        app.registerActivityLifecycleCallbacks(this);
        super.callApplicationOnCreate(app);
    }

    private void mark(String phase, Activity activity, boolean persist) {
        String name = activity == null ? "" : activity.getClass().getSimpleName();
        Bundle event = new Bundle();
        event.putString("milestone", System.currentTimeMillis() + " " + Process.myPid()
                + " " + phase + " " + name);
        sendStatus(0, event);
        if (persist) {
            String value = "BiliCleanDiag/" + phase + "/" + name;
            byte[] data = value.getBytes(StandardCharsets.UTF_8);
            if (data.length <= 128) {
                try {
                    getTargetContext().getSystemService(ActivityManager.class).setProcessStateSummary(data);
                } catch (RuntimeException e) {
                    Bundle warning = new Bundle();
                    warning.putString("summaryWarning", e.getClass().getSimpleName());
                    sendStatus(0, warning);
                }
            }
        }
    }

    @Override public void onStart() {
        mark("open_video", null, true);
        try {
            getTargetContext().startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("bilibili://video/" + video))
                    .setPackage("tv.danmaku.bili").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            SystemClock.sleep(seconds * 1000L);
            finish(Activity.RESULT_OK, new Bundle());
        } catch (RuntimeException e) {
            Bundle error = new Bundle();
            error.putString("error", e.getClass().getName());
            finish(Activity.RESULT_CANCELED, error);
        }
    }

    @Override public void onActivityCreated(Activity a, Bundle saved) { mark("created", a, false); }
    @Override public void onActivityResumed(Activity a) {
        String component = a.getClass().getName();
        mark("resumed", a, !component.equals(lastResumedClass));
        lastResumedClass = component;
    }
    @Override public void onActivityPaused(Activity a) { mark("paused", a, false); }
    @Override public void onActivityDestroyed(Activity a) { mark("destroyed", a, false); }
    @Override public void onActivityStarted(Activity a) {}
    @Override public void onActivityStopped(Activity a) {}
    @Override public void onActivitySaveInstanceState(Activity a, Bundle out) {}
}
