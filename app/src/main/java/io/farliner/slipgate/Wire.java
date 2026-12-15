package io.farliner.slipgate;

import java.util.Arrays;

/** Minimal IPv4 packet codec. No native libraries. */
final class Wire {
    static int u8(byte[] b,int p){return b[p]&255;}
    static int u16(byte[] b,int p){return u8(b,p)*256+u8(b,p+1);}
    static int i32(byte[] b,int p){return (u16(b,p)<<16)|u16(b,p+2);}
    static void w16(byte[] b,int p,int n){b[p]=(byte)(n>>>8);b[p+1]=(byte)n;}
    static void w32(byte[] b,int p,int n){w16(b,p,n>>>16);w16(b,p+2,n);}
    static int address(String s){
        String[] parts=s.trim().split("\\.",-1);
        if(parts.length!=4)throw new IllegalArgumentException("Expected IPv4: "+s);
        int n=0;
        for(String v:parts){if(!v.matches("[0-9]{1,3}"))throw new IllegalArgumentException("IPv4: "+s);int x=Integer.parseInt(v);if(x>255)throw new IllegalArgumentException("IPv4: "+s);n=(n<<8)|x;}
        return n;
    }
    static byte[] addr(int n){byte[] b=new byte[4];w32(b,0,n);return b;}
    static String ip(int a){return ((a>>>24)&255)+"."+((a>>>16)&255)+"."+((a>>>8)&255)+"."+(a&255);}
    static int sum(byte[] b,int p,int n,int s){for(int i=0;i<n;i+=2)s+=(u8(b,p+i)<<8)|(i+1<n?u8(b,p+i+1):0);return s;}
    static int finish(int s){while((s>>>16)!=0)s=(s&65535)+(s>>>16);return (~s)&65535;}
    static int pseudo(int s,int d,int proto,int len){return (s>>>16)+(s&65535)+(d>>>16)+(d&65535)+proto+len;}
    static final class Packet {
        final int src,dst,sp,dp,proto,seq,ack,flags,win;
        final byte[] data;
        Packet(byte[] b,int n){
            if(n<20||(u8(b,0)>>>4)!=4)throw new IllegalArgumentException("IPv4 only");
            int h=(u8(b,0)&15)*4,total=u16(b,2);
            if(h<20||total>n||total<h||(u16(b,6)&0x3fff)!=0)throw new IllegalArgumentException("IP length/fragment");
            src=i32(b,12);dst=i32(b,16);proto=u8(b,9);
            if(total<h+8)throw new IllegalArgumentException("short transport");
            sp=u16(b,h);dp=u16(b,h+2);
            if(proto==6){if(total<h+20)throw new IllegalArgumentException("short TCP");int t=(u8(b,h+12)>>>4)*4;if(t<20||h+t>total)throw new IllegalArgumentException("TCP length");seq=i32(b,h+4);ack=i32(b,h+8);flags=u8(b,h+13);win=u16(b,h+14);data=Arrays.copyOfRange(b,h+t,total);}
            else if(proto==17){int u=u16(b,h+4);if(u<8||h+u>total)throw new IllegalArgumentException("UDP length");seq=ack=flags=win=0;data=Arrays.copyOfRange(b,h+8,h+u);}
            else throw new IllegalArgumentException("unsupported protocol");
        }
        String key(){return proto+":"+src+":"+sp+":"+dst+":"+dp;}
    }
    static byte[] base(int s,int d,int p,int n){
        byte[] b=new byte[20+n];b[0]=0x45;w16(b,2,b.length);w16(b,6,0x4000);b[8]=64;b[9]=(byte)p;w32(b,12,s);w32(b,16,d);w16(b,10,finish(sum(b,0,20,0)));return b;
    }
    static byte[] udp(int s,int d,int sp,int dp,byte[] data){
        int n=8+data.length;byte[] b=base(s,d,17,n);w16(b,20,sp);w16(b,22,dp);w16(b,24,n);System.arraycopy(data,0,b,28,data.length);int c=finish(sum(b,20,n,pseudo(s,d,17,n)));w16(b,26,c==0?65535:c);return b;
    }
    static byte[] tcp(int s,int d,int sp,int dp,int seq,int ack,int flags,int window,byte[] data){
        int h=(flags&2)!=0?24:20,n=h+data.length;byte[] b=base(s,d,6,n);w16(b,20,sp);w16(b,22,dp);w32(b,24,seq);w32(b,28,ack);b[32]=(byte)((h/4)<<4);b[33]=(byte)flags;w16(b,34,window);
        if(h==24){b[40]=2;b[41]=4;w16(b,42,1200);}
        System.arraycopy(data,0,b,20+h,data.length);w16(b,36,finish(sum(b,20,n,pseudo(s,d,6,n))));return b;
    }
}
