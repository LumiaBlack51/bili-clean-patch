"""Run the production Story route selector against a small Android view tree."""
from pathlib import Path
import subprocess
import tempfile
import unittest

SOURCE = Path(__file__).resolve().parents[1] / "src/app/revanced/bilibili/clean/CleanStoryLandscape.java"

STUBS = {
    "androidx.annotation.Keep": "public @interface Keep {}",
    "android.graphics.Rect": """
        public class Rect {
            public int top, bottom;
            public static boolean intersects(Rect a, Rect b) {
                return a.top < b.bottom && b.top < a.bottom;
            }
        }
    """,
    "android.content.pm.ActivityInfo": """
        public class ActivityInfo {
            public static final int SCREEN_ORIENTATION_LANDSCAPE=0, SCREEN_ORIENTATION_REVERSE_LANDSCAPE=8,
                SCREEN_ORIENTATION_SENSOR_LANDSCAPE=6, SCREEN_ORIENTATION_USER_LANDSCAPE=11;
        }
    """,
    "android.content.res.Configuration": """
        public class Configuration {
            public static final int ORIENTATION_PORTRAIT=1, ORIENTATION_LANDSCAPE=2;
            public int orientation=1;
        }
    """,
    "android.content.res.Resources": """
        public class Resources {
            public Configuration getConfiguration() { return new Configuration(); }
            public int getIdentifier(String key, String type, String pkg) {
                return key.equals("story_ctrl_router") ? 1 : key.equals("gemini_halfscreen_expand") ? 2 : 3;
            }
        }
    """,
    "android.os.SystemClock": """
        public class SystemClock {
            static long now;
            public static long uptimeMillis() { return now; }
        }
    """,
    "android.os.Looper": """
        public class Looper {
            static final Looper main = new Looper();
            public static Looper getMainLooper() { return main; }
            public static Looper myLooper() { return main; }
        }
    """,
    "android.os.Handler": """
        import java.util.*;
        public class Handler {
            private static final TreeMap<Long, List<Runnable>> queue = new TreeMap<>();
            public Handler(Looper l) {}
            public Looper getLooper() { return Looper.getMainLooper(); }
            public void postDelayed(Runnable r, long ms) {
                queue.computeIfAbsent(SystemClock.now + ms, n -> new ArrayList<>()).add(r);
            }
            public static void advance(long ms) {
                long until = SystemClock.now + ms;
                while (!queue.isEmpty() && queue.firstKey() <= until) {
                    SystemClock.now = queue.firstKey();
                    queue.pollFirstEntry().getValue().forEach(Runnable::run);
                }
                SystemClock.now = until;
            }
        }
    """,
    "android.util.Log": """
        public class Log {
            public static void i(String tag, String message) {}
            public static void w(String tag, String message) {}
        }
    """,
    "android.view.View": """
        public class View {
            public boolean shown=false, listener=true, enabled=true, clipped=false;
            public int clicks, top, bottom, id=1;
            public float alpha=1;
            public View parent;
            public View(int top, int bottom) { this.top=top; this.bottom=bottom; }
            public int getId() { return id; }
            public Object getParent() { return parent; }
            public float getAlpha() { return alpha; }
            public boolean isShown() { return shown && (parent==null || parent.isShown()); }
            public boolean getGlobalVisibleRect(android.graphics.Rect r) {
                r.top=top; r.bottom=bottom;
                return !clipped;
            }
            public boolean hasOnClickListeners() { return listener; }
            public boolean isEnabled() { return enabled; }
            public View findViewById(int id) { return getId()==id ? this : null; }
            public boolean performClick() { clicks++; return listener; }
        }
    """,
    "android.view.ViewGroup": """
        public class ViewGroup extends View {
            final View[] children;
            public ViewGroup(View... children) {
                super(0,2358);
                shown=true;
                this.children=children;
                for (View child : children) child.parent=this;
            }
            public int getId() { return id==1 ? 0 : id; }
            public int getChildCount() { return children.length; }
            public View getChildAt(int i) { return children[i]; }
            public View findViewById(int id) {
                for (View child : children) {
                    View found = child.findViewById(id);
                    if (found!=null) return found;
                }
                return null;
            }
        }
    """,
    "android.app.Activity": """
        import android.view.View;
        import android.content.res.Resources;
        public class Activity {
            public View root;
            public View bound;
            public Object session;
            public int rotations;
            public Activity getWindow() { return this; }
            public View getDecorView() { return root; }
            public int getTaskId() { return 1; }
            public boolean isDestroyed() { return false; }
            public boolean isFinishing() { return false; }
            public Resources getResources() { return new Resources(); }
            public String getPackageName() { return "tv.danmaku.bili"; }
            public boolean isInPictureInPictureMode() { return false; }
            public boolean isInMultiWindowMode() { return false; }
            public boolean hasWindowFocus() { return true; }
            public void setRequestedOrientation(int dir) { rotations++; }
            public View findViewById(int id) { return root.findViewById(id); }
            public Activity getCurrentFragment() { return this; }
            public View getView() { return root; }
        }
    """,
    "app.revanced.bilibili.clean.CleanPlayback": """
        public class CleanPlayback {
            public static boolean enabled=true;
            public static boolean storyDetailsFullscreen() { return enabled; }
            public static android.view.View boundPanel(android.app.Activity page) { return page.bound; }
        }
    """,
    "app.revanced.bilibili.clean.CleanMetadata": """
        public class CleanMetadata {
            public static final CleanMetadata INSTANCE = new CleanMetadata();
            public Object session(android.app.Activity page) { return page.session; }
        }
    """,
    "com.bilibili.ship.theseus.detail.UnitedBizDetailsActivity": """
        public class UnitedBizDetailsActivity extends android.app.Activity {}
    """,
    "com.bilibili.video.story.StoryTransparentActivity": """
        import android.view.*;
        import static android.os.Handler.advance;
        import com.bilibili.ship.theseus.detail.UnitedBizDetailsActivity;
        import app.revanced.bilibili.clean.CleanPlayback;
        import static app.revanced.bilibili.clean.CleanStoryLandscape.*;
        public class StoryTransparentActivity extends android.app.Activity {
            static View expand(int top) {
                var button = new View(top, top+100);
                button.id = 2;
                button.shown = true;
                return button;
            }
            static void changedStory() {
                var host = new StoryTransparentActivity();
                var first = new View(2200,2300);
                var second = new View(4600,4700);
                host.root = new ViewGroup(first, second);
                resumed(host);
                assert requested(host,0);
                advance(500);
                first.clipped = true;
                second.top = 2200;
                second.bottom = 2300;
                advance(7500);
                assert host.rotations==0 : "expired request rotated a different item";

                assert requested(host,0) && second.clicks==1;
                advance(500);
                first.clipped = false;
                second.clipped = true;
                assert requested(host,0) && first.clicks==2 : "swallowed new item request";
                assert requested(host,0) && first.clicks==2 : "duplicate same item";
                advance(7500);
                assert host.rotations==0 : "old timeout affected the replacement";
                advance(500);
                assert host.rotations==1 : "missing same item fallback";

                host.session = new Object();
                assert requested(host,0);
                host.session = new Object();
                assert requested(host,0) && first.clicks==4 : "same button rebound to a new item";
                host.session = new Object();
                advance(8000);
                assert host.rotations==1 : "stale rebound fallback";

                assert requested(host,0);
                first.clipped = true;
                second.clipped = false;
                var button = expand(500);
                var details = new UnitedBizDetailsActivity();
                details.root = new ViewGroup(button);
                paused(host);
                resumed(details);
                advance(15150);
                assert button.clicks==0 : "expired click expanded unrelated details";
            }
            static void detailsButtons() {
                var host = new StoryTransparentActivity();
                host.root = new ViewGroup(new View(2200,2300));
                for (int state=0; state<8; state++) {
                    resumed(host);
                    assert requested(host,0);
                    paused(host);
                    var details = new UnitedBizDetailsActivity();
                    var old = expand(2600);
                    var active = expand(500);
                    var oldPanel = new ViewGroup(old);
                    if (state==1) old.enabled=false;
                    if (state==2) old.listener=false;
                    if (state>=3) { old.top=500; old.bottom=600; }
                    if (state==3) oldPanel.shown=false;
                    if (state==4) oldPanel.alpha=0;
                    if (state==5) old.clipped=true;
                    var activePanel = new ViewGroup(active);
                    oldPanel.id=activePanel.id=3;
                    details.root = new ViewGroup(oldPanel, activePanel);
                    if (state==7) details.bound=active;
                    resumed(details);
                    if (state==6) {
                        advance(300);
                        assert old.clicks+active.clicks==0 : "ambiguous expansion";
                        old.clipped = true;
                    }
                    advance(15150);
                    assert old.clicks==0 && active.clicks==1 : "wrong details button " + state;
                }

                resumed(host);
                assert requested(host,0);
                paused(host);
                var page = new UnitedBizDetailsActivity();
                var late = expand(500);
                page.root = new ViewGroup(expand(2600));
                host.root.shown = false;
                resumed(page);
                advance(600);
                page.root = new ViewGroup(late);
                advance(150);
                assert late.clicks==1 : "did not retry when button attached";

                host.root.shown = true;
                resumed(host);
                assert requested(host,0);
                paused(host);
                resumed(page);
                host.session = new Object();
                advance(15150);
                assert late.clicks==1 : "source changed before late expansion";
            }
            public static void main(String[] args) {
                var host = new StoryTransparentActivity();
                var old = new View(-2474,-2358);
                old.listener=false;
                var above = new View(-116,0);
                var current = new View(2242,2358);
                var below = new View(4600,4716);
                var next = new View(6958,7074);
                host.root = new ViewGroup(old, above, new ViewGroup(current), below, next);
                resumed(host);
                assert requested(host,0) : "active route missed after swipe";
                assert current.clicks==1 && old.clicks+above.clicks+below.clicks+next.clicks==0;
                assert requested(host,0) && current.clicks==1;
                paused(host);
                resumed(host);

                current.clipped=true;
                assert !requested(host,0);
                current.clipped=false;
                current.enabled=false;
                assert !requested(host,0);
                current.enabled=true;
                current.listener=false;
                assert !requested(host,0);
                current.listener=true;
                below.top=2242;
                below.bottom=2358;
                assert !requested(host,0) : "two eligible controls";
                assert current.clicks==1 && below.clicks==0;

                current.clipped=true;
                CleanPlayback.enabled=false;
                assert !requested(host,0);
                CleanPlayback.enabled=true;
                assert requested(host,0) && below.clicks==1 && current.clicks==1;
                changedStory();
                detailsButtons();
            }
        }
    """,
}


class StoryRouteTest(unittest.TestCase):
    def test_recycled_pages(self):
        with tempfile.TemporaryDirectory() as tmp:
            files = []
            for name, body in STUBS.items():
                package, _, cls = name.rpartition(".")
                path = Path(tmp) / (cls + ".java")
                path.write_text(f"package {package};\n{body}", encoding="utf-8")
                files.append(str(path))
            subprocess.run(["javac", "-encoding", "UTF-8", "-d", tmp, str(SOURCE), *files], check=True)
            subprocess.run(["java", "-ea", "-cp", tmp, "com.bilibili.video.story.StoryTransparentActivity"],
                           check=True)


if __name__ == "__main__":
    unittest.main()
