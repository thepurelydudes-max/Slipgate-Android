package io.farliner.slipgate;

import android.content.Context;
import android.content.res.AssetManager;
import android.os.Process;
import java.io.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.*;

final class PortCore {
    static volatile String state="Остановлено", log="", active="";
    static volatile java.lang.Process process;
    static volatile File source;
    static final AtomicBoolean ready=new AtomicBoolean();
    static String read(InputStream i)throws IOException{
        try(InputStream s=i;ByteArrayOutputStream o=new ByteArrayOutputStream()){byte[] b=new byte[8192];int n;while((n=s.read(b))!=-1)o.write(b,0,n);return o.toString("UTF-8");}
    }
    static String catalog(Context c)throws IOException{return read(c.getAssets().open("port/catalog.json"));}
    static void copy(AssetManager a,String path,File dst)throws IOException{
        String[] names=a.list(path);
        if(names!=null&&names.length>0){
            if(!dst.mkdirs()&&!dst.isDirectory())throw new IOException("mkdir "+dst);
            for(String n:names)copy(a,path+"/"+n,new File(dst,n));
        }else{
            File par=dst.getParentFile();
            if(!par.mkdirs()&&!par.isDirectory())throw new IOException("mkdir "+par);
            try(InputStream i=a.open(path);FileOutputStream o=new FileOutputStream(dst)){byte[] b=new byte[8192];int n;while((n=i.read(b))!=-1)o.write(b,0,n);}
        }
    }
    static synchronized void append(String s){log=(log+s+"\n");if(log.length()>18000)log=log.substring(log.length()-18000);}
    static String quote(String s){return "'"+s.replace("'","'\\''")+"'";}
    static synchronized void stop(){
        File f=source;if(f!=null)try{new File(f,"stop").createNewFile();}catch(IOException ignored){}
        ready.set(false);
        java.lang.Process p=process;
        if(p!=null&&p.isAlive()){
            try{if(!p.waitFor(6,TimeUnit.SECONDS)){state="Остановка ещё выполняется";return;}}catch(InterruptedException e){Thread.currentThread().interrupt();return;}
        }
        process=null;active="";state="Остановлено";
    }
    static synchronized boolean start(Context c,String id){
        if(!id.matches("[0-9]+"))return false;
        stop();
        if(process!=null&&process.isAlive()){state="Предыдущий процесс не остановился";return false;}
        log="";ready.set(false);state="Подготовка";active=id;
        try{
            JSONArray list=new JSONArray(catalog(c));boolean supported=false;
            for(int i=0;i<list.length();i++){JSONObject p=list.getJSONObject(i);if(p.getString("id").equals(id)&&p.getBoolean("compatible"))supported=true;}
            if(!supported)throw new IOException("Профиль не совместим");
            if(!java.util.Arrays.asList(android.os.Build.SUPPORTED_ABIS).contains("arm64-v8a"))throw new IOException("Требуется ARM64");
            File dir=new File(c.getFilesDir(),"slipgate-port");
            copy(c.getAssets(),"port",dir);source=dir;new File(dir,"stop").delete();
            File script=new File(c.getFilesDir(),"root-run.sh");copy(c.getAssets(),"root-run.sh",script);
            String cmd="sh "+quote(script.getAbsolutePath())+" "+quote(dir.getAbsolutePath())+" "+quote(id)+" "+Process.myPid();
            java.lang.Process p=new ProcessBuilder("su","-c",cmd).redirectErrorStream(true).start();
            process=p;
            // Do not acquire the start/stop lock in the reader, or startup will deadlock.
            Thread reader=new Thread(()->{
                try(BufferedReader r=new BufferedReader(new InputStreamReader(p.getInputStream()))){
                    String line;
                    while((line=r.readLine())!=null){
                        log=(log+line+"\n");if(log.length()>18000)log=log.substring(log.length()-18000);
                        if(line.equals("SLIPGATE_READY"))ready.set(true);
                    }
                }catch(IOException ignored){}
                ready.set(false);
                if(process==p)state="Остановлено / проверьте журнал";
            },"slipgate-root-log");
            reader.setDaemon(true);reader.start();
            long until=System.currentTimeMillis()+25000;
            while(p.isAlive()&&!ready.get()&&System.currentTimeMillis()<until)Thread.sleep(100);
            if(!ready.get()){String old=log;stop();log=old;state="Не запущено: ROOT / NFQUEUE / профиль";return false;}
            state="Запущен nfqws (IPv4, ROOT)";return true;
        }catch(Exception e){log+=e.getClass().getSimpleName()+": "+e.getMessage();stop();state="Ошибка: "+e.getClass().getSimpleName();return false;}
    }
    static JSONObject status(){
        JSONObject o=new JSONObject();try{o.put("state",state).put("active",active).put("running",ready.get()).put("log",log);}catch(JSONException ignored){}return o;
    }
}
