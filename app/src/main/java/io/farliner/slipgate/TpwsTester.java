package io.farliner.slipgate;
import android.content.Context;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.*;

final class TpwsTester {
    static volatile boolean running,cancelled;
    static volatile String progress="Тест ещё не запускался",report="{}";
    static final String[] HOSTS={"www.youtube.com","i.ytimg.com","discord.com","www.google.com","www.cloudflare.com","www.tiktok.com","chatgpt.com","telegram.org"};
    static volatile Stage stage;
    static volatile Thread coordinator;
    static class Stage {
        final Set<Socket> sockets=ConcurrentHashMap.newKeySet();
        final AtomicInteger completed=new AtomicInteger();
        volatile boolean closed=false;
        synchronized void add(Socket s)throws IOException{if(closed){s.close();throw new IOException("Cancelled");}sockets.add(s);}
        void close(){synchronized(this){closed=true;}for(Socket s:sockets)try{s.close();}catch(IOException ignored){}sockets.clear();}
    }
    static void cancel(){
        if(!running)return;cancelled=true;progress="Отмена теста…";
        Thread t=coordinator;if(t!=null)t.interrupt();
        Stage s=stage;if(s!=null)new Thread(s::close,"test-cancel").start();
    }
    static JSONObject error(String host,InetAddress ip,String reason){
        JSONObject row=new JSONObject();try{row.put("host",host).put("ip",ip==null?"":ip.getHostAddress()).put("ok",false).put("reachable",false).put("error",reason);}catch(JSONException ignored){}return row;
    }
    static JSONObject probe(String host,InetAddress ip,int port,Stage session){
        if(ip==null)return error(host,null,"Нет IPv4 DNS");
        JSONObject row=new JSONObject();long start=System.nanoTime();
        try(Socket raw=new Socket()){
            session.add(raw);
            try{
                if(port>0)Socks.connect(raw,port,ip,443);else raw.connect(new InetSocketAddress(ip,443),4000);
                raw.setSoTimeout(4000);
                SSLSocketFactory factory=(SSLSocketFactory)SSLSocketFactory.getDefault();
                try(SSLSocket ssl=(SSLSocket)factory.createSocket(raw,host,443,true)){
                    SSLParameters params=ssl.getSSLParameters();params.setEndpointIdentificationAlgorithm("HTTPS");params.setServerNames(Collections.singletonList(new SNIHostName(host)));ssl.setSSLParameters(params);ssl.setSoTimeout(4000);ssl.startHandshake();
                    row.put("reachable",true);
                    OutputStream out=ssl.getOutputStream();
                    out.write(("GET / HTTP/1.1\r\nHost: "+host+"\r\nConnection: close\r\nRange: bytes=0-2047\r\nUser-Agent: SlipgateAndroid/1.9.1\r\n\r\n").getBytes(StandardCharsets.US_ASCII));out.flush();
                    InputStream in=ssl.getInputStream();ByteArrayOutputStream head=new ByteArrayOutputStream();
                    int n,window=0;while(head.size()<16384&&(n=in.read())!=-1){head.write(n);window=(window<<8)|n;if(window==0x0d0a0d0a)break;}
                    String header=head.toString("ISO-8859-1");int code=0;if(header.startsWith("HTTP/"))try{code=Integer.parseInt(header.split(" ",3)[1]);}catch(Exception ignored){}
                    int bytes=0;if(code>=200&&code<300&&code!=204){byte[] b=new byte[2048];bytes=Math.max(0,in.read(b));}
                    boolean redirect=code>=300&&code<400&&header.toLowerCase(Locale.ROOT).contains("\r\nlocation:");
                    // Redirect/TLS reachability is reported separately from actual body content.
                    row.put("http",code).put("bytes",bytes).put("redirect",redirect).put("ok",(code>=200&&code<300&&(bytes>0||code==204)));
                }
            }finally{session.sockets.remove(raw);}
        }catch(Exception e){try{row.put("ok",false).put("error",e.getClass().getSimpleName()+": "+String.valueOf(e.getMessage()));}catch(JSONException ignored){}}
        try{row.put("host",host).put("ip",ip.getHostAddress()).put("ms",(System.nanoTime()-start)/1000000);}catch(JSONException ignored){}return row;
    }
    static ExecutorService threads(int n){return Executors.newFixedThreadPool(n,r->{Thread t=new Thread(r,"policy-probe");t.setDaemon(true);return t;});}
    static InetAddress[] resolve()throws Exception{
        ExecutorService ex=threads(4);InetAddress[] ips=new InetAddress[HOSTS.length];ArrayList<Future<InetAddress>> fs=new ArrayList<>();
        try{
            for(String h:HOSTS)fs.add(ex.submit(()->{for(InetAddress a:InetAddress.getAllByName(h))if(a instanceof Inet4Address)return a;return null;}));
            long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
            for(int i=0;i<ips.length;i++){
                if(cancelled)throw new InterruptedException();
                try{ips[i]=fs.get(i).get(Math.max(1,end-System.nanoTime()),TimeUnit.NANOSECONDS);}catch(ExecutionException|TimeoutException ignored){}
            }
            return ips;
        }finally{for(Future<?> f:fs)f.cancel(true);ex.shutdownNow();}
    }
    static JSONArray all(int port,InetAddress[] ips,String label)throws Exception{
        Stage s=new Stage();stage=s;ExecutorService ex=threads(4);ArrayList<Future<JSONObject>> f=new ArrayList<>();
        try{
            for(int i=0;i<HOSTS.length;i++){
                final int j=i;f.add(ex.submit(()->{
                    try{return probe(HOSTS[j],ips[j],port,s);}
                    finally{int done=s.completed.incrementAndGet();if(!cancelled&&stage==s)progress=label+" · "+done+"/"+HOSTS.length;}
                }));
            }
            long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(24);JSONArray out=new JSONArray();
            for(int i=0;i<f.size();i++){
                if(cancelled)throw new InterruptedException();
                try{out.put(f.get(i).get(Math.max(1,end-System.nanoTime()),TimeUnit.NANOSECONDS));}
                catch(ExecutionException|TimeoutException e){out.put(error(HOSTS[i],ips[i],"Тайм-аут этапа"));}
            }
            return out;
        }finally{s.close();for(Future<?> x:f)x.cancel(true);ex.shutdownNow();if(stage==s)stage=null;}
    }
    static synchronized void begin(Context c){
        if(running||NativeVpn.busy)return;running=true;cancelled=false;report="{}";progress="Подготовка теста";
        Thread t=new Thread(()->run(c.getApplicationContext()),"tpws-tester");coordinator=t;t.start();
    }
    static void run(Context c){
        JSONObject result=new JSONObject();JSONArray rows=new JSONArray();String best="";int bestScore=0;
        try{
            var p=c.getSharedPreferences("settings",0);
            progress="DNS: определение IPv4 адресов для одинаковых условий";
            InetAddress[] ips=resolve();
            if(cancelled)throw new InterruptedException();
            progress="Базовая проверка без обхода";
            JSONArray base=all(0,ips,"Без обхода");result.put("baseline",base).put("dns","Системный DNS; те же IPv4 для всех профилей");report=result.toString();
            JSONArray cat=new JSONArray(Tpws.catalog(c));
            for(int i=0;i<cat.length()&&!cancelled;i++){
                JSONObject profile=cat.getJSONObject(i);String id=profile.getString("id"),label=(i+1)+"/"+cat.length()+" · "+profile.getString("title");progress=label+" · запуск";
                JSONObject row=new JSONObject().put("id",id).put("title",profile.getString("title"));
                try(Tpws tp=new Tpws()){
                    tp.start(c,id,p.getBoolean("onlyListed",false),p.getString("extra",Tpws.DEFAULT_EXTRA),p.getString("excludes",""));
                    if(cancelled)throw new InterruptedException();
                    JSONArray a=all(tp.port,ips,label);int gains=0,loss=0,ok=0;
                    for(int j=0;j<a.length();j++){boolean was=base.getJSONObject(j).optBoolean("ok"),now=a.getJSONObject(j).optBoolean("ok");if(now)ok++;if(ips[j]!=null&&!was&&now)gains++;if(was&&!now)loss++;}
                    row.put("targets",a).put("gains",gains).put("losses",loss).put("okCount",ok);
                    if(gains>bestScore&&loss==0&&!cancelled){
                        JSONArray b=all(tp.port,ips,label+" · повтор");int stable=0,regress=0;
                        for(int j=0;j<b.length();j++){boolean was=base.getJSONObject(j).optBoolean("ok");if(!was&&a.getJSONObject(j).optBoolean("ok")&&b.getJSONObject(j).optBoolean("ok"))stable++;if(was&&!b.getJSONObject(j).optBoolean("ok"))regress++;}
                        row.put("stableGains",stable).put("recheckLosses",regress);
                        if(stable>bestScore&&regress==0){bestScore=stable;best=id;}
                    }
                }catch(InterruptedException x){throw x;}
                catch(Exception x){row.put("error",x.toString());}
                rows.put(row);result.put("profiles",rows).put("best",best);report=result.toString();
            }
            result.put("profiles",rows).put("best",best).put("cancelled",cancelled);
            progress=cancelled?"Тест отменён":best.isEmpty()?"Нет подтверждённого улучшения (смотри результаты)":"Подбор завершён";
        }catch(InterruptedException x){progress="Тест отменён";try{result.put("cancelled",true);}catch(JSONException ignored){}}
        catch(Exception e){progress="Ошибка теста: "+e;}
        finally{Stage s=stage;if(s!=null)s.close();stage=null;report=result.toString();c.getSharedPreferences("settings",0).edit().putString("tpwsReport",report).apply();coordinator=null;running=false;}
    }
}
