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
                return key.equals("story_ctrl_router") ? 1 : 2;
            }
        }
    """,
    "android.os.SystemClock": "public class SystemClock { public static long uptimeMillis() { return 0; } }",
    "android.os.Looper": """
        public class Looper {
            static final Looper main = new Looper();
            public static Looper getMainLooper() { return main; }
            public static Looper myLooper() { return main; }
        }
    """,
    "android.os.Handler": """
        public class Handler {
            public Handler(Looper l) {}
            public Looper getLooper() { return Looper.getMainLooper(); }
            public void postDelayed(Runnable r, long ms) {}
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
            public int clicks, top, bottom;
            public View(int top, int bottom) { this.top=top; this.bottom=bottom; }
            public int getId() { return 1; }
            public boolean isShown() { return shown; }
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
            }
            public int getId() { return 0; }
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
            public int getTaskId() { return 1; }
            public boolean isDestroyed() { return false; }
            public boolean isFinishing() { return false; }
            public Resources getResources() { return new Resources(); }
            public String getPackageName() { return "tv.danmaku.bili"; }
            public boolean isInPictureInPictureMode() { return false; }
            public boolean isInMultiWindowMode() { return false; }
            public boolean hasWindowFocus() { return true; }
            public void setRequestedOrientation(int dir) {}
            public View findViewById(int id) { return root.findViewById(id); }
            public Activity getCurrentFragment() { return this; }
            public View getView() { return root; }
        }
    """,
    "app.revanced.bilibili.clean.CleanPlayback": """
        public class CleanPlayback {
            public static boolean enabled=true;
            public static boolean storyDetailsFullscreen() { return enabled; }
        }
    """,
    "com.bilibili.video.story.StoryTransparentActivity": """
        import android.view.*;
        import app.revanced.bilibili.clean.CleanPlayback;
        import static app.revanced.bilibili.clean.CleanStoryLandscape.*;
        public class StoryTransparentActivity extends android.app.Activity {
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
