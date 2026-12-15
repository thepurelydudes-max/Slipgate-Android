package io.farliner.slipgate;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.*;
import android.net.VpnService;
import android.os.*;
import android.graphics.Color;
import android.view.*;
import android.widget.*;
import java.net.HttpURLConnection;
import java.net.URL;

public final class MainActivity extends Activity {
    EditText dns,rules;Switch full;TextView status,diag;Button start,stop,save,test;
    final Handler handler=new Handler(Looper.getMainLooper());
    final Runnable tick=new Runnable(){public void run(){status.setText(NativeVpn.status+"\nTX "+NativeVpn.tx.get()+" Б · RX "+NativeVpn.rx.get()+" Б\nTLS records: "+NativeVpn.fragments.get()+" · Hosts: "+NativeVpn.dnsHits.get());handler.postDelayed(this,1000);}};
    int dp(int n){return Math.round(getResources().getDisplayMetrics().density*n);}
    TextView label(String t,int size){TextView v=new TextView(this);v.setText(t);v.setTextSize(size);v.setTextColor(Color.WHITE);v.setPadding(0,dp(8),0,dp(4));return v;}
    Button button(String t,LinearLayout l){Button b=new Button(this);b.setText(t);b.setAllCaps(false);l.addView(b);return b;}
    EditText edit(String text,LinearLayout l,boolean multi){EditText e=new EditText(this);e.setText(text);e.setTextColor(Color.WHITE);e.setTextSize(15);e.setSingleLine(!multi);if(multi){e.setMinLines(7);e.setGravity(Gravity.TOP);}l.addView(e,new LinearLayout.LayoutParams(-1,-2));return e;}
    @Override public void onCreate(Bundle b){
        super.onCreate(b);var p=getSharedPreferences("settings",0);
        ScrollView scroll=new ScrollView(this);LinearLayout l=new LinearLayout(this);l.setOrientation(1);l.setPadding(dp(20),dp(16),dp(20),dp(24));l.setBackgroundColor(Color.rgb(20,24,32));scroll.addView(l);setContentView(scroll);
        l.addView(label("SLIPGATE  /  NATIVE",26));l.addView(label("1.0.0 alpha · собственный движок",14));
        status=label("Остановлено",18);l.addView(status);
        start=button("Запустить",l);stop=button("Остановить",l);
        l.addView(label("Режим обработки",20));
        full=new Switch(this);full.setText("TCP/UDP IPv4 + TLS (эксперимент)");full.setTextColor(Color.WHITE);full.setChecked(p.getBoolean("full",false));l.addView(full);
        l.addView(label("Выключено: только DNS. IPv6 идёт вне туннеля. Для реальной геоблокировки нужен доверенный посредник.",14));
        l.addView(label("DNS IPv4",18));dns=edit(p.getString("dns","1.1.1.1"),l,false);
        l.addView(label("Политики доменов",18));l.addView(label("split домен — TLS; direct домен — исключение; host домен IPv4 — DNS. Строки с # — комментарии.",14));
        rules=edit(p.getString("rules",Policy.DEFAULT),l,true);
        save=button("Сохранить настройки (перезапустить VPN)",l);
        test=button("Проверить HTTPS-доступность",l);diag=label("Проверка не подтверждает воспроизведение видео или вход в аккаунт.",14);l.addView(diag);
        save.setOnClickListener(v->{if(store())Toast.makeText(this,"Сохранено. Перезапустите VPN.",Toast.LENGTH_SHORT).show();});
        start.setOnClickListener(v->{if(!store())return;Intent i=VpnService.prepare(this);if(i==null)launch();else startActivityForResult(i,42);});
        stop.setOnClickListener(v->stopService(new Intent(this,NativeVpn.class)));
        test.setOnClickListener(v->check());
    }
    boolean store(){try{Wire.address(dns.getText().toString());new Policy(rules.getText().toString());getSharedPreferences("settings",0).edit().putString("dns",dns.getText().toString().trim()).putString("rules",rules.getText().toString()).putBoolean("full",full.isChecked()).apply();return true;}catch(Exception e){new AlertDialog.Builder(this).setTitle("Ошибка настроек").setMessage(e.getMessage()).setPositiveButton("OK",null).show();return false;}}
    void launch(){startForegroundService(new Intent(this,NativeVpn.class));}
    @Override protected void onActivityResult(int r,int c,Intent d){super.onActivityResult(r,c,d);if(r==42&&c==RESULT_OK)launch();}
    @Override protected void onResume(){super.onResume();handler.post(tick);}
    @Override protected void onPause(){handler.removeCallbacks(tick);super.onPause();}
    void check(){test.setEnabled(false);diag.setText("Проверка…");new Thread(()->{
        StringBuilder report=new StringBuilder();
        for(String host:new String[]{"www.youtube.com","discord.com","www.tiktok.com","chatgpt.com","telegram.org"}){
            HttpURLConnection c=null;long start=System.currentTimeMillis();
            try{c=(HttpURLConnection)new URL("https://"+host+"/").openConnection();c.setInstanceFollowRedirects(false);c.setConnectTimeout(5000);c.setReadTimeout(5000);int code=c.getResponseCode();report.append(host).append(": HTTP ").append(code).append(" / ").append(System.currentTimeMillis()-start).append(" мс\n");}catch(Exception e){report.append(host).append(": ").append(e.getClass().getSimpleName()).append("\n");}finally{if(c!=null)c.disconnect();}
        }
        runOnUiThread(()->{diag.setText(report.toString());test.setEnabled(true);});
    },"diagnostics").start();}
}
