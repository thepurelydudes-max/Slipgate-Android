package io.farliner.slipgate;

import java.util.*;
import java.nio.charset.StandardCharsets;

final class Policy {
    static final String DEFAULT="split youtube.com\nsplit googlevideo.com\nsplit discord.com\nsplit tiktok.com\nsplit tiktokcdn.com\nsplit chatgpt.com\nsplit openai.com";
    final Set<String> split=new LinkedHashSet<>();
    final Map<String,Integer> hosts=new LinkedHashMap<>();
    final Set<String> direct=new LinkedHashSet<>();
    static String domain(String s){
        String d=s.toLowerCase(Locale.ROOT);
        if(d.endsWith("."))d=d.substring(0,d.length()-1);
        if(d.length()>253||!d.matches("[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?")||d.contains(".."))throw new IllegalArgumentException("Domain: "+s);
        for(String label:d.split("\\."))if(label.length()>63||label.startsWith("-")||label.endsWith("-"))throw new IllegalArgumentException("Domain: "+s);
        return d;
    }
    Policy(String config){
        int line=0;
        for(String raw:config.split("\\r?\\n")){
            line++;String s=raw.split("#",2)[0].trim();if(s.isEmpty())continue;
            String[] p=s.split("\\s+");
            try{
                if(p.length==2&&p[0].equals("split"))split.add(domain(p[1]));
                else if(p.length==2&&p[0].equals("direct"))direct.add(domain(p[1]));
                else if(p.length==3&&p[0].equals("host"))hosts.put(domain(p[1]),Wire.address(p[2]));
                else throw new IllegalArgumentException("Expected split/direct/host");
            }catch(RuntimeException e){throw new IllegalArgumentException("Строка "+line+": "+e.getMessage());}
        }
    }
    static boolean matches(String name,String suffix){return name.equals(suffix)||name.endsWith("."+suffix);}
    boolean split(String name){if(name==null)return false;for(String d:direct)if(matches(name,d))return false;for(String d:split)if(matches(name,d))return true;return false;}
    Integer host(String name){for(String d:direct)if(matches(name,d))return null;Integer a=null;int best=-1;for(Map.Entry<String,Integer> e:hosts.entrySet())if(matches(name,e.getKey())&&e.getKey().length()>best){a=e.getValue();best=e.getKey().length();}return a;}
    /** Null means forward to the configured resolver. */
    byte[] dns(byte[] q){
        try{
            if(q.length<17||Wire.u16(q,4)!=1||(Wire.u16(q,2)&0xf800)!=0)return null;
            int p=12;StringBuilder name=new StringBuilder();
            while(true){int n=Wire.u8(q,p++);if(n==0)break;if(n>63||p+n>q.length)return null;if(name.length()>0)name.append('.');name.append(new String(q,p,n,StandardCharsets.US_ASCII));p+=n;}
            if(p+4>q.length)return null;
            int type=Wire.u16(q,p),cl=Wire.u16(q,p+2);p+=4;
            Integer ip=host(domain(name.toString()));
            if(ip==null||cl!=1||(type!=1&&type!=28))return null;
            byte[] out=Arrays.copyOf(q,p+(type==1?16:0));
            Wire.w16(out,2,0x8080|(Wire.u16(q,2)&0x0100));Wire.w16(out,6,type==1?1:0);Wire.w16(out,8,0);Wire.w16(out,10,0);
            if(type==1){Wire.w16(out,p,0xc00c);Wire.w16(out,p+2,1);Wire.w16(out,p+4,1);Wire.w32(out,p+6,60);Wire.w16(out,p+10,4);Wire.w32(out,p+12,ip);}
            return out;
        }catch(RuntimeException ex){return null;}
    }
}
