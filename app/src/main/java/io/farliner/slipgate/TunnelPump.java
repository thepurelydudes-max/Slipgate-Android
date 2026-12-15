package io.farliner.slipgate;
import java.io.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;

/** One owner of the nonblocking TUN descriptor; no I/O on the UI thread. */
final class TunnelPump implements Runnable {
    interface Device extends Closeable {
        int read(byte[] b)throws IOException; // 0 = would block
        boolean write(byte[] b)throws IOException; // false = would block; no partial packet
    }
    private final Device device;
    private final Consumer<byte[]> input;
    private final Consumer<Throwable> failed;
    private final ArrayBlockingQueue<byte[]> output=new ArrayBlockingQueue<>(512);
    private final CountDownLatch finished=new CountDownLatch(1);
    private final AtomicBoolean started=new AtomicBoolean();
    final AtomicLong sent=new AtomicLong(),received=new AtomicLong(),dropped=new AtomicLong();
    volatile boolean running=true;
    TunnelPump(Device d,Consumer<byte[]> in,Consumer<Throwable> error){device=d;input=in;failed=error;}
    boolean offer(byte[] b){if(!running)return false;boolean ok=output.offer(b);if(!ok)dropped.incrementAndGet();return ok;}
    void stop(){running=false;}
    boolean await(long ms)throws InterruptedException{return finished.await(ms,TimeUnit.MILLISECONDS);}
    public void run(){
        if(!started.compareAndSet(false,true))return;
        Throwable failure=null;
        byte[] pending=null,buffer=new byte[65536];
        try{
            while(running){
                boolean work=false;
                for(int i=0;i<32&&running;i++){
                    if(pending==null)pending=output.poll();
                    if(pending==null)break;
                    if(!device.write(pending))break;
                    sent.addAndGet(pending.length);pending=null;work=true;
                }
                for(int i=0;i<32&&running;i++){
                    int n=device.read(buffer);
                    if(n<0)throw new EOFException("TUN EOF");
                    if(n==0)break;
                    if(n>buffer.length)throw new IOException("TUN invalid length");
                    received.addAndGet(n);input.accept(java.util.Arrays.copyOf(buffer,n));work=true;
                }
                if(!work&&running)Thread.sleep(3);
            }
        }catch(InterruptedException e){Thread.currentThread().interrupt();if(running)failure=e;}
        catch(Exception e){if(running)failure=e;}
        finally{
            running=false;
            try{device.close();}catch(IOException e){if(failure==null)failure=e;}
            output.clear();finished.countDown();
            if(failure!=null)failed.accept(failure);
        }
    }
}
