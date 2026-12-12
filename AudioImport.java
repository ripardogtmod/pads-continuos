package com.ripardo.pads;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.ArrayList;

/** Lê arquivos de áudio (MP3, WAV, OGG, M4A, WEBM...), cria o loop contínuo e salva no aparelho. */
public class AudioImport {

    /** Decodifica até maxSec segundos do arquivo para PCM 16 bits estéreo. */
    static void decode(Context ctx, Uri uri, int maxSec, short[][] out, int[] srOut) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec cd = null;
        try {
            ex.setDataSource(ctx, uri, null);
            int ti = -1; MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String m = f.getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("audio/")) { ti = i; fmt = f; break; }
            }
            if (ti < 0) throw new Exception("sem audio");
            ex.selectTrack(ti);
            cd = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
            cd.configure(fmt, null, null, 0);
            cd.start();
            int ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT), sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            ArrayList<short[]> chunks = new ArrayList<short[]>();
            long total = 0; boolean inDone = false, outDone = false; int idle = 0;
            MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
            while (!outDone && idle < 3000) {
                if (!inDone) {
                    int ii = cd.dequeueInputBuffer(10000);
                    if (ii >= 0) {
                        ByteBuffer ib = cd.getInputBuffer(ii);
                        int n = ex.readSampleData(ib, 0);
                        if (n < 0) { cd.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true; }
                        else { cd.queueInputBuffer(ii, 0, n, ex.getSampleTime(), 0); ex.advance(); }
                    }
                }
                int oi = cd.dequeueOutputBuffer(bi, 10000);
                if (oi >= 0) {
                    idle = 0;
                    ByteBuffer ob = cd.getOutputBuffer(oi);
                    ob.position(bi.offset); ob.limit(bi.offset + bi.size);
                    ShortBuffer sb = ob.order(ByteOrder.nativeOrder()).asShortBuffer();
                    short[] a = new short[sb.remaining()];
                    sb.get(a);
                    chunks.add(a); total += a.length;
                    cd.releaseOutputBuffer(oi, false);
                    if ((bi.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outDone = true;
                    if (total / ch > (long) sr * maxSec) outDone = true;
                } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = cd.getOutputFormat();
                    ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT); sr = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                } else idle++;
            }
            int frames = (int) (total / ch);
            if (frames < sr / 2) throw new Exception("curto");
            short[] L = new short[frames], R = new short[frames];
            int idx = 0;
            outer:
            for (short[] a : chunks) {
                for (int i = 0; i + ch <= a.length; i += ch) {
                    if (idx >= frames) break outer;
                    L[idx] = a[i]; R[idx] = ch > 1 ? a[i + 1] : a[i]; idx++;
                }
            }
            out[0] = L; out[1] = R; srOut[0] = sr;
        } finally {
            if (cd != null) { try { cd.stop(); } catch (Exception e) { } cd.release(); }
            ex.release();
        }
    }

    /** Pad: acha o trecho mais estável, emenda com crossfade e normaliza (igual à versão web). */
    static PadEngine.Sample loop(Context ctx, Uri uri) throws Exception {
        short[][] pcm = new short[2][]; int[] sr = new int[1];
        decode(ctx, uri, 240, pcm, sr);
        return makeLoop(pcm[0], pcm[1], sr[0]);
    }

    /** Metrônomo: pega só o começo do arquivo (até 2 s), sem loop. */
    static PadEngine.Sample clip(Context ctx, Uri uri) throws Exception {
        short[][] pcm = new short[2][]; int[] sr = new int[1];
        decode(ctx, uri, 3, pcm, sr);
        int n = Math.min(pcm[0].length, 2 * sr[0]);
        float[] l = new float[n], r = new float[n];
        for (int i = 0; i < n; i++) { l[i] = pcm[0][i] / 32768f; r[i] = pcm[1][i] / 32768f; }
        return new PadEngine.Sample(l, r, sr[0]);
    }

    static PadEngine.Sample makeLoop(short[] A, short[] B, int sr) {
        int len = A.length, W = sr / 2, X = Math.min(3 * sr, len / 4), N = Math.min(12 * sr, len - X);
        int nw = len / W;
        double[] db = new double[nw];
        for (int i = 0; i < nw; i++) {
            double s = 0; int n = 0;
            for (int j = i * W; j < i * W + W; j += 8) { double m = (A[j] + B[j]) * .5 / 32768.0; s += m * m; n++; }
            db[i] = 20 * Math.log10(Math.sqrt(s / n) + 1e-9);
        }
        int need = (int) Math.ceil((N + X) / (double) W), best = 0; double bs = 1e9;
        for (int s = 0; s + need <= nw; s++) {
            double mx = -1e9, mn = 1e9;
            for (int i = s; i < s + need; i++) { mx = Math.max(mx, db[i]); mn = Math.min(mn, db[i]); }
            double q = mn < -40 ? 99 : mx - mn;
            if (q < bs) { bs = q; best = s; }
        }
        int st = Math.max(0, Math.min(best * W, len - N - X));
        float[] l = new float[N], r = new float[N];
        for (int i = 0; i < N - X; i++) { l[i] = A[st + X + i] / 32768f; r[i] = B[st + X + i] / 32768f; }
        for (int j = 0; j < X; j++) {
            double t = (double) j / X * Math.PI / 2, co = Math.cos(t), si = Math.sin(t);
            l[N - X + j] = (float) (A[st + N + j] / 32768.0 * co + A[st + j] / 32768.0 * si);
            r[N - X + j] = (float) (B[st + N + j] / 32768.0 * co + B[st + j] / 32768.0 * si);
        }
        double e = 0;
        for (int i = 0; i < N; i += 4) e += l[i] * l[i] + r[i] * r[i];
        float g = (float) (0.1 / Math.sqrt(e / (N / 4.0 * 2) + 1e-12));
        for (int i = 0; i < N; i++) { l[i] *= g; r[i] *= g; }
        return new PadEngine.Sample(l, r, sr);
    }

    // ---------- guardar no aparelho ----------
    static class Meta { String name; boolean custom; PadEngine.Sample s; }

    static void save(File f, String name, boolean custom, PadEngine.Sample s) throws IOException {
        DataOutputStream o = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(f)));
        o.writeUTF(name); o.writeBoolean(custom); o.writeInt(s.sr); o.writeInt(s.l.length);
        ByteBuffer bb = ByteBuffer.allocate(s.l.length * 4);
        bb.asFloatBuffer().put(s.l); o.write(bb.array());
        bb.asFloatBuffer().put(s.r); o.write(bb.array());
        o.close();
    }

    static Meta load(File f, boolean full) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f)));
        try {
            Meta m = new Meta();
            m.name = in.readUTF(); m.custom = in.readBoolean();
            int sr = in.readInt(), n = in.readInt();
            if (full) m.s = new PadEngine.Sample(readF(in, n), readF(in, n), sr);
            return m;
        } finally { in.close(); }
    }

    static float[] readF(DataInputStream in, int n) throws IOException {
        byte[] b = new byte[n * 4]; in.readFully(b);
        float[] a = new float[n]; ByteBuffer.wrap(b).asFloatBuffer().get(a);
        return a;
    }

    /** Lê os loops WAV (16 bits) que vêm dentro do app. */
    static PadEngine.Sample wav(InputStream is) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[65536]; int k;
        while ((k = is.read(buf)) > 0) bo.write(buf, 0, k);
        is.close();
        byte[] d = bo.toByteArray();
        ByteBuffer bb = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN);
        int p = 12, ch = 2, sr = 32000, bits = 16, dp = -1, dl = 0;
        while (p + 8 <= d.length) {
            int id = bb.getInt(p), sz = bb.getInt(p + 4);
            if (id == 0x20746d66) { ch = bb.getShort(p + 10); sr = bb.getInt(p + 12); bits = bb.getShort(p + 22); }
            else if (id == 0x61746164) { dp = p + 8; dl = Math.min(sz, d.length - dp); break; }
            p += 8 + sz + (sz & 1);
        }
        if (dp < 0 || bits != 16) throw new IOException("wav invalido");
        int frames = dl / (2 * ch);
        float[] l = new float[frames], r = new float[frames];
        for (int i = 0; i < frames; i++) {
            l[i] = bb.getShort(dp + i * 2 * ch) / 32768f;
            r[i] = ch > 1 ? bb.getShort(dp + i * 2 * ch + 2) / 32768f : l[i];
        }
        return new PadEngine.Sample(l, r, sr);
    }
}
