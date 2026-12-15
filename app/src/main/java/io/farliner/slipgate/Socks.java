package io.farliner.slipgate;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;

final class Socks {
    static int byteIn(InputStream in)throws IOException{int b=in.read();if(b<0)throw new EOFException("SOCKS EOF");return b;}
    static void skip(InputStream in,int n)throws IOException{while(n-->0)byteIn(in);}
    static void connect(Socket s,int proxyPort,InetAddress dest,int port)throws IOException{
        handshake(s,proxyPort,dest.getAddress(),null,port);
    }
    static void connect(Socket s,int proxyPort,String host,int port)throws IOException{
        handshake(s,proxyPort,null,host,port);
    }
    private static void handshake(Socket s,int proxyPort,byte[] address,String host,int port)throws IOException{
        s.connect(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127,0,0,1}),proxyPort),3000);
        s.setSoTimeout(10000);s.setTcpNoDelay(true);
        InputStream in=s.getInputStream();OutputStream out=s.getOutputStream();
        out.write(new byte[]{5,1,0});out.flush();
        if(byteIn(in)!=5||byteIn(in)!=0)throw new IOException("SOCKS auth");
        ByteArrayOutputStream cmd=new ByteArrayOutputStream();
        cmd.write(new byte[]{5,1,0});
        if(host!=null){
            byte[] d=IDN.toASCII(host).getBytes(StandardCharsets.US_ASCII);
            if(d.length==0||d.length>255)throw new IOException("hostname length");
            cmd.write(3);cmd.write(d.length);cmd.write(d);
        }else{cmd.write(address.length==4?1:4);cmd.write(address);}
        cmd.write(port>>>8);cmd.write(port&255);out.write(cmd.toByteArray());out.flush();
        if(byteIn(in)!=5)throw new IOException("SOCKS version");int code=byteIn(in);
        if(code!=0)throw new IOException("SOCKS connect: "+code);
        if(byteIn(in)!=0)throw new IOException("SOCKS reserved");
        int kind=byteIn(in);if(kind==1)skip(in,4);else if(kind==4)skip(in,16);else if(kind==3)skip(in,byteIn(in));else throw new IOException("SOCKS address");
        skip(in,2);
    }
}
