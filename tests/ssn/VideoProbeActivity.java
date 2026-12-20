package app.revanced.bilibili.clean;

import android.app.Activity;
import android.graphics.SurfaceTexture;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Surface;
import android.view.TextureView;
import android.view.WindowManager;
import android.media.MediaPlayer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;

/** Measures delivered video frames, independently of the player's audio clock. */
public final class VideoProbeActivity extends Activity implements TextureView.SurfaceTextureListener {
    final CountDownLatch ready = new CountDownLatch(1);
    final Handler ui = new Handler(Looper.getMainLooper());
    Surface surface;
    private MediaPlayer player;
    private long begin, lastFrame, lastPoll, firstTimestamp, prevTimestamp;
    private int initialPos, previousPos, stalls, maxPollGap, frames, longGaps, buffering;
    private final ArrayList<Long> gaps = new ArrayList<>();
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (player == null) return;
            long now=SystemClock.elapsedRealtime();
            int current=player.getCurrentPosition();
            maxPollGap=Math.max(maxPollGap,(int)(now-lastPoll));
            if(current<=previousPos) stalls++;
            previousPos=current;
            lastPoll=now;
            ui.postDelayed(this,100);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        TextureView view=new TextureView(this);
        view.setSurfaceTextureListener(this);
        setContentView(view);
    }
    @Override public void onSurfaceTextureAvailable(SurfaceTexture texture,int w,int h) {
        surface=new Surface(texture);
        ready.countDown();
    }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture t,int w,int h) {}
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
        surface.release();
        return true;
    }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) {
        if(player==null) return;
        long ts=texture.getTimestamp();
        if(ts==prevTimestamp) return;
        if(frames==0) firstTimestamp=ts;
        prevTimestamp=ts;
        long now=SystemClock.elapsedRealtimeNanos();
        if(lastFrame!=0) {
            long delta=now-lastFrame;
            gaps.add(delta);
            if(delta>=100000000L) longGaps++;
        }
        lastFrame=now;
        frames++;
    }
    void begin(MediaPlayer p) {
        frames=stalls=maxPollGap=longGaps=buffering=0;
        lastFrame=0;prevTimestamp=Long.MIN_VALUE;
        gaps.clear();
        player=p;
        initialPos=previousPos=p.getCurrentPosition();
        begin=lastPoll=SystemClock.elapsedRealtime();
        ui.postDelayed(poll,100);
    }
    void buffering() { if(player!=null) buffering++; }
    String end() {
        ui.removeCallbacks(poll);
        long ms=SystemClock.elapsedRealtime()-begin;
        int pos=player.getCurrentPosition()-initialPos;
        player=null;
        if(gaps.isEmpty()) return "no_frames";
        Collections.sort(gaps);
        double p95=gaps.get((gaps.size()-1)*95/100)/1e6;
        double max=gaps.get(gaps.size()-1)/1e6;
        return "wall="+ms+" pos="+pos+" frames="+frames+" fps="+frames*1000.0/ms+
            " span="+(prevTimestamp-firstTimestamp)/1e6+" gap95="+p95+" gapMax="+max+
            " gap100="+longGaps+" uiMax="+maxPollGap+" stalls="+stalls+" buffering="+buffering;
    }
}
