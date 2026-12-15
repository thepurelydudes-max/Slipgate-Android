package io.farliner.slipgate;

// Algorithm adapted from Slipgate src/main/core/zapret-tester.ts, GPL-3.0.
// Android version adds a direct baseline and requires actual content bytes.
import android.content.Context;
import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import org.json.*;

final class PortTester {
    static volatile boolean running=false, cancelled=false;
    static volatile String progress="Тест ещё не запускался";
    static volatile String report="{}";
    static final String[] TARGETS={
        "https://discord.com","https://gateway.discord.gg","https://cdn.discordapp.com",
        "https://updates.discord.com","https://www.youtube.com","https://youtu.be",
        "https://i.ytimg.com","https://www.google.com","https://www.gstatic.com",
        "https://www.cloudflare.com","https://www.tiktok.com","https://chatgpt.com","https://telegram.org"};
    static JSONObject probe(String url){
        JSONObject r=new JSONObject();HttpURLConnection c=null;long start=System.nanoTime();
        try{
            c=(HttpURLConnection)new URL(url).openConnection(Proxy.NO_PROXY);
            c.setConnectTimeout(5000);c.setReadTimeout(5000);c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Connection","close");c.setRequestProperty("Range","bytes=0-2047");
            int code=c.getResponseCode(),n=0;
            if(code>=200&&code<300){try(InputStream in=c.getInputStream()){byte[] b=new byte[2048];n=Math.max(0,in.read(b));}}
            r.put("url",url).put("http",code).put("bytes",n).put("ok",code>=200&&code<300&&n>0);
        }catch(Exception e){try{r.put("url",url).put("ok",false).put("error",e.getClass().getSimpleName());}catch(JSONException ignored){}}
        finally{if(c!=null)c.disconnect();}
        try{r.put("ms",(System.nanoTime()-start)/1000000);}catch(JSONException ignored){}return r;
    }
    static JSONArray all()throws Exception{
        ExecutorService ex=Executors.newFixedThreadPool(5);
        try{
            java.util.ArrayList<Future<JSONObject>> fs=new java.util.ArrayList<>();
            for(String u:TARGETS)fs.add(ex.submit(()->probe(u)));
            JSONArray out=new JSONArray();for(Future<JSONObject> f:fs)out.put(f.get(20,TimeUnit.SECONDS));return out;
        }finally{ex.shutdownNow();}
    }
    static synchronized boolean begin(Context c){
        if(running)return false;
        running=true;cancelled=false;
        new Thread(()->run(c.getApplicationContext()),"slipgate-port-test").start();return true;
    }
    static void run(Context c){
        JSONObject result=new JSONObject();JSONArray rows=new JSONArray();String best="";int bestScore=0;
        try{
            PortCore.stop();if(PortCore.process!=null&&PortCore.process.isAlive())throw new IOException("Предыдущий движок не остановлен");
            progress="Базовая проверка без обхода";
            JSONArray baseline=all();result.put("baseline",baseline);
            JSONArray profiles=new JSONArray(PortCore.catalog(c));int current=0;
            for(int i=0;i<profiles.length()&&!cancelled;i++){
                JSONObject p=profiles.getJSONObject(i);if(!p.getBoolean("compatible"))continue;
                String id=p.getString("id");progress="Профиль "+(++current)+" / "+profiles.length()+": "+p.getString("title");
                JSONObject row=new JSONObject().put("id",id).put("title",p.getString("title"));
                try{
                    if(!PortCore.start(c,id)){row.put("error",PortCore.state).put("log",PortCore.log);rows.put(row);break;}
                    if(cancelled)break;
                    JSONArray a=all();int gains=0,loss=0;
                    for(int j=0;j<a.length();j++){
                        boolean was=baseline.getJSONObject(j).optBoolean("ok"), now=a.getJSONObject(j).optBoolean("ok");
                        if(!was&&now)gains++;if(was&&!now)loss++;
                    }
                    row.put("targets",a).put("gains",gains).put("losses",loss);
                    // Recheck a candidate against baseline; never recommend a profile that regresses an accessible target.
                    if(gains>bestScore&&loss==0&&!cancelled){
                        JSONArray b=all();int stable=0,regress=0;
                        for(int j=0;j<b.length();j++){
                            boolean was=baseline.getJSONObject(j).optBoolean("ok");
                            if(!was&&a.getJSONObject(j).optBoolean("ok")&&b.getJSONObject(j).optBoolean("ok"))stable++;
                            if(was&&!b.getJSONObject(j).optBoolean("ok"))regress++;
                        }
                        row.put("stableGains",stable).put("recheckLosses",regress);
                        if(stable>bestScore&&regress==0){bestScore=stable;best=id;}
                    }
                    rows.put(row);
                }finally{PortCore.stop();}
                result.put("profiles",rows).put("best",best);report=result.toString();
            }
            result.put("profiles",rows).put("best",best).put("cancelled",cancelled);
            progress=cancelled?"Тест отменён":best.isEmpty()?"Нет подтверждённого улучшения":"Подбор завершён";
        }catch(Exception e){progress="Ошибка теста: "+e.getClass().getSimpleName();}
        finally{PortCore.stop();report=result.toString();c.getSharedPreferences("settings",0).edit().putString("portReport",report).apply();running=false;}
    }
}
