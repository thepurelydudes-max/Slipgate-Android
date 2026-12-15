package io.farliner.slipgate;

import android.app.*;
import android.content.*;
import android.net.VpnService;
import android.os.*;
import android.system.OsConstants;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

public final class NativeVpn extends VpnService {
    static final String STOP="io.farliner.slipgate.STOP";
    static volatile String status="Остановлено";
    static final AtomicLong tx=new AtomicLong(),rx=new AtomicLong(),fragments=new AtomicLong(),dnsHits=new AtomicLong();
    private volatile Engine engine;
    private volatile Tpws tpws;
    private volatile boolean starting;
    private volatile long generation;
    static final AtomicLong socksConnections=new AtomicLong(),quicDropped=new AtomicLong();
    static volatile String log="";
    static volatile boolean active=false;
    static volatile long startedAt;
    static void event(String s){log+=s+"\n";if(log.length()>12000)log=log.substring(log.length()-12000);}
    @Override public int onStartCommand(Intent intent,int flags,int id){
        if(intent!=null&&STOP.equals(intent.getAction())){stopNow();return START_NOT_STICKY;}
        if(engine!=null||starting)return START_NOT_STICKY;
        try{
            NotificationManager nm=getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel("vpn","Slipgate Native",NotificationManager.IMPORTANCE_LOW));
            PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE);
            PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,NativeVpn.class).setAction(STOP),PendingIntent.FLAG_IMMUTABLE);
            startForeground(1,new Notification.Builder(this,"vpn").setSmallIcon(android.R.drawable.stat_sys_warning).setContentTitle("Slipgate Native").setContentText("Локальная обработка сети").setContentIntent(open).addAction(new Notification.Action.Builder(null,"Стоп",stop).build()).setOngoing(true).build());
            starting=true;status="Подключение";long token=++generation;
            new Thread(()->initialize(token),"vpn-init").start();
        }catch(Exception e){status="Ошибка: "+e.getMessage();stopNow();}
        return START_NOT_STICKY;
    }
    private void initialize(long token){
        Tpws candidate=null;
        ParcelFileDescriptor fd=null;
        try{
            var pref=getSharedPreferences("settings",0);
            Policy policy=new Policy(pref.getString("rules",Policy.DEFAULT));
            int resolver=Wire.address(pref.getString("dns","1.1.1.1"));
            boolean full=pref.getBoolean("full",true);
            boolean blockQuic=pref.getBoolean("blockQuic",false);
            if(full){
                candidate=new Tpws();
                candidate.start(this,pref.getString("portProfile","split1"),pref.getBoolean("onlyListed",false),pref.getString("extra","tiktok.com\ntiktokcdn.com\nchatgpt.com\nopenai.com"),pref.getString("excludes",""));
            }
            Builder b=new Builder().setSession("Slipgate Native").setMtu(1400).setBlocking(true)
                .addAddress("10.77.0.1",24).addDnsServer("10.77.0.2").allowFamily(OsConstants.AF_INET6);
            // tpws is a child process with our UID. Exclude that UID from VPN
            // so its outbound sockets cannot recursively reenter the TUN.
            b.addDisallowedApplication(getPackageName());
            if(full)b.addRoute("0.0.0.0",0);else b.addRoute("10.77.0.2",32);
            if(token!=generation)throw new IOException("Отменено");
            fd=b.establish();
            if(fd==null)throw new IOException("VPN permission or competing VPN");
            tx.set(0);rx.set(0);fragments.set(0);dnsHits.set(0);
            final ParcelFileDescriptor tunnel=fd;final Tpws proxy=candidate;
            new Handler(Looper.getMainLooper()).post(()->{
                if(token!=generation){try{tunnel.close();}catch(IOException ignored){}if(proxy!=null)proxy.close();return;}
                tpws=proxy;engine=new Engine(tunnel,policy,resolver,full,blockQuic,proxy==null?0:proxy.port);
                socksConnections.set(0);quicDropped.set(0);starting=false;active=true;startedAt=System.currentTimeMillis();
                status=full?"Подключено · tpws (без ROOT)":"Только DNS";engine.start();
                if(proxy!=null)new Thread(()->{while(active&&tpws==proxy&&proxy.alive()){try{Thread.sleep(1000);}catch(InterruptedException ignored){return;}}if(active&&tpws==proxy)new Handler(Looper.getMainLooper()).post(()->{if(tpws==proxy){status="Ошибка: tpws завершился";stopNow();}});},"tpws-watch").start();
            });
        }catch(Exception e){
            if(fd!=null)try{fd.close();}catch(IOException ignored){}if(candidate!=null)candidate.close();
            event(e.toString());new Handler(Looper.getMainLooper()).post(()->{if(token==generation){status="Ошибка: "+e.getMessage();stopNow();}});
        }
    }
    private void stopNow(){generation++;starting=false;active=false;if(engine!=null){engine.close();engine=null;}Tpws p=tpws;tpws=null;if(p!=null)new Thread(p::close,"tpws-stop").start();if(!status.startsWith("Ошибка"))status="Остановлено";stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();}
    @Override public void onRevoke(){stopNow();super.onRevoke();}
    @Override public void onDestroy(){generation++;starting=false;active=false;if(engine!=null){engine.close();engine=null;}Tpws p=tpws;tpws=null;if(p!=null)new Thread(p::close,"tpws-destroy").start();if(!status.startsWith("Ошибка"))status="Остановлено";super.onDestroy();}
    final class Engine implements Closeable {
        final ParcelFileDescriptor fd;final FileInputStream in;final FileOutputStream out;
        final Policy policy;final int resolver,proxyPort;final boolean full,blockQuic;volatile boolean running=true;
        final ExecutorService pool=Executors.newCachedThreadPool();
        final ConcurrentHashMap<String,Tcp> tcp=new ConcurrentHashMap<>();
        final ConcurrentHashMap<String,Udp> udp=new ConcurrentHashMap<>();
        final int virtualDns=Wire.address("10.77.0.2");
        Engine(ParcelFileDescriptor f,Policy p,int r,boolean full,boolean blockQuic,int proxyPort){fd=f;in=new FileInputStream(f.getFileDescriptor());out=new FileOutputStream(f.getFileDescriptor());policy=p;resolver=r;this.full=full;this.blockQuic=blockQuic;this.proxyPort=proxyPort;}
        void start(){pool.execute(this::loop);}
        void loop(){byte[] b=new byte[65536];try{while(running){int n=in.read(b);if(n<0)break;if(n==0)continue;tx.addAndGet(n);try{route(new Wire.Packet(b,n));}catch(IllegalArgumentException ignored){}}}catch(IOException ignored){}finally{if(running){close();status="Ошибка: TUN закрыт";new Handler(Looper.getMainLooper()).post(()->{if(engine==this)stopNow();});}}}
        void route(Wire.Packet p){
            if(p.proto==17){
                if(full&&blockQuic&&p.dp==443){quicDropped.incrementAndGet();return;}
                if(p.dst==virtualDns&&p.dp==53){byte[] answer=policy.dns(p.data);if(answer!=null){dnsHits.incrementAndGet();emit(Wire.udp(p.dst,p.src,p.dp,p.sp,answer));return;}}
                if(!full&&!(p.dst==virtualDns&&p.dp==53))return;
                Udp f=udp.get(p.key());if(f==null&&udp.size()<128){f=new Udp(p);udp.put(p.key(),f);pool.execute(f);}if(f!=null)f.queue.offer(p.data);
            }else if(p.proto==6){
                Tcp f=tcp.get(p.key());
                if(f==null&&(p.flags&2)!=0&&(p.flags&16)==0){
                    if(!full&&!(p.dst==virtualDns&&p.dp==53))return;
                    if(tcp.size()>=64){reset(p);return;}
                    f=new Tcp(p);tcp.put(p.key(),f);pool.execute(f);
                }else if(f!=null)f.queue.offer(p);
                else if((p.flags&4)==0)reset(p);
            }
        }
        void reset(Wire.Packet p){
            int len=p.data.length+((p.flags&2)!=0?1:0)+((p.flags&1)!=0?1:0);
            if((p.flags&16)!=0)emit(Wire.tcp(p.dst,p.src,p.dp,p.sp,p.ack,0,4,0,new byte[0]));
            else emit(Wire.tcp(p.dst,p.src,p.dp,p.sp,0,p.seq+len,20,0,new byte[0]));
        }
        synchronized void emit(byte[] p){if(!running)return;try{out.write(p);rx.addAndGet(p.length);}catch(IOException ignored){}}
        InetAddress dest(Wire.Packet p)throws UnknownHostException{return InetAddress.getByAddress(Wire.addr(p.dst==virtualDns?resolver:p.dst));}
        @Override public void close(){running=false;try{fd.close();}catch(IOException ignored){}for(Tcp f:tcp.values())f.close();for(Udp f:udp.values())f.close();pool.shutdownNow();}
        final class Udp implements Runnable {
            final Wire.Packet first;final BlockingQueue<byte[]> queue=new ArrayBlockingQueue<>(64);volatile DatagramSocket socket;
            Udp(Wire.Packet p){first=p;}
            public void run(){
                try(DatagramSocket s=new DatagramSocket()){
                    socket=s;if(!protect(s))throw new IOException("protect failed");s.connect(dest(first),first.dp);s.setSoTimeout(30);
                    byte[] buf=new byte[65507];long last=System.currentTimeMillis();
                    while(running&&System.currentTimeMillis()-last<30000){
                        byte[] q;while((q=queue.poll())!=null){s.send(new DatagramPacket(q,q.length));last=System.currentTimeMillis();}
                        try{DatagramPacket d=new DatagramPacket(buf,buf.length);s.receive(d);if(d.getLength()<=1372)emit(Wire.udp(first.dst,first.src,first.dp,first.sp,Arrays.copyOf(buf,d.getLength())));last=System.currentTimeMillis();}catch(SocketTimeoutException ignored){}
                    }
                }catch(Exception ignored){}finally{udp.remove(first.key(),this);}
            }
            void close(){DatagramSocket s=socket;if(s!=null)s.close();}
        }
        final class Tcp implements Runnable {
            final Wire.Packet first;final BlockingQueue<Wire.Packet> queue=new ArrayBlockingQueue<>(128);
            volatile Socket socket;int clientNext,serverNext,clientWindow;boolean established,clientFin,remoteFin,firstPayload=true;byte[] pending;int pendingEnd,retries;long sent,activity;
            Tcp(Wire.Packet p){first=p;clientNext=p.seq+1;serverNext=ThreadLocalRandom.current().nextInt();clientWindow=p.win;activity=System.currentTimeMillis();}
            void send(int flags,byte[] data,boolean tracked){
                byte[] p=Wire.tcp(first.dst,first.src,first.dp,first.sp,serverNext,clientNext,flags,32768,data);
                if(tracked){serverNext+=data.length+((flags&2)!=0?1:0)+((flags&1)!=0?1:0);pending=p;pendingEnd=serverNext;retries=0;sent=System.currentTimeMillis();}
                emit(p);
            }
            void ack(){send(16,new byte[0],false);}
            void accept(Wire.Packet p,OutputStream net)throws IOException{
                activity=System.currentTimeMillis();clientWindow=p.win;
                if((p.flags&4)!=0)throw new EOFException("client reset");
                if((p.flags&2)!=0){if(!established&&pending!=null)emit(pending);return;}
                if((p.flags&16)!=0&&pending!=null&&p.ack==pendingEnd){pending=null;established=true;}
                if(!established)return;
                int overlap=clientNext-p.seq;
                if(overlap<0||overlap>p.data.length){if(p.data.length>0||(p.flags&1)!=0)ack();return;}
                if(p.data.length>overlap&&!clientFin){
                    byte[] data=Arrays.copyOfRange(p.data,overlap,p.data.length);
                    if(firstPayload)firstPayload=false;
                    net.write(data);net.flush();clientNext+=data.length;ack();
                }
                if((p.flags&1)!=0&&!clientFin){clientFin=true;clientNext++;ack();socket.shutdownOutput();}
            }
            public void run(){
                try(Socket s=new Socket()){
                    socket=s;if(!protect(s))throw new IOException("protect failed");
                    // DNS/TCP and private/local destinations bypass the SOCKS engine.
                    InetAddress target=dest(first);
                    if(full&&first.dp!=53&&!target.isSiteLocalAddress()&&!target.isLoopbackAddress()&&!target.isLinkLocalAddress()&&!target.isMulticastAddress()){
                        Socks.connect(s,proxyPort,target,first.dp);socksConnections.incrementAndGet();
                    }else s.connect(new InetSocketAddress(target,first.dp),6000);
                    s.setTcpNoDelay(true);s.setSoTimeout(10);
                    InputStream netIn=s.getInputStream();OutputStream netOut=s.getOutputStream();
                    send(18,new byte[0],true);
                    byte[] buf=new byte[1200];
                    while(running&&System.currentTimeMillis()-activity<120000){
                        Wire.Packet p=queue.poll(5,TimeUnit.MILLISECONDS);if(p!=null)accept(p,netOut);
                        for(int i=0;i<32&&(p=queue.poll())!=null;i++)accept(p,netOut);
                        long now=System.currentTimeMillis();
                        if(pending!=null&&now-sent>Math.min(4000,400L<<Math.min(retries,4))){if(++retries>6)break;emit(pending);sent=now;}
                        if(established&&pending==null&&!remoteFin&&clientWindow>0){
                            try{int n=netIn.read(buf,0,Math.min(buf.length,clientWindow));if(n<0){remoteFin=true;send(17,new byte[0],true);}else if(n>0){activity=now;send(24,Arrays.copyOf(buf,n),true);}}catch(SocketTimeoutException ignored){}
                        }
                        if(remoteFin&&clientFin&&pending==null)break;
                    }
                    if(running&&!(remoteFin&&clientFin&&pending==null))send(20,new byte[0],false);
                }catch(Exception e){if(running){event("TCP: "+e.getClass().getSimpleName()+": "+e.getMessage());if(established)send(20,new byte[0],false);else reset(first);}}finally{tcp.remove(first.key(),this);}
            }
            void close(){Socket s=socket;if(s!=null)try{s.close();}catch(IOException ignored){}}
        }
    }
}
