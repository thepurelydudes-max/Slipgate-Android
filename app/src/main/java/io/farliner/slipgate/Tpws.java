package io.farliner.slipgate;
import android.content.Context;
import android.content.res.AssetManager;
import android.os.Build;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.json.*;

final class Tpws implements Closeable {
    static volatile String lastLog="";
    static final String DEFAULT_EXTRA="tiktok.com\ntiktokcdn.com\nchatgpt.com\nopenai.com";
    volatile java.lang.Process process;
    volatile int port;
    static String read(InputStream i)throws IOException{
        try(InputStream s=i;ByteArrayOutputStream o=new ByteArrayOutputStream()){byte[] b=new byte[8192];int n;while((n=s.read(b))!=-1)o.write(b,0,n);return o.toString("UTF-8");}
    }
    static String catalog(Context c)throws IOException{return read(c.getAssets().open("port/catalog.json"));}
    static void copy(AssetManager a,String path,File dst)throws IOException{
        File parent=dst.getParentFile();if(!parent.mkdirs()&&!parent.isDirectory())throw new IOException("mkdir failed");
        try(InputStream i=a.open(path);FileOutputStream o=new FileOutputStream(dst)){byte[] b=new byte[8192];int n;while((n=i.read(b))!=-1)o.write(b,0,n);}
    }
    static synchronized void log(String s){lastLog+=s+"\n";if(lastLog.length()>16000)lastLog=lastLog.substring(lastLog.length()-16000);}
    boolean alive(){java.lang.Process p=process;return p!=null&&p.isAlive();}
    synchronized void start(Context c,String id,boolean onlyListed,String extra,String excludes)throws Exception{
        close();
        if(!Arrays.asList(Build.SUPPORTED_ABIS).contains("arm64-v8a"))throw new IOException("Требуется ARM64");
        File exe=new File(c.getApplicationInfo().nativeLibraryDir,"libtpws.so");
        if(!exe.isFile()||!exe.canExecute())throw new IOException("tpws не извлечён или не исполняемый: "+exe);
        JSONArray cat=new JSONArray(catalog(c));JSONObject chosen=null;
        for(int i=0;i<cat.length();i++){JSONObject p=cat.getJSONObject(i);if(p.getString("id").equals(id))chosen=p;}
        if(chosen==null)throw new IOException("Неизвестный профиль");
        // Separate directory per engine instance, to avoid races between strategy test and VPN.
        File dir=new File(c.getCacheDir(),"tpws-"+UUID.randomUUID());if(!dir.mkdirs())throw new IOException("cache mkdir");work=dir;
        for(String name:new String[]{"list-general.txt","list-google.txt","list-exclude.txt"})copy(c.getAssets(),"port/lists/"+name,new File(dir,name));
        writeDomains(new File(dir,"user.txt"),extra);writeDomains(new File(dir,"exclude-user.txt"),excludes);
        try(ServerSocket reserve=new ServerSocket(0,1,InetAddress.getByAddress(new byte[]{127,0,0,1}))){port=reserve.getLocalPort();}
        ArrayList<String> cmd=new ArrayList<>(Arrays.asList(exe.getAbsolutePath(),"--socks","--bind-addr=127.0.0.1","--port="+port,"--maxconn=256","--ipcache-hostname=1"));
        if(onlyListed){
            cmd.add("--hostlist="+new File(dir,"list-general.txt"));cmd.add("--hostlist="+new File(dir,"list-google.txt"));
            if(new File(dir,"user.txt").length()>0)cmd.add("--hostlist="+new File(dir,"user.txt"));
        }
        cmd.add("--hostlist-exclude="+new File(dir,"list-exclude.txt"));if(new File(dir,"exclude-user.txt").length()>0)cmd.add("--hostlist-exclude="+new File(dir,"exclude-user.txt"));
        JSONArray args=chosen.getJSONArray("args");for(int i=0;i<args.length();i++)cmd.add(args.getString(i));
        ArrayList<String> dry=new ArrayList<>(cmd);dry.add("--dry-run");
        java.lang.Process validation=new ProcessBuilder(dry).redirectErrorStream(true).start();
        StringBuffer validationOutput=new StringBuffer();
        Thread drainer=new Thread(()->{
            try(BufferedReader r=new BufferedReader(new InputStreamReader(validation.getInputStream()))){
                String s;while((s=r.readLine())!=null){if(validationOutput.length()<12000)validationOutput.append(s).append('\n');}
            }catch(IOException ignored){}
        },"tpws-dry-log");drainer.setDaemon(true);drainer.start();
        try{
            if(!validation.waitFor(5,TimeUnit.SECONDS))throw new IOException("tpws dry-run timeout");
            drainer.join(500);
        }finally{if(validation.isAlive())validation.destroyForcibly();}
        String validationLog=validationOutput.toString();if(validation.exitValue()!=0)throw new IOException("tpws: "+validationLog);
        log("Starting "+id+" · "+(onlyListed?"Slipgate hostlists":"all hosts")+" · exclusions enabled");
        process=new ProcessBuilder(cmd).redirectErrorStream(true).start();java.lang.Process p=process;
        Thread reader=new Thread(()->{
            try(BufferedReader r=new BufferedReader(new InputStreamReader(p.getInputStream()))){String s;while((s=r.readLine())!=null)log(s);}catch(IOException ignored){}
        },"tpws-log");reader.setDaemon(true);reader.start();
        long until=System.currentTimeMillis()+4000;
        while(p.isAlive()&&System.currentTimeMillis()<until){
            try(Socket test=new Socket()){
                test.connect(new InetSocketAddress("127.0.0.1",port),200);test.setSoTimeout(500);
                test.getOutputStream().write(new byte[]{5,1,0});test.getOutputStream().flush();
                if(Socks.byteIn(test.getInputStream())==5&&Socks.byteIn(test.getInputStream())==0){log("tpws SOCKS5 ready, profile "+id);return;}
            }catch(IOException ignored){}
            Thread.sleep(100);
        }
        close();throw new IOException("tpws не открыл SOCKS5; "+lastLog);
    }
    private File work;
    static void writeDomains(File f,String raw)throws IOException{
        try(PrintWriter w=new PrintWriter(new OutputStreamWriter(new FileOutputStream(f),java.nio.charset.StandardCharsets.UTF_8))){
            for(String s:raw.split("\\r?\\n")){s=s.trim();if(s.isEmpty()||s.startsWith("#"))continue;w.println(Policy.domain(s));}
        }
    }
    @Override public synchronized void close(){
        java.lang.Process p=process;process=null;
        if(p!=null){p.destroy();try{if(!p.waitFor(1,TimeUnit.SECONDS))p.destroyForcibly();}catch(InterruptedException e){Thread.currentThread().interrupt();p.destroyForcibly();}}
        if(work!=null){File[] ff=work.listFiles();if(ff!=null)for(File f:ff)f.delete();work.delete();work=null;}
    }
}
