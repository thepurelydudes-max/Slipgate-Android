package io.farliner.slipgate;
import android.content.Context;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.*;
import java.util.concurrent.*;
import org.json.*;

final class TpwsTester {
    static volatile boolean running,cancelled;
    static volatile String progress="Тест ещё не запускался",report="{}";
    static final String[] HOSTS={"www.youtube.com","i.ytimg.com","discord.com","www.google.com","www.cloudflare.com","www.tiktok.com","chatgpt.com","telegram.org"};
    static JSONObject probe(String host,int port){
        JSONObject row=new JSONObject();long start=System.nanoTime();
        try(Socket raw=new Socket()){
            if(port>0)Socks.connect(raw,port,host,443);else raw.connect(new InetSocketAddress(host,443),5000);
            raw.setSoTimeout(5000);
            SSLSocketFactory factory=(SSLSocketFactory)SSLSocketFactory.getDefault();
            try(SSLSocket ssl=(SSLSocket)factory.createSocket(raw,host,443,true)){
                SSLParameters params=ssl.getSSLParameters();params.setEndpointIdentificationAlgorithm("HTTPS");ssl.setSSLParameters(params);ssl.setSoTimeout(5000);ssl.startHandshake();
                OutputStream out=ssl.getOutputStream();
                out.write(("GET / HTTP/1.1\r\nHost: "+host+"\r\nConnection: close\r\nRange: bytes=0-2047\r\nUser-Agent: SlipgateAndroid/1.9.1\r\n\r\n").getBytes(StandardCharsets.US_ASCII));out.flush();
                InputStream in=ssl.getInputStream();ByteArrayOutputStream head=new ByteArrayOutputStream();
                int n,window=0;while(head.size()<32768&&(n=in.read())!=-1){head.write(n);window=(window<<8)|n;if(window==0x0d0a0d0a)break;}
                String header=head.toString("ISO-8859-1");int code=0;if(header.startsWith("HTTP/"))try{code=Integer.parseInt(header.split(" ",3)[1]);}catch(Exception ignored){}
                int bytes=0;if(code>=200&&code<300){byte[] b=new byte[2048];bytes=Math.max(0,in.read(b));}
                row.put("http",code).put("bytes",bytes).put("ok",code>=200&&code<300&&bytes>0);
            }
        }catch(Exception e){try{row.put("ok",false).put("error",e.getClass().getSimpleName());}catch(JSONException ignored){}}
        try{row.put("host",host).put("ms",(System.nanoTime()-start)/1000000);}catch(JSONException ignored){}return row;
    }
    static JSONArray all(int port)throws Exception{
        ExecutorService ex=Executors.newFixedThreadPool(4);
        try{java.util.ArrayList<Future<JSONObject>> f=new java.util.ArrayList<>();for(String h:HOSTS)f.add(ex.submit(()->probe(h,port)));JSONArray a=new JSONArray();for(Future<JSONObject> x:f)a.put(x.get(25,TimeUnit.SECONDS));return a;}finally{ex.shutdownNow();}
    }
    static synchronized void begin(Context c){
        if(running||NativeVpn.active)return;running=true;cancelled=false;
        new Thread(()->run(c.getApplicationContext()),"tpws-tester").start();
    }
    static void run(Context c){
        JSONObject result=new JSONObject();JSONArray rows=new JSONArray();String best="";int bestScore=0;
        try{
            var p=c.getSharedPreferences("settings",0);
            progress="Базовая проверка без обхода";JSONArray base=all(0);result.put("baseline",base);
            JSONArray cat=new JSONArray(Tpws.catalog(c));
            for(int i=0;i<cat.length()&&!cancelled;i++){
                JSONObject profile=cat.getJSONObject(i);String id=profile.getString("id");progress="Профиль "+(i+1)+" / "+cat.length()+": "+profile.getString("title");
                JSONObject row=new JSONObject().put("id",id).put("title",profile.getString("title"));
                try(Tpws tp=new Tpws()){
                    tp.start(c,id,p.getBoolean("onlyListed",false),p.getString("extra",""),p.getString("excludes",""));
                    JSONArray a=all(tp.port);int gains=0,loss=0;
                    for(int j=0;j<a.length();j++){boolean was=base.getJSONObject(j).optBoolean("ok"),now=a.getJSONObject(j).optBoolean("ok");if(!was&&now)gains++;if(was&&!now)loss++;}
                    row.put("targets",a).put("gains",gains).put("losses",loss);
                    if(gains>bestScore&&loss==0&&!cancelled){
                        JSONArray b=all(tp.port);int stable=0,regress=0;
                        for(int j=0;j<b.length();j++){boolean was=base.getJSONObject(j).optBoolean("ok");if(!was&&a.getJSONObject(j).optBoolean("ok")&&b.getJSONObject(j).optBoolean("ok"))stable++;if(was&&!b.getJSONObject(j).optBoolean("ok"))regress++;}
                        row.put("stableGains",stable).put("recheckLosses",regress);
                        if(stable>bestScore&&regress==0){bestScore=stable;best=id;}
                    }
                }catch(Exception e){row.put("error",e.getMessage());}
                rows.put(row);result.put("profiles",rows).put("best",best);report=result.toString();
            }
            result.put("profiles",rows).put("best",best).put("cancelled",cancelled);progress=cancelled?"Тест отменён":best.isEmpty()?"Нет подтверждённого улучшения":"Подбор завершён";
        }catch(Exception e){progress="Ошибка теста: "+e.getMessage();}
        finally{report=result.toString();c.getSharedPreferences("settings",0).edit().putString("tpwsReport",report).apply();running=false;}
    }
}
