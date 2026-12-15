package io.farliner.slipgate;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

final class Tls {
    static final class Hello {final String host;final int cut,end;Hello(String h,int c,int e){host=h;cut=c;end=e;}}
    /** Parse SNI from a complete, plaintext, first TLS ClientHello record. */
    static Hello hello(byte[] b){
        try{
            if(b.length<9||Wire.u8(b,0)!=22||Wire.u8(b,1)!=3||Wire.u8(b,5)!=1)return null;
            int end=5+Wire.u16(b,3),hs=9+(Wire.u8(b,6)<<16)+Wire.u16(b,7);
            if(end>b.length||hs>end||hs<43)return null;
            int p=43;p+=1+Wire.u8(b,p);p+=2+Wire.u16(b,p);p+=1+Wire.u8(b,p);
            int extensionsEnd=p+2+Wire.u16(b,p);p+=2;if(extensionsEnd>hs)return null;
            while(p+4<=extensionsEnd){int type=Wire.u16(b,p),n=Wire.u16(b,p+2);p+=4;int next=p+n;if(next>extensionsEnd)return null;
                if(type==0&&n>=5){int e=p+2+Wire.u16(b,p);p+=2;if(e>next)return null;
                    while(p+3<=e){int kind=Wire.u8(b,p),len=Wire.u16(b,p+1);p+=3;if(p+len>e)return null;if(kind==0&&len>1){String host=new String(b,p,len,StandardCharsets.US_ASCII).toLowerCase(Locale.ROOT);return new Hello(Policy.domain(host),p+1,end);}p+=len;}
                }
                p=next;
            }
        }catch(RuntimeException ignored){}
        return null;
    }
    /** Preserve handshake bytes, splitting the TLS record at the first SNI character. */
    static byte[] fragment(byte[] b,Policy rules){
        Hello h=hello(b);if(h==null||!rules.split(h.host)||h.cut<=5||h.cut>=h.end)return b;
        byte[] o=new byte[b.length+5];
        System.arraycopy(b,0,o,0,h.cut);Wire.w16(o,3,h.cut-5);
        System.arraycopy(b,0,o,h.cut,3);Wire.w16(o,h.cut+3,h.end-h.cut);
        System.arraycopy(b,h.cut,o,h.cut+5,b.length-h.cut);return o;
    }
}
