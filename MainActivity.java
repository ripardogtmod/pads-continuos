package com.ripardo.pads;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Display;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.webkit.WebViewAssetLoader;
import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends Activity {
    static final int REQ = 8;
    static final String[] BUILTIN = {"warm", "strings", "choir", "organ", "shimmer", "glass"};
    WebView w;
    PadEngine engine = new PadEngine();
    ExecutorService pool = Executors.newSingleThreadExecutor();
    String pendKind = "", pendKey = "";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); // tela não apaga durante o culto
        try { // usa a maior taxa de atualização da tela (60, 90, 120 Hz)
            Display d = getWindowManager().getDefaultDisplay();
            Display.Mode cur = d.getMode(), best = cur;
            for (Display.Mode m : d.getSupportedModes())
                if (m.getPhysicalWidth() == cur.getPhysicalWidth() && m.getPhysicalHeight() == cur.getPhysicalHeight() && m.getRefreshRate() > best.getRefreshRate()) best = m;
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.preferredDisplayModeId = best.getModeId();
            getWindow().setAttributes(lp);
        } catch (Exception e) { }

        engine.listener = new PadEngine.Listener() {
            public void beat(final int n) {
                if (w != null) w.postDelayed(new Runnable() { public void run() { w.evaluateJavascript("flash(" + n + ")", null); } }, 150);
            }
        };
        engine.start();
        pool.execute(new Runnable() { public void run() { loadSounds(); } });

        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this)).build();
        w = new WebView(this);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true); s.setDomStorageEnabled(true);
        w.addJavascriptInterface(new Bridge(), "Native");
        w.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) { return loader.shouldInterceptRequest(r.getUrl()); }
        });
        w.setBackgroundColor(0xFF0D0F18);
        w.loadUrl("https://appassets.androidplatform.net/assets/index.html");
        setContentView(w);
    }

    @Override protected void onDestroy() { super.onDestroy(); engine.stopEngine(); pool.shutdown(); }

    File padDir() { File d = new File(getFilesDir(), "pads"); d.mkdirs(); return d; }

    void js(final String code) { runOnUiThread(new Runnable() { public void run() { if (w != null) w.evaluateJavascript(code, null); } }); }

    /** Carrega os 6 sons do app, depois os pads e o clique do metrônomo que você salvou. */
    void loadSounds() {
        for (String k : BUILTIN) {
            try { engine.setSample(k, AudioImport.wav(getAssets().open("pads/" + k + ".wav"))); } catch (Exception e) { }
        }
        File[] fs = padDir().listFiles();
        if (fs != null) for (File f : fs) {
            String n = f.getName();
            if (!n.endsWith(".raw")) continue;
            try { engine.setSample(n.substring(0, n.length() - 4), AudioImport.load(f, true).s); } catch (Exception e) { }
        }
        try { File m = new File(getFilesDir(), "metro.raw"); if (m.exists()) engine.setMetSample(AudioImport.load(m, true).s); } catch (Exception e) { }
    }

    void chooser(String kind, String key) {
        pendKind = kind; pendKey = key;
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "video/webm", "video/mp4", "application/ogg", "application/octet-stream"});
        try { startActivityForResult(Intent.createChooser(i, "Escolher áudio"), REQ); }
        catch (Exception e) { js("nativeMsg(" + JSONObject.quote("Não foi possível abrir o gerenciador de arquivos.") + ")"); }
    }

    @Override protected void onActivityResult(int rq, int rs, Intent d) {
        if (rq == REQ) {
            Uri u = (rs == RESULT_OK && d != null) ? d.getData() : null;
            if (u != null) importFile(u, pendKind, pendKey);
        } else super.onActivityResult(rq, rs, d);
    }

    String nameOf(Uri u) {
        String n = null;
        try (android.database.Cursor c = getContentResolver().query(u, null, null, null, null)) {
            if (c != null && c.moveToFirst()) { int i = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME); if (i >= 0) n = c.getString(i); }
        } catch (Exception e) { }
        if (n == null) n = "pad";
        n = n.replaceAll("\\.[^.]*$", "").replaceAll("[^\\p{L}\\p{N} _-]", "").trim();
        if (n.length() > 12) n = n.substring(0, 12);
        return n.isEmpty() ? "Meu pad" : n;
    }

    void importFile(final Uri u, final String kind, final String keyIn) {
        js("nativeMsg(" + JSONObject.quote("Lendo o arquivo e criando o loop…") + ")");
        pool.execute(new Runnable() { public void run() {
            try {
                String name = nameOf(u);
                if (kind.equals("metro")) {
                    PadEngine.Sample s = AudioImport.clip(MainActivity.this, u);
                    AudioImport.save(new File(getFilesDir(), "metro.raw"), name, false, s);
                    engine.setMetSample(s);
                    js("nativeMetro(" + JSONObject.quote(name) + ")");
                } else {
                    PadEngine.Sample s = AudioImport.loop(MainActivity.this, u);
                    boolean custom = keyIn.isEmpty();
                    String key = custom ? "u" + System.currentTimeMillis() : keyIn;
                    AudioImport.save(new File(padDir(), key + ".raw"), custom ? name : key, custom, s);
                    engine.setSample(key, s);
                    js("nativePad(" + JSONObject.quote(key) + "," + JSONObject.quote(name) + "," + custom + ");nativeMsg("
                        + JSONObject.quote("Pronto: \"" + name + "\" foi transposto para os 12 tons e salvo no aparelho.") + ")");
                }
            } catch (Throwable e) {
                js("nativeMsg(" + JSONObject.quote("Não consegui ler esse arquivo. Tente WAV ou MP3.") + ")");
            }
        } });
    }

    /** Funções que a interface (HTML) chama. */
    class Bridge {
        @JavascriptInterface public void set(String k, double v) { engine.setParam(k, v); }
        @JavascriptInterface public void play(int k, int oct, int mode) { engine.play(k, oct, mode); }
        @JavascriptInterface public void stop() { engine.stopAll(); }
        @JavascriptInterface public void metCfg(int beats, int sub, int type, int acc) { engine.metCfg(beats, sub, type, acc != 0); }
        @JavascriptInterface public void metStart() { engine.metStart(); }
        @JavascriptInterface public void metStop() { engine.metStop(); }
        @JavascriptInterface public void metTest() { engine.metTest(); }
        @JavascriptInterface public void pickPad(final String key) { runOnUiThread(new Runnable() { public void run() { chooser("pad", key); } }); }
        @JavascriptInterface public void pickMetro() { runOnUiThread(new Runnable() { public void run() { chooser("metro", ""); } }); }
        @JavascriptInterface public boolean hasMetro() { return new File(getFilesDir(), "metro.raw").exists(); }
        @JavascriptInterface public String listPads() {
            JSONArray a = new JSONArray();
            File[] fs = padDir().listFiles();
            if (fs != null) for (File f : fs) {
                String n = f.getName();
                if (!n.endsWith(".raw")) continue;
                try {
                    AudioImport.Meta m = AudioImport.load(f, false);
                    JSONObject o = new JSONObject();
                    o.put("key", n.substring(0, n.length() - 4)); o.put("name", m.name); o.put("custom", m.custom);
                    a.put(o);
                } catch (Exception e) { }
            }
            return a.toString();
        }
        @JavascriptInterface public void removePad(final String key) {
            new File(padDir(), key + ".raw").delete();
            engine.dropLayer(key);
        }
        @JavascriptInterface public void resetPad(final String key) {
            new File(padDir(), key + ".raw").delete();
            pool.execute(new Runnable() { public void run() {
                try { engine.setSample(key, AudioImport.wav(getAssets().open("pads/" + key + ".wav"))); }
                catch (Exception e) { engine.setSample(key, null); }
            } });
        }
    }
}
