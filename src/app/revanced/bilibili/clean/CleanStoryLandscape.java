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
    private final WeakReference<View> sourceButton;
    private final Object session;
    private boolean pausedOnItem;
    private final int task;
    private final int direction;
    private final long started = SystemClock.uptimeMillis();

    private CleanStoryLandscape(Activity host, View button, int direction) {
        this.source = new WeakReference<>(host);
        this.sourceButton = new WeakReference<>(button);
        this.session = CleanMetadata.INSTANCE.session(host);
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
        return uniqueButton(root, id(host, "story_ctrl_router"), false);
    }

    private static View expandButton(Activity page) {
        View root = page.getWindow().getDecorView();
        int panel = id(page, "control_container");
        if (panel != 0) {
            for (View view = CleanPlayback.boundPanel(page); view != null; view = parent(view)) {
                if (view.getId() == panel) {
                    root = view;
                    break;
                }
            }
        }
        return uniqueButton(root, id(page, "gemini_halfscreen_expand"), true);
    }

    private static View parent(View view) {
        return view.getParent() instanceof View ? (View) view.getParent() : null;
    }

    private static boolean visible(View button) {
        if (!button.isShown()) return false;
        for (View view = button; view != null; view = parent(view)) {
            if (view.getAlpha() <= .05f) return false;
        }
        return true;
    }

    private static View uniqueButton(View root, int key, boolean details) {
        Rect viewport = new Rect();
        if (root == null || key == 0 || !root.isShown() || !root.getGlobalVisibleRect(viewport)) return null;
        ArrayList<View> matches = new ArrayList<>(2);
        collectButtons(root, key, viewport, new Rect(), matches, details);
        return matches.size() == 1 ? matches.get(0) : null;
    }

    // Story hides even its current router during rotation. Both pages need a live
    // binding and clipped geometry, but only details requires fully visible controls.
    private static void collectButtons(View view, int key, Rect viewport, Rect bounds,
                                       ArrayList<View> matches, boolean details) {
        if (view.getId() == key && view.isEnabled() && view.hasOnClickListeners()
                && (!details || visible(view))
                && view.getGlobalVisibleRect(bounds) && Rect.intersects(viewport, bounds)) {
            matches.add(view);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount() && matches.size() < 2; i++) {
                collectButtons(group.getChildAt(i), key, viewport, bounds, matches, details);
            }
        }
    }

    // A Story Activity can outlive many swipes. The session also distinguishes
    // a recycled button rebound to a different item at the very same coordinates.
    private boolean sameSession(Activity host) {
        return alive(host) && source.get() == host && CleanMetadata.INSTANCE.session(host) == session;
    }

    private boolean matches(Activity host, View button) {
        return button != null && sourceButton.get() == button && sameSession(host);
    }

    private boolean current() {
        Activity host = source.get();
        try {
            // A normal transition can hide the Story window before details resumes.
            if (pausedOnItem && alive(host) && !host.getWindow().getDecorView().isShown())
                return sameSession(host);
            return alive(host) && matches(host, router(host));
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    public static boolean requested(Activity host, int direction) {
        if (!landscape(direction) || Looper.myLooper() != MAIN.getLooper() ||
                foreground.get() != host || !alive(host) || !CleanPlayback.storyDetailsFullscreen()) return false;
        String name = host.getClass().getName();
        if ((!STORY.equals(name) && !TRANSPARENT.equals(name)) ||
                host.getResources().getConfiguration().orientation != Configuration.ORIENTATION_PORTRAIT ||
                host.isInPictureInPictureMode() || host.isInMultiWindowMode()) return false;
        try {
            View button = router(host);
            if (pending != null && pending.matches(host, button)) return true;
            pending = null;
            if (button == null) {
                Log.i(TAG, "No active Story router");
                return false;
            }
            CleanStoryLandscape request = new CleanStoryLandscape(host, button, direction);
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
        if (alive(host) && foreground.get() == host && host.hasWindowFocus() &&
                CleanPlayback.storyDetailsFullscreen() && current()) {
            // The host may ignore a click while changing items. Fall back exactly once.
            foreground.clear();
            try { host.setRequestedOrientation(direction); }
            catch (RuntimeException e) { Log.w(TAG, "Story rotation fallback failed"); }
            finally { foreground = new WeakReference<>(host); }
        }
    }

    public static void paused(Activity activity) {
        if (pending != null && pending.source.get() == activity) {
            if (pending.current()) pending.pausedOnItem = true;
            else pending = null;
        }
        if (foreground.get() == activity) foreground.clear();
    }

    public static void resumed(Activity activity) {
        foreground = new WeakReference<>(activity);
        CleanStoryLandscape request = pending;
        if (request == null) return;
        pending = null;
        if (activity.getTaskId() == request.task && DETAILS.equals(activity.getClass().getName()) &&
                CleanPlayback.storyDetailsFullscreen() &&
                SystemClock.uptimeMillis() - request.started < ROUTE_TIMEOUT_MS && request.current()) {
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
            if (page.hasWindowFocus()) {
                try {
                    View button = expandButton(page);
                    if (button != null && !sameSession(source.get())) return;
                    if (button != null && button.performClick()) {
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
