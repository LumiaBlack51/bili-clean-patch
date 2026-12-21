package app.revanced.bilibili.clean;

import android.app.Activity;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.Keep;
import java.lang.ref.WeakReference;
import java.util.ArrayList;

/** Use the host's own active-item handoff and its ordinary UGC fullscreen button. */
@Keep
public final class CleanStoryLandscape {
    private static final long ROUTE_TIMEOUT_MS = 8000;
    private static final long PLAYER_TIMEOUT_MS = 15000;
    private static final String TAG = "CleanRoute";
    private static final String DETAILS = "com.bilibili.ship.theseus.detail.UnitedBizDetailsActivity";
    private static final String STORY = "com.bilibili.video.story.StoryVideoActivity";
    private static final String TRANSPARENT = "com.bilibili.video.story.StoryTransparentActivity";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static WeakReference<Activity> foreground = new WeakReference<>(null);
    private static CleanStoryLandscape pending;
    private final WeakReference<Activity> source;
    private final int task;
    private final int direction;
    private final long started = SystemClock.uptimeMillis();

    private CleanStoryLandscape(Activity host, int direction) {
        this.source = new WeakReference<>(host);
        this.task = host.getTaskId();
        this.direction = direction;
    }

    private static boolean alive(Activity host) {
        return host != null && !host.isDestroyed() && !host.isFinishing();
    }

    private static boolean landscape(int direction) {
        return direction == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE ||
                direction == ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE ||
                direction == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE ||
                direction == ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE;
    }

    private static int id(Activity activity, String name) {
        return activity.getResources().getIdentifier(name, "id", activity.getPackageName());
    }

    // Never pick the first sibling in the pager. Its video may be offscreen.
    private static View router(Activity host) throws ReflectiveOperationException {
        Object current = host.getClass().getMethod("getCurrentFragment").invoke(host);
        if (current == null) return null;
        View root = (View) current.getClass().getMethod("getView").invoke(current);
        int key = id(host, "story_ctrl_router");
        Rect viewport = new Rect();
        if (root == null || key == 0 || !root.isShown() || !root.getGlobalVisibleRect(viewport)) return null;
        ArrayList<View> matches = new ArrayList<>(2);
        collectRouters(root, key, viewport, new Rect(), matches);
        return matches.size() == 1 ? matches.get(0) : null;
    }

    // The active fragment can contain multiple recycled pages with the same router ID.
    // The host hides the controls during rotation, including the current button. Check
    // clipped geometry and the live click binding instead of isShown() on the button.
    private static void collectRouters(View view, int key, Rect viewport, Rect bounds,
                                       ArrayList<View> matches) {
        if (view.getId() == key && view.isEnabled() && view.hasOnClickListeners()
                && view.getGlobalVisibleRect(bounds) && Rect.intersects(viewport, bounds)) {
            matches.add(view);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount() && matches.size() < 2; i++) {
                collectRouters(group.getChildAt(i), key, viewport, bounds, matches);
            }
        }
    }

    public static boolean requested(Activity host, int direction) {
        if (!landscape(direction) || Looper.myLooper() != MAIN.getLooper() ||
                foreground.get() != host || !alive(host) || !CleanPlayback.storyDetailsFullscreen()) return false;
        if (pending != null && pending.source.get() == host) return true;
        String name = host.getClass().getName();
        if ((!STORY.equals(name) && !TRANSPARENT.equals(name)) ||
                host.getResources().getConfiguration().orientation != Configuration.ORIENTATION_PORTRAIT ||
                host.isInPictureInPictureMode() || host.isInMultiWindowMode()) return false;
        try {
            View button = router(host);
            if (button == null) {
                Log.i(TAG, "No active Story router");
                return false;
            }
            CleanStoryLandscape request = new CleanStoryLandscape(host, direction);
            pending = request;
            if (!button.performClick()) {
                pending = null;
                return false;
            }
            Log.i(TAG, "Requested details");
            MAIN.postDelayed(request::expire, ROUTE_TIMEOUT_MS);
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            pending = null;
            Log.w(TAG, "Story handoff unavailable: " + e.getClass().getSimpleName());
            return false;
        }
    }

    private void expire() {
        if (pending != this) return;
        pending = null;
        Activity host = source.get();
        if (alive(host) && foreground.get() == host && host.hasWindowFocus()) {
            // The host may ignore a click while changing items. Fall back exactly once.
            foreground.clear();
            try { host.setRequestedOrientation(direction); }
            catch (RuntimeException e) { Log.w(TAG, "Story rotation fallback failed"); }
            finally { foreground = new WeakReference<>(host); }
        }
    }

    public static void paused(Activity activity) {
        if (foreground.get() == activity) foreground.clear();
    }

    public static void resumed(Activity activity) {
        foreground = new WeakReference<>(activity);
        CleanStoryLandscape request = pending;
        if (request == null) return;
        pending = null;
        if (activity.getTaskId() == request.task && DETAILS.equals(activity.getClass().getName()) &&
                CleanPlayback.storyDetailsFullscreen() &&
                SystemClock.uptimeMillis() - request.started < ROUTE_TIMEOUT_MS) {
            Log.i(TAG, "Details resumed");
            request.expand(foreground, SystemClock.uptimeMillis() + PLAYER_TIMEOUT_MS);
        }
    }

    private void expand(WeakReference<Activity> ref, long deadline) {
        MAIN.postDelayed(() -> {
            Activity page = ref.get();
            if (!alive(page) || foreground != ref || SystemClock.uptimeMillis() > deadline ||
                    page.isInPictureInPictureMode() || page.isInMultiWindowMode() ||
                    page.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE)
                return;
            int key = id(page, "gemini_halfscreen_expand");
            View button = key == 0 ? null : page.findViewById(key);
            if (page.hasWindowFocus() && button != null && button.isEnabled() && button.hasOnClickListeners()) {
                try {
                    if (button.performClick()) {
                        Log.i(TAG, "Requested details fullscreen");
                        return;
                    }
                } catch (RuntimeException e) {
                    Log.w(TAG, "Could not expand: " + e.getClass().getSimpleName());
                    return;
                }
            }
            expand(ref, deadline);
        }, 150);
    }
}
