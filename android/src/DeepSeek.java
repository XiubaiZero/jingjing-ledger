package cn.jingjing.ledger;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import javax.net.ssl.HttpsURLConnection;

final class DeepSeek {
    static final String BASE="https://api.deepseek.com";
    static final ScheduledThreadPoolExecutor timer=new ScheduledThreadPoolExecutor(1);
    static {timer.setRemoveOnCancelPolicy(true);}
    static final class Call {
        volatile boolean cancelled;
        volatile boolean expired,uploaded;
        volatile HttpsURLConnection channel;
        void cancel(){
            cancelled=true;
            HttpsURLConnection conn=channel;
            if(conn!=null)new Thread(conn::disconnect,"stop-deepseek").start();
        }
        void active()throws IOException{
            if(cancelled)throw new InterruptedIOException();
        }
        String send(String key,byte[] body)throws Exception{
            active();
            HttpsURLConnection c=(HttpsURLConnection)new URL(BASE+(body==null?"/models":"/chat/completions")).openConnection();
            channel=c;
            ScheduledFuture<?> deadline=timer.schedule(()->{expired=true;cancel();},30,TimeUnit.SECONDS);
            try{
                active();
                c.setInstanceFollowRedirects(false);c.setUseCaches(false);
                c.setConnectTimeout(10000);c.setReadTimeout(30000);
                c.setRequestProperty("Authorization","Bearer "+key);
                c.setRequestProperty("Accept","application/json");
                c.setRequestProperty("Connection","close");
                if(body!=null){
                    c.setRequestMethod("POST");c.setDoOutput(true);
                    c.setRequestProperty("Content-Type","application/json; charset=utf-8");
                    c.setFixedLengthStreamingMode(body.length);
                    active();
                    try(OutputStream stream=c.getOutputStream()){
                        active();stream.write(body);stream.flush();uploaded=true;
                    }
                }
                active();int status=c.getResponseCode();
                if(status!=200)throw new Vision.Problem(Vision.error(status),false);
                try(InputStream input=c.getInputStream()){
                    ByteArrayOutputStream buf=new ByteArrayOutputStream();
                    int n;byte[] chunk=new byte[8192];
                    while((n=input.read(chunk))!=-1){
                        active();if(buf.size()+n>512*1024)throw new IOException();
                        buf.write(chunk,0,n);
                    }
                    active();return new String(buf.toByteArray(),StandardCharsets.UTF_8);
                }
            }finally{deadline.cancel(false);channel=null;c.disconnect();}
        }
    }
    static String message(Exception e,Call call){
        if(call.expired||e instanceof SocketTimeoutException)return "连接超时，已停止等待";
        if(call.cancelled)return "已停止识别";
        if(e instanceof Vision.Problem)return e.getMessage();
        if(e instanceof javax.net.ssl.SSLException)return "安全连接失败，请检查网络及系统时间";
        if(e instanceof IOException)return "无法完成网络请求，请检查网络";
        if(e instanceof org.json.JSONException)return "模型未返回约定的 JSON，未入账";
        return "请求未完成，请检查密钥和本机配置";
    }
}
