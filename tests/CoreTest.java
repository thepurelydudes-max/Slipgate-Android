package io.farliner.slipgate;
import java.io.*;
import java.util.*;
public class CoreTest{
    static void ok(boolean b){if(!b)throw new AssertionError();}
    static byte[] query(String d,int type)throws Exception{ByteArrayOutputStream o=new ByteArrayOutputStream();o.write(new byte[]{1,2,1,0,0,1,0,0,0,0,0,0});for(String s:d.split("\\.")){o.write(s.length());o.write(s.getBytes("US-ASCII"));}o.write(new byte[]{0,0,(byte)type,0,1});return o.toByteArray();}
    static byte[] hello(String name)throws Exception{
        byte[] h=name.getBytes("US-ASCII");ByteArrayOutputStream body=new ByteArrayOutputStream();body.write(new byte[]{3,3});body.write(new byte[32]);body.write(new byte[]{0,0,2,0x13,1,1,0});
        int n=h.length;body.write(new byte[]{0,(byte)(9+n),0,0,0,(byte)(5+n),0,(byte)(3+n),0,0,(byte)n});body.write(h);
        byte[] b=body.toByteArray();ByteArrayOutputStream r=new ByteArrayOutputStream();r.write(new byte[]{22,3,1,0,(byte)(b.length+4),1,0,0,(byte)b.length});r.write(b);return r.toByteArray();}
    public static void main(String[] args)throws Exception{
        int a=Wire.address("10.77.0.1"),b=Wire.address("1.1.1.1");ok(Wire.ip(a).equals("10.77.0.1"));byte[] d={1,2,3};
        byte[] u=Wire.udp(a,b,5000,53,d);Wire.Packet p=new Wire.Packet(u,u.length);ok(p.src==a&&p.dp==53&&Arrays.equals(p.data,d));ok(Wire.finish(Wire.sum(u,0,20,0))==0);ok(Wire.finish(Wire.sum(u,20,u.length-20,Wire.pseudo(a,b,17,u.length-20)))==0);
        byte[] t=Wire.tcp(a,b,5000,443,-2,7,18,32768,d);p=new Wire.Packet(t,t.length);ok(p.seq==-2&&p.ack==7&&p.flags==18&&Arrays.equals(p.data,d));ok(Wire.finish(Wire.sum(t,20,t.length-20,Wire.pseudo(a,b,6,t.length-20)))==0);
        Policy x=new Policy("split example.com\ndirect safe.example.com\nhost example.com 1.2.3.4");
        ok(x.split("a.example.com")&&!x.split("safe.example.com")&&!x.split("badexample.com"));byte[] q=query("a.example.com",1),ans=x.dns(q);ok(ans!=null&&Wire.i32(ans,ans.length-4)==Wire.address("1.2.3.4"));ok(x.dns(query("safe.example.com",1))==null);ok(Wire.u16(x.dns(query("example.com",28)),6)==0);
        byte[] h=hello("example.com");Tls.Hello hi=Tls.hello(h);ok(hi!=null&&hi.host.equals("example.com"));byte[] f=Tls.fragment(h,x);ok(f.length==h.length+5);ByteArrayOutputStream joined=new ByteArrayOutputStream();joined.write(f,5,Wire.u16(f,3));int k=5+Wire.u16(f,3);joined.write(f,k+5,Wire.u16(f,k+3));ok(Arrays.equals(joined.toByteArray(),Arrays.copyOfRange(h,5,h.length)));ok(Tls.fragment(hello("other.com"),x).length==hello("other.com").length);
        System.out.println("Core tests passed: IPv4/TCP/UDP, checksums, policies, DNS, TLS record reconstruction");
    }
}
