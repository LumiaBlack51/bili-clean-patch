package app.biliclean.diagnostics;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.app.Instrumentation;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Bundle;
import android.os.Process;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.LinkedHashSet;
import java.util.Set;

/** Read the host's system exit history after a normal (uninstrumented) run. */
public final class ExitReport extends Instrumentation {
    private static final String HOST = "tv.danmaku.bili";
    private static final int MAX_TRACE_BYTES = 32 * 1024 * 1024;
    private Bundle options;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        options = arguments == null ? Bundle.EMPTY : new Bundle(arguments);
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            Context host = getTargetContext();
            if (!HOST.equals(host.getPackageName())) throw new IllegalStateException("Unexpected target");
            long from = Long.parseLong(options.getString("fromMs", ""));
            long until = Long.parseLong(options.getString("untilMs", ""));
            if (from <= 0 || until < from) throw new IllegalArgumentException("Invalid device time window");
            Set<Integer> pids = new LinkedHashSet<>();
            for (String value : options.getString("pids", "").split(",", -1)) {
                int pid = Integer.parseInt(value);
                if (pid <= 0) throw new IllegalArgumentException("Invalid PID");
                pids.add(pid);
            }
            PackageInfo pkg = host.getPackageManager().getPackageInfo(HOST, 0);
            JSONObject report = new JSONObject();
            report.put("package", HOST);
            report.put("versionName", pkg.versionName);
            report.put("versionCode", pkg.getLongVersionCode());
            report.put("fromMs", from);
            report.put("untilMs", until);
            JSONArray exits = new JSONArray();
            ActivityManager manager = host.getSystemService(ActivityManager.class);
            for (int pid : pids) {
                for (ApplicationExitInfo info : manager.getHistoricalProcessExitReasons(HOST, pid, 0)) {
                    if (info.getPid() != pid || info.getPackageUid() != Process.myUid()
                            || !HOST.equals(info.getProcessName())
                            || info.getTimestamp() < from || info.getTimestamp() > until) continue;
                    JSONObject row = new JSONObject();
                    row.put("pid", pid);
                    row.put("timestampMs", info.getTimestamp());
                    row.put("reasonCode", info.getReason());
                    row.put("status", info.getStatus());
                    row.put("importance", info.getImportance());
                    byte[] summary = info.getProcessStateSummary();
                    if (summary != null) {
                        String value = new String(summary, java.nio.charset.StandardCharsets.UTF_8);
                        if (value.startsWith("BiliCleanDiag/")) row.put("diagnosticPhase", value);
                    }
                    row.put("trace", collectTrace(host, info));
                    exits.put(row);
                }
            }
            report.put("exits", exits);
            result.putString("report", report.toString());
            finish(Activity.RESULT_OK, result);
        } catch (Exception e) {
            result.putString("error", Log.getStackTraceString(e));
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private static JSONObject collectTrace(Context host, ApplicationExitInfo info) throws Exception {
        JSONObject trace = new JSONObject();
        File temp = null;
        try (InputStream in = info.getTraceInputStream()) {
            if (in == null) return trace.put("state", "not_provided");
            File dir = host.getExternalFilesDir("biliclean-diagnostics");
            if (dir == null) throw new IOException("App diagnostic directory unavailable");
            temp = File.createTempFile("exit-", ".part", dir);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            int total = 0;
            try (FileOutputStream out = new FileOutputStream(temp)) {
                byte[] buffer = new byte[8192];
                for (int n; (n = in.read(buffer)) != -1; ) {
                    total += n;
                    if (total > MAX_TRACE_BYTES) return trace.put("state", "exceeds_32_MiB");
                    digest.update(buffer, 0, n);
                    out.write(buffer, 0, n);
                }
            }
            if (total == 0) return trace.put("state", "empty");
            File file = new File(dir, "exit-" + info.getPid() + "-" + info.getTimestamp() + ".trace");
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            temp = null;
            StringBuilder hex = new StringBuilder();
            for (byte b : digest.digest()) hex.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
            trace.put("state", "saved");
            trace.put("bytes", total);
            trace.put("sha256", hex);
            trace.put("path", file.getAbsolutePath());
            return trace;
        } catch (IOException | SecurityException e) {
            trace.put("state", "read_or_store_error");
            return trace.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally {
            if (temp != null && temp.exists() && !temp.delete()) {
                Log.w("BiliCleanDiag", "Could not remove a partial diagnostic file");
            }
        }
    }
}
