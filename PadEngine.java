package com.ripardo.pads;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Motor de áudio nativo: toca os pads, filtro, EQ e metrônomo direto no AudioTrack. */
public class PadEngine implements Runnable {
    public interface Listener { void beat(int b); }

    public static class Sample {
        public final float[] l, r; public final int sr;
        public Sample(float[] l, float[] r, int sr) { this.l = l; this.r = r; this.sr = sr; }
    }

    static final int SR = 48000, N = 256;
    static final int[][] EX = {{0}, {0, 4}, {0, 3}, {0, 2}, {0, 5}};

    public Listener listener;
    private final ConcurrentLinkedQueue<Runnable> q = new ConcurrentLinkedQueue<>();
    private volatile boolean running;
    private Thread thread;

    // Estado: só é alterado dentro da thread de áudio (via fila de comandos)
    private final HashMap<String, Sample> smp = new HashMap<>();
    private final HashMap<String, Double> lvl = new HashMap<>();
    private final HashMap<String, float[]> gm = new HashMap<>();
    private final ArrayList<Voice> voices = new ArrayList<>();
    private final ArrayList<Click> clicks = new ArrayList<>();
    private Sample metSample;
    private double bright = 60, move = 30, vol = 70, fin = 4, fout = 5, eqL = 0, eqM = 0, eqH = 0, bpm = 90, mtune = 0, mvol = 80;
    private boolean eqDirty = true;
    private final Bq lp = new Bq(), eL = new Bq(), eM = new Bq(), eH = new Bq();
    private long frame = 0; private double lfoPh = 0;
    private boolean metRun = false, metAcc = true; private int metBeats = 4, metSub = 1, metType = 0, metIdx = 0; private long metNext = 0;
    private int rng = 22222;
    private final float[] bl = new float[N], br = new float[N], out = new float[N * 2];

    private class Voice {
        int semi, mode; float env = 0f, step; boolean rel = false;
        final HashMap<String, double[]> pos = new HashMap<>();
        double subPh = 0; final Bq air = new Bq(); boolean airInit = false;
    }

    private class Click {
        int type, off, n = 0; double f, sp = 0; float v, prev = 0f; Sample s;
    }

    static class Bq {
        double b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0, z1l = 0, z2l = 0, z1r = 0, z2r = 0;
        void set(double nb0, double nb1, double nb2, double a0, double na1, double na2) {
            b0 = nb0 / a0; b1 = nb1 / a0; b2 = nb2 / a0; a1 = na1 / a0; a2 = na2 / a0;
        }
        void lowpass(double f, double q) {
            double w = 2 * Math.PI * f / SR, c = Math.cos(w), al = Math.sin(w) / (2 * q);
            set((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + al, -2 * c, 1 - al);
        }
        void bandpass(double f, double q) {
            double w = 2 * Math.PI * f / SR, c = Math.cos(w), al = Math.sin(w) / (2 * q);
            set(al, 0, -al, 1 + al, -2 * c, 1 - al);
        }
        void peaking(double f, double q, double db) {
            double A = Math.pow(10, db / 40), w = 2 * Math.PI * f / SR, c = Math.cos(w), al = Math.sin(w) / (2 * q);
            set(1 + al * A, -2 * c, 1 - al * A, 1 + al / A, -2 * c, 1 - al / A);
        }
        void lowshelf(double f, double db) {
            double A = Math.pow(10, db / 40), w = 2 * Math.PI * f / SR, c = Math.cos(w);
            double al = Math.sin(w) / 2 * Math.sqrt(2), t = 2 * Math.sqrt(A) * al;
            set(A * ((A + 1) - (A - 1) * c + t), 2 * A * ((A - 1) - (A + 1) * c), A * ((A + 1) - (A - 1) * c - t),
                (A + 1) + (A - 1) * c + t, -2 * ((A - 1) + (A + 1) * c), (A + 1) + (A - 1) * c - t);
        }
        void highshelf(double f, double db) {
            double A = Math.pow(10, db / 40), w = 2 * Math.PI * f / SR, c = Math.cos(w);
            double al = Math.sin(w) / 2 * Math.sqrt(2), t = 2 * Math.sqrt(A) * al;
            set(A * ((A + 1) + (A - 1) * c + t), -2 * A * ((A - 1) + (A + 1) * c), A * ((A + 1) + (A - 1) * c - t),
                (A + 1) - (A - 1) * c + t, 2 * ((A - 1) - (A + 1) * c), (A + 1) - (A - 1) * c - t);
        }
        float l(float x) { double y = b0 * x + z1l; z1l = b1 * x - a1 * y + z2l; z2l = b2 * x - a2 * y; return (float) y; }
        float r(float x) { double y = b0 * x + z1r; z1r = b1 * x - a1 * y + z2r; z2r = b2 * x - a2 * y; return (float) y; }
    }

    // ---------- API (pode ser chamada de qualquer thread) ----------
    private void post(Runnable r) { q.add(r); }

    public void start() {
        if (running) return;
        running = true;
        thread = new Thread(this, "pad-audio");
        thread.start();
    }

    public void stopEngine() {
        running = false;
        if (thread != null) { try { thread.join(500); } catch (InterruptedException e) { } }
    }

    public void setSample(final String key, final Sample s) { post(new Runnable() { public void run() { if (s == null) smp.remove(key); else smp.put(key, s); } }); }
    public void dropLayer(final String key) { post(new Runnable() { public void run() { smp.remove(key); lvl.remove(key); gm.remove(key); } }); }
    public void setMetSample(final Sample s) { post(new Runnable() { public void run() { metSample = s; } }); }

    public void setParam(final String k, final double v) {
        post(new Runnable() { public void run() {
            switch (k) {
                case "bright": bright = v; break;
                case "move": move = v; break;
                case "vol": vol = v; break;
                case "fin": fin = v; break;
                case "fout": fout = v; break;
                case "eqL": eqL = v; eqDirty = true; break;
                case "eqM": eqM = v; eqDirty = true; break;
                case "eqH": eqH = v; eqDirty = true; break;
                case "bpm": bpm = v; break;
                case "mtune": mtune = v; break;
                case "mvol": mvol = v; break;
                default: lvl.put(k, v / 100.0);
            }
        } });
    }

    public void play(final int k, final int oct, final int mode) {
        post(new Runnable() { public void run() {
            for (Voice v : voices) if (!v.rel) { v.rel = true; v.step = 1f / (float) (Math.max(.2, fout) * SR); }
            Voice n = new Voice();
            n.semi = (k > 6 ? k - 12 : k) + 12 * oct;
            n.mode = (mode >= 0 && mode < EX.length) ? mode : 0;
            n.step = 1f / (float) (Math.max(.2, fin) * SR);
            voices.add(n);
            while (voices.size() > 5) voices.remove(0);
        } });
    }

    public void stopAll() {
        post(new Runnable() { public void run() {
            for (Voice v : voices) if (!v.rel) { v.rel = true; v.step = 1f / (float) (Math.max(.2, fout) * SR); }
        } });
    }

    public void metCfg(final int beats, final int sub, final int type, final boolean acc) {
        post(new Runnable() { public void run() { metBeats = Math.max(1, beats); metSub = Math.max(1, sub); metType = type; metAcc = acc; } });
    }
    public void metStart() { post(new Runnable() { public void run() { metRun = true; metIdx = 0; metNext = frame; } }); }
    public void metStop() { post(new Runnable() { public void run() { metRun = false; } }); }
    public void metTest() {
        post(new Runnable() { public void run() { spawn(metType, true, false, 0); spawn(metType, false, false, (int) (0.4 * SR)); } });
    }

    // ---------- thread de áudio ----------
    @Override public void run() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
        int ch = AudioFormat.CHANNEL_OUT_STEREO, enc = AudioFormat.ENCODING_PCM_FLOAT;
        int min = AudioTrack.getMinBufferSize(SR, ch, enc);
        int bytes = Math.max(min * 3, 8192 * 2 * 4); // ~170 ms de folga: estável mesmo se o celular engasgar
        AudioTrack track = new AudioTrack.Builder()
            .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(new AudioFormat.Builder().setEncoding(enc).setSampleRate(SR).setChannelMask(ch).build())
            .setBufferSizeInBytes(bytes).setTransferMode(AudioTrack.MODE_STREAM).build();
        track.play();
        while (running) {
            block();
            track.write(out, 0, out.length, AudioTrack.WRITE_BLOCKING);
        }
        track.stop();
        track.release();
    }

    private float rnd() { rng ^= rng << 13; rng ^= rng >>> 17; rng ^= rng << 5; return rng * (1f / 2147483648f); }
    static double hz(double m) { return 440 * Math.pow(2, (m - 69) / 12); }

    private void block() {
        Runnable c;
        while ((c = q.poll()) != null) c.run();
        for (int i = 0; i < N; i++) { bl[i] = 0f; br[i] = 0f; }

        // ganho suavizado de cada camada
        for (String k : lvl.keySet()) {
            double lv = lvl.get(k);
            boolean has = smp.containsKey(k);
            float tgt = (float) (lv * lv) * (has ? 1.1f : k.equals("sub") ? .4f : k.equals("air") ? .45f : 1.1f);
            float[] g = gm.get(k);
            if (g == null) { g = new float[]{tgt, tgt}; gm.put(k, g); }
            g[0] = g[1]; g[1] = g[0] + (tgt - g[0]) * .25f;
        }

        // vozes
        for (int vi = 0; vi < voices.size(); vi++) {
            Voice v = voices.get(vi);
            float eS = v.env, eE = v.rel ? Math.max(0f, eS - N * v.step) : Math.min(1f, eS + N * v.step);
            for (String k : lvl.keySet()) {
                float[] g = gm.get(k);
                if (g == null || (g[0] < 1e-5f && g[1] < 1e-5f)) continue;
                Sample s = smp.get(k);
                if (s != null && s.l.length > 1) {
                    int[] ex = EX[v.mode];
                    double[] pos = v.pos.get(k);
                    if (pos == null) { pos = new double[ex.length]; v.pos.put(k, pos); }
                    for (int e = 0; e < ex.length; e++) {
                        double rate = Math.pow(2, (v.semi + ex[e]) / 12.0) * s.sr / SR;
                        pos[e] = mix(s, pos[e], rate, g[0], g[1], eS, eE);
                    }
                } else if (k.equals("sub")) {
                    subMix(v, g[0], g[1], eS, eE);
                } else if (k.equals("air")) {
                    airMix(v, g[0], g[1], eS, eE);
                }
            }
            v.env = eE;
            if (v.rel && eE <= 0f) voices.remove(vi--);
        }

        // filtro Brilho + Movimento
        double fc = 250 * Math.pow(40, bright / 100), fm = fc + fc * .6 * (move / 100) * Math.sin(lfoPh);
        lfoPh += 2 * Math.PI * .07 * N / SR; if (lfoPh > 6.2831853) lfoPh -= 6.2831853;
        if (fm < 60) fm = 60; if (fm > 16000) fm = 16000;
        lp.lowpass(fm, .6);
        if (eqDirty) { eL.lowshelf(200, eqL); eM.peaking(1000, .8, eqM); eH.highshelf(4000, eqH); eqDirty = false; }
        boolean useEq = Math.abs(eqL) > .01 || Math.abs(eqM) > .01 || Math.abs(eqH) > .01;
        float og = (float) (vol / 100 * 1.4);
        for (int i = 0; i < N; i++) {
            float l = lp.l(bl[i]), r = lp.r(br[i]);
            if (useEq) { l = eH.l(eM.l(eL.l(l))); r = eH.r(eM.r(eL.r(r))); }
            bl[i] = l * og; br[i] = r * og;
        }

        // metrônomo
        if (metRun) {
            while (metNext < frame + N) {
                int off = (int) Math.max(0, metNext - frame), sd = metIdx % metSub, beat = (metIdx / metSub) % metBeats;
                spawn(metType, sd == 0 && beat == 0 && metAcc, sd > 0, off);
                if (sd == 0 && listener != null) listener.beat(beat);
                metNext += (long) (SR * 60.0 / Math.max(20, Math.min(300, bpm)) / metSub);
                metIdx++;
            }
        }
        float mv = (float) (mvol / 100);
        for (int ci = 0; ci < clicks.size(); ci++) {
            Click ck = clicks.get(ci);
            if (ck.off >= N) { ck.off -= N; continue; }
            int start = ck.off; ck.off = 0; boolean done = false;
            for (int i = start; i < N; i++) {
                float x = clickSample(ck);
                if (ck.n < 0) { done = true; break; }
                bl[i] += x * mv; br[i] += x * mv;
            }
            if (done) clicks.remove(ci--);
        }
        frame += N;

        for (int i = 0; i < N; i++) { out[2 * i] = clip(bl[i]); out[2 * i + 1] = clip(br[i]); }
    }

    static float clip(float x) { if (x > 3f) x = 3f; else if (x < -3f) x = -3f; return x * (27f + x * x) / (27f + 9f * x * x); }

    private double mix(Sample s, double p, double rate, float g0, float g1, float e0, float e1) {
        final float[] L = s.l, R = s.r; final int n = L.length;
        for (int i = 0; i < N; i++) {
            float t = i * (1f / N), w = (g0 + (g1 - g0) * t) * (e0 + (e1 - e0) * t);
            int a = (int) p, b = a + 1; if (b >= n) b = 0;
            float f = (float) (p - a);
            bl[i] += (L[a] + (L[b] - L[a]) * f) * w;
            br[i] += (R[a] + (R[b] - R[a]) * f) * w;
            p += rate; if (p >= n) p -= n;
        }
        return p;
    }

    private void subMix(Voice v, float g0, float g1, float e0, float e1) {
        double inc = 2 * Math.PI * hz(48 + v.semi - 12) / SR;
        for (int i = 0; i < N; i++) {
            float t = i * (1f / N), w = (g0 + (g1 - g0) * t) * (e0 + (e1 - e0) * t);
            float x = (float) Math.sin(v.subPh) * w;
            bl[i] += x; br[i] += x;
            v.subPh += inc; if (v.subPh > 6.283185307) v.subPh -= 6.283185307;
        }
    }

    private void airMix(Voice v, float g0, float g1, float e0, float e1) {
        if (!v.airInit) { v.air.bandpass(Math.min(hz(48 + v.semi + 48), 16000), 3); v.airInit = true; }
        for (int i = 0; i < N; i++) {
            float t = i * (1f / N), w = (g0 + (g1 - g0) * t) * (e0 + (e1 - e0) * t);
            float x = v.air.l(rnd()) * w;
            bl[i] += x; br[i] += x;
        }
    }

    // ---------- cliques do metrônomo ----------
    private void spawn(int type, boolean acc, boolean soft, int off) {
        Click c = new Click();
        c.type = type; c.off = off;
        c.f = Math.pow(2, mtune / 12.0) * (acc ? 1.26 : 1.0);
        c.v = soft ? .35f : acc ? 1f : .7f;
        if (type == 5) { c.s = metSample; if (c.s == null) c.type = 0; }
        clicks.add(c);
    }

    static double env(double t, double d) { return t > d ? 0 : Math.exp(Math.log(1e-4) * t / d); }
    static double tri(double ph) { ph -= Math.floor(ph); return 4 * Math.abs(ph - .5) - 1; }

    private float clickSample(Click c) {
        double t = c.n / (double) SR; c.n++;
        float y = 0f;
        switch (c.type) {
            case 0:
                if (t > .03) { c.n = -1; return 0f; }
                y = (float) (Math.sin(2 * Math.PI * 1500 * c.f * t) * env(t, .03)); break;
            case 1: {
                if (t > .07) { c.n = -1; return 0f; }
                float nz = rnd();
                y = (float) (tri(900 * c.f * t) * env(t, .07)) + (nz - c.prev) * .25f * (float) env(t, .02);
                c.prev = nz; break; }
            case 2:
                if (t > .45) { c.n = -1; return 0f; }
                y = (float) (Math.sin(2 * Math.PI * 880 * c.f * t) * .8 * env(t, .45) + Math.sin(2 * Math.PI * 2112 * c.f * t) * .3 * env(t, .2)); break;
            case 3:
                if (t > .06) { c.n = -1; return 0f; }
                y = (float) ((Math.sin(2 * Math.PI * 1000 * c.f * t) >= 0 ? 1 : -1) * .4 * env(t, .06)); break;
            case 4: {
                if (t > .06) { c.n = -1; return 0f; }
                float nz = rnd();
                y = (nz - c.prev) * .45f * (float) env(t, .06);
                c.prev = nz; break; }
            default: {
                Sample s = c.s; int n = s.l.length;
                if (c.sp >= n - 1 || t > 2.0) { c.n = -1; return 0f; }
                int a = (int) c.sp, b = a + 1; float f = (float) (c.sp - a);
                y = ((s.l[a] + (s.l[b] - s.l[a]) * f) + (s.r[a] + (s.r[b] - s.r[a]) * f)) * .5f;
                c.sp += c.f * s.sr / SR; }
        }
        return y * c.v;
    }
}
