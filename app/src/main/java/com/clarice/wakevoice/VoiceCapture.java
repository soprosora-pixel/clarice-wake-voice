package com.clarice.wakevoice;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;

/** Mono PCM16 at 16 kHz. One capture can cross the end of playback.
 * Timing is based on actual samples, including partial AudioRecord reads. */
public final class VoiceCapture {
    private static final int BYTES_MS=32;
    private static final int PRE=480*BYTES_MS, END=1200*BYTES_MS, OVERLAP_END=960*BYTES_MS;
    private final boolean quick;
    public VoiceCapture(){this(false);}
    public VoiceCapture(boolean quick){this.quick=quick;}
    public boolean draining(){return drain;}
    // Bound outstanding work: one running turn and only the most recent pending one.
    public static java.util.concurrent.ThreadPoolExecutor turnLane(){
        return new java.util.concurrent.ThreadPoolExecutor(1,1,0L,java.util.concurrent.TimeUnit.MILLISECONDS,
            new java.util.concurrent.ArrayBlockingQueue<Runnable>(1),
            new java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy());
    }
    private static final int MAX=14400*BYTES_MS;
    public static final class Clip {
        public final byte[] pcm;
        public final boolean overlap, local, tooLong;
        public final long generation;
        Clip(byte[] data,boolean overlap,boolean local,boolean tooLong,long gen){
            this.pcm=data; this.overlap=overlap; this.local=local;
            this.tooLong=tooLong; generation=gen;
        }
    }
    private final ArrayDeque<byte[]> history=new ArrayDeque<>();
    private final ByteArrayOutputStream audio=new ByteArrayOutputStream();
    private int saved, quiet, voiced;
    private double floor=18, echo=180, onset;
    private boolean overlap,local,drain,previousPlayback;
    private long generation;
    public boolean collecting(){return audio.size()!=0;}
    public void reset(){
        history.clear(); saved=0; quiet=0; voiced=0; audio.reset();
        overlap=false; local=false; drain=false;
    }
    public Clip push(byte[] frame,double rms,boolean playing,boolean speakingLocally,
                     boolean cooling,long gen){
        int bytes=frame.length;
        if(bytes==0)return null;
        if(generation!=gen){reset();generation=gen;}
        boolean busy=collecting();
        if(playing!=previousPlayback){
            history.clear();saved=0;previousPlayback=playing;
            if(playing)echo=180;
        }
        double normal=Math.max(18,1.45*floor+7);
        if(!busy && !playing && !cooling && rms<normal)
            floor=Math.max(8,Math.min(95,floor*.92+rms*.08));
        if(!busy && playing)
            echo=Math.max(100,Math.min(1200,echo*.90+rms*.10));
        double limit=playing ? Math.max(220,echo*1.35) : normal;
        if(drain){
            quiet=rms<limit?quiet+bytes:0;
            if(quiet>=END)reset();
            return null;
        }
        if(!busy){
            // Keep the start of an immediate reply, but do not open a turn on residual echo.
            history.addLast(frame);saved+=bytes;
            while(saved>PRE && history.size()>1)saved-=history.removeFirst().length;
            if((cooling&&!playing)||rms<limit)return null;
            onset=limit;
            for(byte[] past:history)audio.write(past,0,past.length);
            history.clear();saved=0;voiced=bytes;
        }else{
            audio.write(frame,0,bytes);
            if(playing && !overlap)onset=limit;
            // Do not let the speaker's own level raise the threshold on softer syllables.
            if(rms >= (playing?Math.max(150,onset*.72):Math.max(14,normal*.78))){
                voiced+=bytes;quiet=0;
            }else quiet+=bytes;
        }
        overlap|=playing;local|=playing&&speakingLocally;
        int end=quick&&voiced<=3200*BYTES_MS?720*BYTES_MS:END;
        boolean complete=quiet>=(overlap?OVERLAP_END:end);
        if(!complete && audio.size()<MAX)return null;
        Clip result=null;
        if(voiced>=(overlap?240:160)*BYTES_MS)
            result=new Clip(complete?audio.toByteArray():new byte[0],overlap,local,!complete,generation);
        reset();
        drain=!complete; // Never treat a trailing fragment as a fresh instruction.
        return result;
    }
}
