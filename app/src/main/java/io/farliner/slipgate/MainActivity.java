package io.farliner.slipgate;
import android.app.*;
import android.content.*;
import android.net.VpnService;
import android.os.*;
import android.webkit.*;
import android.graphics.Color;
import org.json.*;

public final class MainActivity extends Activity {
    WebView web;
    @Override public void onCreate(Bundle b){
        super.onCreate(b);getWindow().setStatusBarColor(Color.BLACK);getWindow().setNavigationBarColor(Color.BLACK);
        web=new WebView(this);web.setBackgroundColor(Color.BLACK);
        WebSettings s=web.getSettings();s.setJavaScriptEnabled(true);s.setDomStorageEnabled(true);s.setAllowFileAccess(false);s.setAllowContentAccess(false);s.setBlockNetworkLoads(true);s.setAllowFileAccessFromFileURLs(false);s.setAllowUniversalAccessFromFileURLs(false);
        web.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView w,WebResourceRequest r){return true;}
            @Override public boolean shouldOverrideUrlLoading(WebView w,String u){return true;}
        });
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Bridge(),"SlipgateAndroid");setContentView(web);
        TpwsTester.report=getSharedPreferences("settings",0).getString("tpwsReport","{}");web.loadUrl("file:///android_asset/index.html");
    }
    class Bridge {
        @JavascriptInterface public String catalog(){try{return Tpws.catalog(MainActivity.this);}catch(Exception e){return "[]";}}
        @JavascriptInterface public String status(){
            JSONObject o=new JSONObject();try{o.put("state",NativeVpn.status).put("running",NativeVpn.active).put("starting",NativeVpn.busy&&!NativeVpn.active).put("busy",NativeVpn.busy).put("profile",NativeVpn.currentProfile).put("full",NativeVpn.fullMode).put("drops",NativeVpn.packetDrops.get()).put("startedAt",NativeVpn.startedAt).put("testing",TpwsTester.running).put("testProgress",TpwsTester.progress).put("report",new JSONObject(TpwsTester.report)).put("tx",NativeVpn.tx.get()).put("rx",NativeVpn.rx.get()).put("socks",NativeVpn.socksConnections.get()).put("dnsHits",NativeVpn.dnsHits.get()).put("quic",NativeVpn.quicDropped.get()).put("log",NativeVpn.log+"\n"+Tpws.lastLog);}catch(Exception ignored){}return o.toString();
        }
        @JavascriptInterface public String settings(){
            var p=getSharedPreferences("settings",0);JSONObject o=new JSONObject();
            try{o.put("dns",p.getString("dns","1.1.1.1")).put("rules",p.getString("rules","")).put("profile",p.getString("portProfile","split1")).put("onlyListed",p.getBoolean("onlyListed",false)).put("blockQuic",p.getBoolean("blockQuic",false)).put("extra",p.getString("extra","tiktok.com\ntiktokcdn.com\nchatgpt.com\nopenai.com")).put("excludes",p.getString("excludes",""));}catch(Exception ignored){}return o.toString();
        }
        @JavascriptInterface public String save(String json){
            try{
                JSONObject o=new JSONObject(json);String dns=o.getString("dns"),rules=o.getString("rules"),profile=o.getString("profile"),extra=o.getString("extra"),excludes=o.getString("excludes");
                Wire.address(dns);new Policy(rules);
                for(String group:new String[]{extra,excludes})for(String x:group.split("\\r?\\n"))if(!x.trim().isEmpty()&&!x.trim().startsWith("#"))Policy.domain(x.trim());
                JSONArray cat=new JSONArray(Tpws.catalog(MainActivity.this));boolean valid=false;for(int i=0;i<cat.length();i++)if(cat.getJSONObject(i).getString("id").equals(profile))valid=true;if(!valid)throw new IllegalArgumentException("Профиль");
                getSharedPreferences("settings",0).edit().putString("dns",dns).putString("rules",rules).putString("portProfile",profile).putString("extra",extra).putString("excludes",excludes).putBoolean("onlyListed",o.getBoolean("onlyListed")).putBoolean("blockQuic",o.getBoolean("blockQuic")).apply();return "";
            }catch(Exception e){return e.getMessage()==null?"Ошибка настроек":e.getMessage();}
        }
        @JavascriptInterface public void start(boolean full){
            if(TpwsTester.running||NativeVpn.busy)return;
            runOnUiThread(()->{getSharedPreferences("settings",0).edit().putBoolean("full",full).apply();Intent i=VpnService.prepare(MainActivity.this);if(i==null)launch();else startActivityForResult(i,42);});
        }
        @JavascriptInterface public void stop(){runOnUiThread(()->{if(NativeVpn.busy)startService(new Intent(MainActivity.this,NativeVpn.class).setAction(NativeVpn.STOP));});}
        @JavascriptInterface public void test(){runOnUiThread(()->{
            if(NativeVpn.busy){new AlertDialog.Builder(MainActivity.this).setMessage("Сначала отключите локальный VPN. Тест сравнивает прямое соединение и оригинальный tpws через SOCKS5.").setPositiveButton("OK",null).show();return;}
            TpwsTester.begin(MainActivity.this);
        });}
        @JavascriptInterface public void cancel(){TpwsTester.cancel();}
    }
    void launch(){if(!TpwsTester.running&&!NativeVpn.busy)startForegroundService(new Intent(this,NativeVpn.class));}
    @Override protected void onActivityResult(int r,int c,Intent d){super.onActivityResult(r,c,d);if(r==42&&c==RESULT_OK)launch();}
    @Override protected void onDestroy(){web.removeJavascriptInterface("SlipgateAndroid");web.destroy();super.onDestroy();}
}
