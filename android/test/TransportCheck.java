package cn.jingjing.ledger;
import java.net.*;
import java.io.*;
import javax.net.ssl.HttpsURLConnection;
import java.security.cert.Certificate;
import java.nio.charset.StandardCharsets;
import org.json.*;

public class TransportCheck {
    static int calls,n,status=200;
    static boolean timeout;
    static Fake last;
    static void ok(boolean value){if(!value)throw new AssertionError("transport "+(n+1));n++;}
    static final class Fake extends HttpsURLConnection {
        final ByteArrayOutputStream written=new ByteArrayOutputStream();
        boolean closed;
        Fake(URL u){super(u);}
        public String getCipherSuite(){return "test";}
        public Certificate[] getLocalCertificates(){return null;}
        public Certificate[] getServerCertificates(){return null;}
        public void connect(){}
        public boolean usingProxy(){return false;}
        public void disconnect(){closed=true;}
        public int getResponseCode()throws IOException{
            if(timeout)throw new SocketTimeoutException();
            return status;
        }
        public OutputStream getOutputStream(){return written;}
        public InputStream getInputStream(){
            String json=getRequestMethod().equals("GET")?"{\"data\":[{\"id\":\"deepseek-flash\"}]}":
              "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"{\\\"kind\\\":\\\"non_bill\\\"}\"}}]}";
            return new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
        }
    }
    public static void main(String[] args)throws Exception{
        // This JVM never opens a real socket. Reject any scheme other than the tested API.
        URL.setURLStreamHandlerFactory(protocol->new URLStreamHandler(){
            protected URLConnection openConnection(URL u){
                if(!u.getProtocol().equals("https")||!u.getHost().equals("api.deepseek.com"))throw new AssertionError();
                calls++;return last=new Fake(u);
            }
        });
        try{
            String testKey="synthetic-test-token";
            ok(Vision.supports(new DeepSeek.Call().send(testKey,null)));
            ok(last.getURL().getPath().equals("/models"));ok(last.getRequestMethod().equals("GET"));
            ok(last.written.size()==0);ok(last.closed);
            byte[] data=Vision.request(new byte[]{0,1,2});
            String reply=new DeepSeek.Call().send(testKey,data);
            ok(last.getRequestMethod().equals("POST"));ok(last.getURL().getPath().equals("/chat/completions"));
            ok(last.getRequestProperty("Authorization").equals("Bearer "+testKey));
            ok(java.util.Arrays.equals(last.written.toByteArray(),data));
            ok(!new String(data,StandardCharsets.UTF_8).contains(testKey));ok(!last.getInstanceFollowRedirects());
            ok(last.getReadTimeout()==30000);ok(last.getConnectTimeout()==10000);ok(last.closed);
            try{Vision.parse(reply,new Vision.Usage());throw new AssertionError();}catch(Vision.Problem p){ok(p.unrelated);}
            for(int code:new int[]{302,307,400,401,402,429,503}){
                status=code;int prev=calls;
                try{new DeepSeek.Call().send(testKey,data);throw new AssertionError();}
                catch(Vision.Problem p){ok(p.getMessage().equals(Vision.error(code)));ok(prev+1==calls&&last.closed);}
            }
            int prev=calls;timeout=true;
            try{new DeepSeek.Call().send(testKey,data);throw new AssertionError();}
            catch(SocketTimeoutException e){ok(calls==prev+1&&last.closed);}
            DeepSeek.Call stopped=new DeepSeek.Call();stopped.cancel();
            try{stopped.send(testKey,data);throw new AssertionError();}
            catch(InterruptedIOException e){ok(prev+1==calls);}
            System.out.println("PASS "+n+" offline transport checks");
        }finally{DeepSeek.timer.shutdownNow();}
    }
}
