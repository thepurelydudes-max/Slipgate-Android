package io.farliner.slipgate;

import android.app.*;
import android.content.*;
import android.net.VpnService;
import android.os.*;
import android.system.Os;
import android.system.OsConstants;
import android.system.ErrnoException;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

public final class NativeVpn extends VpnService {
    static final String STOP="io.farliner.slipgate.STOP";
    static volatile String status="Остановлено",log="",currentProfile="";
    static volatile boolean active=false,busy=false,fullMode=false;
    static volatile long startedAt;
    static final AtomicLong tx=new AtomicLong(),rx=new AtomicLong(),fragments=new AtomicLong(),dnsHits=new AtomicLong(),socksConnections=new AtomicLong(),quicDropped=new AtomicLong(),packetDrops=new AtomicLong();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService lifecycle=Executors.newSingleThreadExecutor();
    private volatile Engine engine;
    private volatile Tpws tpws;
    private volatile boolean stopping,finished;
    private volatile Thread initializer;
    static synchronized void event(String s){
        log+=s+"\n";if(log.length()>12000)log=log.substring(log.length()-12000);
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){
        if(intent!=null&&STOP.equals(intent.getAction())){requestStop(null);return START_NOT_STICKY;}
        if(busy||stopping||finished)return START_NOT_STICKY;
        busy=true;active=false;status="Подключение";log="";Tpws.lastLog="";
        try{
            NotificationManager nm=getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel("vpn","Slipgate",NotificationManager.IMPORTANCE_LOW));
            PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE);
            PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,NativeVpn.class).setAction(STOP),PendingIntent.FLAG_IMMUTABLE);
            startForeground(1,new Notification.Builder(this,"vpn").setSmallIcon(android.R.drawable.stat_sys_warning).setContentTitle("Slipgate").setContentText("Локальная обработка сети").setContentIntent(open).addAction(new Notification.Action.Builder(null,"Стоп",stop).build()).setOngoing(true).build());
            lifecycle.execute(this::initialize);
        }catch(Exception e){requestStop("Ошибка запуска: "+e);}
        return START_NOT_STICKY;
    }
    private void initialize(){
        initializer=Thread.currentThread();
        ParcelFileDescriptor fd=null;
        try{
            if(stopping)return;
            var pref=getSharedPreferences("settings",0);
            Policy policy=new Policy(pref.getString("rules",""));
            int resolver=Wire.address(pref.getString("dns","1.1.1.1"));
            boolean full=pref.getBoolean("full",true),blockQuic=pref.getBoolean("blockQuic",false);
            String profile=pref.getString("portProfile","split1");
            if(full){
                Tpws proxy=new Tpws();tpws=proxy;
                proxy.start(this,profile,pref.getBoolean("onlyListed",false),pref.getString("extra",Tpws.DEFAULT_EXTRA),pref.getString("excludes",""));
            }
            if(stopping)return;
            Builder b=new Builder().setSession("Slipgate").setMtu(1400).setBlocking(false)
                .addAddress("10.77.0.1",24).addDnsServer("10.77.0.2").allowFamily(OsConstants.AF_INET6);
            b.addDisallowedApplication(getPackageName());
            if(full)b.addRoute("0.0.0.0",0);else b.addRoute("10.77.0.2",32);
            if(stopping)return;
            fd=b.establish();
            if(fd==null)throw new IOException("VPN permission or competing VPN");
            if(stopping)return;
            tx.set(0);rx.set(0);fragments.set(0);dnsHits.set(0);socksConnections.set(0);quicDropped.set(0);packetDrops.set(0);
            Engine e=new Engine(fd,policy,resolver,full,blockQuic,tpws==null?0:tpws.port);
            engine=e;fd=null;e.start();
            main.post(()->{
                if(stopping||finished)return;
                active=true;fullMode=full;currentProfile=full?profile:"DNS";startedAt=System.currentTimeMillis();
                status=full?"Подключено · tpws (без ROOT)":"Только DNS";event("VPN TUN established, nonblocking");
                if(full)watch();
            });
        }catch(Exception e){if(!stopping)main.post(()->requestStop("Ошибка запуска: "+e));}
        finally{
            if(fd!=null)try{fd.close();}catch(IOException ignored){}
            initializer=null;
            // Do not leak the cancellation interrupt into the serial cleanup task.
            Thread.interrupted();
        }
    }
    private void watch(){
        if(stopping||finished||!active)return;
        Tpws p=tpws;
        if(p==null||!p.alive()){requestStop("Ошибка: tpws завершился");return;}
        main.postDelayed(this::watch,1000);
    }
    // Called on main. Only signals cancellation; all waits and resource cleanup happen on lifecycle worker.
    private void requestStop(String error){
        if(stopping||finished)return;
        stopping=true;busy=true;active=false;
        status="Остановка";event(error==null?"Stop requested":error);
        Engine e=engine;if(e!=null)e.requestStop();
        Thread t=initializer;if(t!=null)t.interrupt();
        lifecycle.execute(()->{
            Engine local=engine;engine=null;
            if(local!=null)local.close();
            Tpws p=tpws;tpws=null;if(p!=null)p.close();
            main.post(()->{
                finished=true;active=false;busy=false;fullMode=false;currentProfile="";
                status=error==null?"Остановлено":error;
                event("VPN cleanup completed");
                stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();lifecycle.shutdown();
            });
        });
    }
    @Override public void onRevoke(){main.post(()->requestStop(null));}
    @Override public void onDestroy(){if(!finished&&!stopping)requestStop(null);super.onDestroy();}
    final class Engine implements Closeable {
        final ParcelFileDescriptor fd;final TunnelPump pump;
        final Policy policy;final int resolver,proxyPort;final boolean full,blockQuic;volatile boolean running=true;
        final ExecutorService pool=Executors.newCachedThreadPool();
        final ConcurrentHashMap<String,Tcp> tcp=new ConcurrentHashMap<>();
        final ConcurrentHashMap<String,Udp> udp=new ConcurrentHashMap<>();
        final int virtualDns=Wire.address("10.77.0.2");
        Engine(ParcelFileDescriptor f,Policy p,int r,boolean full,boolean blockQuic,int proxyPort){
            fd=f;policy=p;resolver=r;this.full=full;this.blockQuic=blockQuic;this.proxyPort=proxyPort;
            pump=new TunnelPump(new TunnelPump.Device(){
                public int read(byte[] b)throws IOException{
                    try{return Os.read(fd.getFileDescriptor(),b,0,b.length);}
                    catch(ErrnoException e){if(e.errno==OsConstants.EAGAIN||e.errno==OsConstants.EINTR)return 0;throw new IOException(e);}
                }
                public boolean write(byte[] b)throws IOException{
                    try{int n=Os.write(fd.getFileDescriptor(),b,0,b.length);if(n==0)return false;if(n!=b.length)throw new IOException("Partial TUN packet");rx.addAndGet(n);return true;}
                    catch(ErrnoException e){if(e.errno==OsConstants.EAGAIN||e.errno==OsConstants.EINTR)return false;throw new IOException(e);}
                }
                public void close()throws IOException{fd.close();}
            },b->{
                tx.addAndGet(b.length);
                if(!running)return;
                try{route(new Wire.Packet(b,b.length));}catch(IllegalArgumentException ignored){}
            },failure->main.post(()->{if(!stopping&&engine==this)NativeVpn.this.requestStop("Ошибка TUN: "+failure);}));
        }
        void start(){Thread t=new Thread(pump,"tun-io");t.start();}
        void route(Wire.Packet p){
            if(!running)return;
            if(p.proto==17){
                if(full&&blockQuic&&p.dp==443){quicDropped.incrementAndGet();return;}
                if(p.dst==virtualDns&&p.dp==53){byte[] answer=policy.dns(p.data);if(answer!=null){dnsHits.incrementAndGet();emit(Wire.udp(p.dst,p.src,p.dp,p.sp,answer));return;}}
                if(!full&&!(p.dst==virtualDns&&p.dp==53))return;
                Udp f=udp.get(p.key());if(f==null&&udp.size()<128){f=new Udp(p);udp.put(p.key(),f);pool.execute(f);}if(f!=null&&!f.queue.offer(p.data))packetDrops.incrementAndGet();
            }else if(p.proto==6){
                Tcp f=tcp.get(p.key());
                if(f==null&&(p.flags&2)!=0&&(p.flags&16)==0){
                    if(!full&&!(p.dst==virtualDns&&p.dp==53))return;
                    if(tcp.size()>=64){reset(p);return;}
                    f=new Tcp(p);tcp.put(p.key(),f);pool.execute(f);
                }else if(f!=null&&!f.queue.offer(p))packetDrops.incrementAndGet();
                else if((p.flags&4)==0)reset(p);
            }
        }
        void reset(Wire.Packet p){
            int len=p.data.length+((p.flags&2)!=0?1:0)+((p.flags&1)!=0?1:0);
            if((p.flags&16)!=0)emit(Wire.tcp(p.dst,p.src,p.dp,p.sp,p.ack,0,4,0,new byte[0]));
            else emit(Wire.tcp(p.dst,p.src,p.dp,p.sp,0,p.seq+len,20,0,new byte[0]));
        }
        void emit(byte[] p){if(running&&!pump.offer(p))packetDrops.incrementAndGet();}
        InetAddress dest(Wire.Packet p)throws UnknownHostException{return InetAddress.getByAddress(Wire.addr(p.dst==virtualDns?resolver:p.dst));}
        void requestStop(){running=false;pump.stop();}
        @Override public void close(){
            requestStop();
            try{if(!pump.await(1500)){event("TUN shutdown timeout");fd.close();pump.await(500);}}catch(Exception ex){event("TUN cleanup: "+ex);}
            for(Tcp f:tcp.values())f.close();for(Udp f:udp.values())f.close();
            pool.shutdownNow();tcp.clear();udp.clear();
        }
        final class Udp implements Runnable {
            final Wire.Packet first;final BlockingQueue<byte[]> queue=new ArrayBlockingQueue<>(64);volatile DatagramSocket socket;
            Udp(Wire.Packet p){first=p;}
            public void run(){
                try(DatagramSocket s=new DatagramSocket()){
                    socket=s;if(!running)return;if(!protect(s))throw new IOException("protect failed");s.connect(dest(first),first.dp);s.setSoTimeout(30);
                    byte[] buf=new byte[65507];long last=System.currentTimeMillis();
                    while(running&&System.currentTimeMillis()-last<30000){
                        byte[] q;while((q=queue.poll())!=null){s.send(new DatagramPacket(q,q.length));last=System.currentTimeMillis();}
                        try{DatagramPacket d=new DatagramPacket(buf,buf.length);s.receive(d);if(d.getLength()<=1372)emit(Wire.udp(first.dst,first.src,first.dp,first.sp,Arrays.copyOf(buf,d.getLength())));last=System.currentTimeMillis();}catch(SocketTimeoutException ignored){}
                    }
                }catch(Exception ex){if(running)event("UDP: "+ex.getClass().getSimpleName());}finally{udp.remove(first.key(),this);}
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
                    socket=s;if(!running)return;if(!protect(s))throw new IOException("protect failed");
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
