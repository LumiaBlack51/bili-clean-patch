package app.revanced.bilibili.clean;

import android.app.Instrumentation;
import android.content.res.AssetManager;
import android.os.*;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import java.io.*;

class SponsorNative {
    static native long[] detect(AssetManager assets, String path, long duration, BooleanSupplier current);
}

/** Standalone emulator smoke test. No host accounts or network access required. */
public final class SsnTest extends Instrumentation {
    // A separate Android player reads the same file. The main looper measures
    // forward progress, without invoking the detector or sharing its executor.
    private static final class Probe implements Runnable {
        final android.media.MediaPlayer player = new android.media.MediaPlayer();
        final Handler ui = new Handler(Looper.getMainLooper());
        int previous, stalls, samples;
        long last, maxGap;
        void start(File file) throws IOException {
            player.setDataSource(file.getPath());
            player.setVolume(0,0);
            player.prepare();
            player.start();
            last=SystemClock.elapsedRealtime();
            ui.postDelayed(this,250);
        }
        public void run() {
            long now=SystemClock.elapsedRealtime();
            maxGap=Math.max(maxGap,now-last);
            last=now;
            int pos=player.getCurrentPosition();
            if(samples>0 && pos<=previous) stalls++;
            samples++;
            previous=pos;
            ui.postDelayed(this,250);
        }
        void stop() {
            ui.removeCallbacks(this);
            player.release();
        }
    }

    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }
    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            android.os.Process.setThreadPriority(14);
            System.loadLibrary("biliclean_ssn");
            AssetManager assets=getContext().getAssets();
            File f=new File(getContext().getCacheDir(),"sample.m4a");
            long[] durations={162563,150628,292989,663417};
            String[] ids={"BV1CsgczHEXF","BV1UUXhBvEos","BV1DNQUYsEqU","BV19drWB4ELi"};
            StringBuilder output=new StringBuilder();
            for (int i=0;i<ids.length;i++) {
                try (InputStream in=assets.open(ids[i]+".m4a"); OutputStream out=new FileOutputStream(f)) {
                    byte[] buffer=new byte[65536];
                    for(int n;(n=in.read(buffer))>=0;) out.write(buffer,0,n);
                }
                if (i==0) {
                    int[] count={0};
                    long[] cancelled=SponsorNative.detect(assets,f.getPath(),durations[i],()->++count[0]<10);
                    if(cancelled!=null || count[0]!=10) throw new AssertionError("cancellation "+count[0]);
                }
                Probe probe = new Probe();
                probe.start(f);
                long t=SystemClock.elapsedRealtime();
                long[] r;
                try { r=SponsorNative.detect(assets,f.getPath(),durations[i],()->true); }
                finally { runOnMainSync(probe::stop); }
                long elapsed=SystemClock.elapsedRealtime()-t;
                String line=ids[i]+" "+Arrays.toString(r)+" elapsed="+elapsed+
                    " played="+probe.previous+" samples="+probe.samples+
                    " stalls="+probe.stalls+" maxGapMs="+probe.maxGap;
                if(probe.samples<2 || probe.previous<elapsed*.8) throw new AssertionError(line);
                android.util.Log.i("SsnTest",line);
                output.append(line).append('\n');
                if(r==null || r.length%3!=0 || (i==1)!=(r.length==0)) throw new AssertionError(line);
                for(int j=0;j<r.length;j+=3) if(r[j+1]<0 || r[j+2]<=r[j+1] || r[j+2]>durations[i]+300) throw new AssertionError(line);
                if(i==0 && (Math.abs(r[1]-27033)>5000 || Math.abs(r[2]-44300)>5000)) throw new AssertionError(line);
                if(i==3 && (r.length!=6 || Math.abs(r[1]-376883)>5000 || Math.abs(r[4]-640334)>5000))
                    throw new AssertionError(line);
                if(i==2 && (Math.abs(r[1]-77788)>5000 || Math.abs(r[2]-122222)>5000)) throw new AssertionError(line);
            }
            f.delete();
            result.putString("result",output.toString());
            finish(-1,result);
        } catch(Throwable e) {
            result.putString("error",android.util.Log.getStackTraceString(e));
            finish(0,result);
        }
    }
}
