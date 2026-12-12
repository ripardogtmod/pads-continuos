package com.ripardo.pads;
import android.app.Activity;import android.content.Intent;import android.net.Uri;import android.os.Bundle;
import android.view.Display;import android.view.WindowManager;import android.webkit.*;
import androidx.webkit.WebViewAssetLoader;
public class MainActivity extends Activity{
 WebView w;ValueCallback<Uri[]> cb;static final int REQ=7;
 @Override protected void onCreate(Bundle b){super.onCreate(b);
  getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); // tela não apaga durante o culto
  try{ // usa a maior taxa de atualização da tela (60, 90, 120 Hz)
   Display d=getWindowManager().getDefaultDisplay();Display.Mode cur=d.getMode(),best=cur;
   for(Display.Mode m:d.getSupportedModes())if(m.getPhysicalWidth()==cur.getPhysicalWidth()&&m.getPhysicalHeight()==cur.getPhysicalHeight()&&m.getRefreshRate()>best.getRefreshRate())best=m;
   WindowManager.LayoutParams lp=getWindow().getAttributes();lp.preferredDisplayModeId=best.getModeId();getWindow().setAttributes(lp);
  }catch(Exception e){}
  final WebViewAssetLoader loader=new WebViewAssetLoader.Builder().addPathHandler("/assets/",new WebViewAssetLoader.AssetsPathHandler(this)).build();
  w=new WebView(this);WebSettings s=w.getSettings();
  s.setJavaScriptEnabled(true);s.setDomStorageEnabled(true);s.setMediaPlaybackRequiresUserGesture(false);
  w.setWebViewClient(new WebViewClient(){@Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest r){return loader.shouldInterceptRequest(r.getUrl());}});
  // seletor de arquivos: abre o gerenciador de arquivos do Android
  w.setWebChromeClient(new WebChromeClient(){@Override public boolean onShowFileChooser(WebView v,ValueCallback<Uri[]> c,FileChooserParams p){
   if(cb!=null)cb.onReceiveValue(null);cb=c;
   Intent i=new Intent(Intent.ACTION_GET_CONTENT);i.addCategory(Intent.CATEGORY_OPENABLE);i.setType("*/*");
   i.putExtra(Intent.EXTRA_MIME_TYPES,new String[]{"audio/*","video/webm","video/mp4","application/ogg","application/octet-stream"});
   try{startActivityForResult(Intent.createChooser(i,"Escolher áudio"),REQ);}catch(Exception e){cb=null;c.onReceiveValue(null);return false;}
   return true;}});
  w.setBackgroundColor(0xFF0D0F18);
  w.loadUrl("https://appassets.androidplatform.net/assets/index.html");setContentView(w);}
 @Override protected void onActivityResult(int rq,int rs,Intent d){
  if(rq==REQ&&cb!=null){Uri[] r=null;if(rs==RESULT_OK&&d!=null)r=WebChromeClient.FileChooserParams.parseResult(rs,d);cb.onReceiveValue(r);cb=null;}
  else super.onActivityResult(rq,rs,d);}
}
