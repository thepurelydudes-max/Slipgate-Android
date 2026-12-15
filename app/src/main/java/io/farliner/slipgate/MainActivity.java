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
    final java.util.concurrent.ExecutorService worker=java.util.concurrent.Executors.newSingleThreadExecutor();
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        getWindow().setStatusBarColor(Color.BLACK);getWindow().setNavigationBarColor(Color.BLACK);
        web=new WebView(this);web.setBackgroundColor(Color.BLACK);
        WebSettings s=web.getSettings();s.setJavaScriptEnabled(true);s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);s.setAllowContentAccess(false);s.setBlockNetworkLoads(true);
        s.setAllowFileAccessFromFileURLs(false);s.setAllowUniversalAccessFromFileURLs(false);
        web.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView w,WebResourceRequest r){return true;}
            @Override public boolean shouldOverrideUrlLoading(WebView w,String u){return true;}
        });
        web.addJavascriptInterface(new Bridge(),"SlipgateAndroid");setContentView(web);
        PortTester.report=getSharedPreferences("settings",0).getString("portReport","{}");
        web.loadUrl("file:///android_asset/index.html");
    }
    void dialog(String title,String message,Runnable confirmed){
        runOnUiThread(()->new AlertDialog.Builder(this).setTitle(title).setMessage(message).setNegativeButton("Отмена",null).setPositiveButton("Продолжить",(d,w)->confirmed.run()).show());
    }
    class Bridge {
        @JavascriptInterface public String catalog(){try{return PortCore.catalog(MainActivity.this);}catch(Exception e){return "[]";}}
        @JavascriptInterface public String status(){
            JSONObject o=PortCore.status();try{o.put("dns",NativeVpn.status).put("dnsHits",NativeVpn.dnsHits.get()).put("testing",PortTester.running).put("testProgress",PortTester.progress).put("report",new JSONObject(PortTester.report));}catch(Exception ignored){}return o.toString();
        }
        @JavascriptInterface public String settings(){
            var p=getSharedPreferences("settings",0);JSONObject o=new JSONObject();
            try{o.put("dns",p.getString("dns","1.1.1.1")).put("rules",p.getString("rules","")).put("profile",p.getString("portProfile","0"));}catch(Exception ignored){}return o.toString();
        }
        @JavascriptInterface public String save(String dns,String rules,String profile){
            try{
                Wire.address(dns);new Policy(rules);
                if(!profile.matches("[0-9]+"))throw new IllegalArgumentException("Профиль");
                getSharedPreferences("settings",0).edit().putString("dns",dns).putString("rules",rules).putString("portProfile",profile).putBoolean("full",false).apply();
                return "";
            }catch(Exception e){return e.getMessage();}
        }
        @JavascriptInterface public void rootStart(String profile){
            if(!profile.matches("[0-9]+")||PortTester.running)return;
            dialog("Zapret: ROOT","Оригинальный пакетный движок требует ROOT и поддержки NFQUEUE. Он временно добавит собственные правила IPv4 firewall. На неподдерживаемом устройстве запуск завершится ошибкой.",()->worker.execute(()->PortCore.start(MainActivity.this,profile)));
        }
        @JavascriptInterface public void rootStop(){if(!PortTester.running)worker.execute(PortCore::stop);}
        @JavascriptInterface public void test(){
            dialog("Подбор стратегий","Потребуется ROOT. Сначала остановите другие VPN. Приложение сравнит базовую доступность с каждым совместимым оригинальным профилем. Проверка сайтов не равна проверке видео или входа.",()->PortTester.begin(MainActivity.this));
        }
        @JavascriptInterface public void cancel(){PortTester.cancelled=true;}
        @JavascriptInterface public void dnsStart(){
            runOnUiThread(()->{getSharedPreferences("settings",0).edit().putBoolean("full",false).apply();Intent i=VpnService.prepare(MainActivity.this);if(i==null)launch();else startActivityForResult(i,42);});
        }
        @JavascriptInterface public void dnsStop(){runOnUiThread(()->stopService(new Intent(MainActivity.this,NativeVpn.class)));}
    }
    void launch(){startForegroundService(new Intent(this,NativeVpn.class));}
    @Override protected void onActivityResult(int r,int c,Intent d){super.onActivityResult(r,c,d);if(r==42&&c==RESULT_OK)launch();}
    @Override protected void onDestroy(){web.removeJavascriptInterface("SlipgateAndroid");web.destroy();worker.shutdown();super.onDestroy();}
}
