package com.ripardo.pads;
import android.app.Activity;import android.os.Bundle;import android.view.WindowManager;import android.webkit.*;
import androidx.webkit.WebViewAssetLoader;
public class MainActivity extends Activity{
 WebView w;
 @Override protected void onCreate(Bundle b){super.onCreate(b);
  getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); // tela não apaga durante o culto
  final WebViewAssetLoader loader=new WebViewAssetLoader.Builder().addPathHandler("/assets/",new WebViewAssetLoader.AssetsPathHandler(this)).build();
  w=new WebView(this);WebSettings s=w.getSettings();
  s.setJavaScriptEnabled(true);s.setDomStorageEnabled(true);s.setMediaPlaybackRequiresUserGesture(false);
  w.setWebViewClient(new WebViewClient(){@Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest r){return loader.shouldInterceptRequest(r.getUrl());}});
  w.setBackgroundColor(0xFF0D0F18);
  w.loadUrl("https://appassets.androidplatform.net/assets/index.html");setContentView(w);}
 @Override protected void onPause(){super.onPause();}
}
