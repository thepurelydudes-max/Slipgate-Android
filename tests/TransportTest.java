package io.farliner.slipgate;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
public class TransportTest {
    static void check(boolean b,String m){if(!b)throw new AssertionError(m);}
    static void pump()throws Exception{
        AtomicBoolean closed=new AtomicBoolean(), writable=new AtomicBoolean();
        AtomicInteger reads=new AtomicInteger();List<byte[]> writes=Collections.synchronizedList(new ArrayList<>());
        AtomicReference<Throwable> fail=new AtomicReference<>();CountDownLatch input=new CountDownLatch(1);
        TunnelPump p=new TunnelPump(new TunnelPump.Device(){
            public int read(byte[] b){if(reads.getAndIncrement()==0){b[0]=42;return 1;}return 0;}
            public boolean write(byte[] b){if(!writable.get())return false;writes.add(b);return true;}
            public void close(){closed.set(true);}
        },b->{check(b[0]==42,"read");input.countDown();},fail::set);
        Thread t=new Thread(p);t.start();check(input.await(1,TimeUnit.SECONDS),"input");
        check(p.offer(new byte[]{1}),"offer");
        Thread.sleep(30);check(writes.isEmpty(),"backpressure");
        writable.set(true);
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(1);while(writes.isEmpty()&&System.nanoTime()<end)Thread.sleep(2);
        check(writes.size()==1,"retry queued packet");writable.set(false);
        for(int i=0;i<600;i++)p.offer(new byte[]{2});
        check(p.dropped.get()>0,"bounded queue");
        p.stop();check(p.await(500),"stop even while output blocked");t.join(500);
        check(closed.get()&&!t.isAlive()&&fail.get()==null&&!p.offer(new byte[]{3}),"closed");
        System.out.println("PASS: nonblocking TUN pump, backpressure, bounded queue, cancellation and descriptor close");
    }
    static void socks(boolean reject)throws Exception{
        try(ServerSocket listener=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))){
            AtomicReference<Throwable> err=new AtomicReference<>();
            Thread server=new Thread(()->{
                try(Socket s=listener.accept()){
                    s.setSoTimeout(2000);InputStream in=s.getInputStream();OutputStream out=s.getOutputStream();
                    check(Arrays.equals(in.readNBytes(3),new byte[]{5,1,0}),"greeting");out.write(new byte[]{5,0});out.flush();
                    check(Arrays.equals(in.readNBytes(10),new byte[]{5,1,0,1,1,2,3,4,1,(byte)187}),"IPv4 CONNECT");
                    out.write(new byte[]{5,(byte)(reject?5:0),0,1,0,0,0,0,0,0});out.flush();
                    if(!reject){check(in.read()==77,"payload");out.write(88);out.flush();}
                }catch(Throwable e){err.set(e);}
            });server.start();
            try(Socket c=new Socket()){
                try{
                    Socks.connect(c,listener.getLocalPort(),InetAddress.getByName("1.2.3.4"),443);
                    check(!reject,"must reject");c.getOutputStream().write(77);c.getOutputStream().flush();check(c.getInputStream().read()==88,"payload reply");
                }catch(IOException e){check(reject,"unexpected error "+e);}
            }
            server.join(3000);check(!server.isAlive()&&err.get()==null,"server "+err.get());
        }
    }
    public static void main(String[] args)throws Exception{pump();socks(false);socks(true);System.out.println("PASS: SOCKS5 IPv4 handshake, payload roundtrip and failed CONNECT");}
}
