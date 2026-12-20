package app.revanced.bilibili.clean;

import android.app.Instrumentation;
import android.content.Intent;
import android.media.MediaPlayer;
import android.os.*;
import android.util.Log;
import java.io.*;
import java.util.Arrays;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Counterbalanced video playback with and without the actual model on a single worker. */
public final class VideoProbeTest extends Instrumentation {
    private VideoProbeActivity activity;
    private final ExecutorService executor=Executors.newSingleThreadExecutor(r -> new Thread(r,"SSN-probe"));
    private final StringBuilder log=new StringBuilder();
    private File audio;
    private int rounds;
    private boolean full, repeatReal;
    private long windowMs=12000;
    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        full="true".equals(args.getString("full"));
        repeatReal="true".equals(args.getString("repeatReal"));
        rounds=Integer.parseInt(args.getString("rounds","4"));
        start();
    }
    File asset(String name) throws IOException {
        File f=new File(getContext().getCacheDir(),name);
        try(InputStream in=getContext().getAssets().open(name);OutputStream out=new FileOutputStream(f)) {
            byte[] b=new byte[65536];
            for(int n;(n=in.read(b))!=-1;) out.write(b,0,n);
        }
        return f;
    }
    void note(String line) {
        Log.i("SSNFrames",line);
        log.append(line).append('\n');
    }
    private static long metric(MediaPlayer p,String key) {
        Object v=p.getMetrics().get(key);
        return v instanceof Number ? ((Number)v).longValue() : -1;
    }
    void trial(File file,String label,int index,boolean enabled) throws Exception {
        MediaPlayer p=new MediaPlayer();
        AtomicBoolean run=new AtomicBoolean(enabled);
        AtomicInteger checkpoints=new AtomicInteger();
        AtomicLong cpu=new AtomicLong();
        AtomicInteger completed=new AtomicInteger();
        CountDownLatch rendering=new CountDownLatch(1);
        Future<?> task=null;
        try {
            p.setSurface(activity.surface);
            p.setVolume(0,0);
            p.setDataSource(file.getPath());
            p.setOnInfoListener((mp,what,extra)->{
                if(what==MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) rendering.countDown();
                if(what==MediaPlayer.MEDIA_INFO_BUFFERING_START) activity.buffering();
                return false;
            });
            p.prepare();
            p.start();
            if(!rendering.await(10,TimeUnit.SECONDS)) throw new AssertionError("no video rendering");
            SystemClock.sleep(3000);
            if(enabled) {
                task=executor.submit(()->{
                    android.os.Process.setThreadPriority(14);
                    long start=Debug.threadCpuTimeNanos();
                    while(run.get()) {
                        long[] r=SponsorNative.detect(getContext().getAssets(),audio.getPath(),162563,()->{
                            checkpoints.incrementAndGet();
                            cpu.set((Debug.threadCpuTimeNanos()-start)/1000000);
                            return run.get();
                        });
                        if(!run.get()) break;
                        if(r==null || r.length<3 || Math.abs(r[1]-27033)>5000)
                            throw new AssertionError("inference "+Arrays.toString(r));
                        completed.incrementAndGet();
                        if(full) break;
                    }
                });
            }
            long in=metric(p,MediaPlayer.MetricsConstants.FRAMES);
            long drop=metric(p,MediaPlayer.MetricsConstants.FRAMES_DROPPED);
            runOnMainSync(()->activity.begin(p));
            if (full && enabled) {
                long t=SystemClock.elapsedRealtime();
                task.get(130,TimeUnit.SECONDS);
                windowMs=SystemClock.elapsedRealtime()-t;
                if(completed.get()!=1) throw new AssertionError("no complete prediction");
            } else SystemClock.sleep(windowMs);
            String[] stats={""};
            runOnMainSync(()->stats[0]=activity.end());
            run.set(false);
            long out=metric(p,MediaPlayer.MetricsConstants.FRAMES);
            long lost=metric(p,MediaPlayer.MetricsConstants.FRAMES_DROPPED);
            p.pause();
            if(task!=null) task.get(20,TimeUnit.SECONDS);
            String line=label+" run="+index+" on="+(enabled?1:0)+" "+stats[0]+
                " codecFrames="+(in<0||out<0?-1:out-in)+" codecDrop="+(drop<0||lost<0?-1:lost-drop)+
                " checks="+checkpoints.get()+" cpu="+cpu.get()+" completed="+completed.get();
            note(line);
            if(stats[0].equals("no_frames") || (enabled && checkpoints.get()<10))
                throw new AssertionError(line);
        } finally {
            run.set(false);
            p.release();
        }
    }
    @Override public void onStart() {
        Bundle result=new Bundle();
        int code=0;
        try {
            System.loadLibrary("biliclean_ssn");
            audio=asset("BV1CsgczHEXF.m4a");
            Intent i=new Intent(getContext(),VideoProbeActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity=(VideoProbeActivity)startActivitySync(i);
            if(!activity.ready.await(10,TimeUnit.SECONDS)) throw new AssertionError("no surface");
            if(full) {
                File clip=asset("full480.mp4");
                trial(clip,"full480",0,true);
                trial(clip,"full480",1,false);
            } else if(repeatReal) {
                File clip=asset("real480.mp4");
                for(int j=0;j<4;j++) trial(clip,"real480",4+j,j==0 || j==3);
            } else {
                String[] labels={"real480","stress1080"};
                File[] files={asset(labels[0]+".mp4"),asset(labels[1]+".mp4")};
                for(int j=0;j<rounds;j++) {
                    for(int k=0;k<2;k++) {
                        int v=(j+k)%2;
                        boolean on=(j%4==1 || j%4==2) ^ (v==1);
                        trial(files[v],labels[v],j,on);
                    }
                }
            }
            code=-1;
        } catch(Throwable e) {
            result.putString("error", Log.getStackTraceString(e));
        } finally {
            executor.shutdownNow();
            if(activity!=null) runOnMainSync(()->activity.finish());
            result.putString("result",log.toString());
            finish(code,result);
        }
    }
}
