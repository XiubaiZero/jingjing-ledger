package cn.jingjing.ledger;

final class Logic {
    static double cpu(long dt,long cpu){return dt<=0||cpu<0?-1:100.0*cpu/dt;}
    static boolean rapid(long last,long now){return last>0&&now>=last&&now-last<900;}
    static String duration(long ms){
        long s=Math.max(0,ms/1000);
        return String.format(java.util.Locale.ROOT,"%02d:%02d:%02d",s/3600,s/60%60,s%60);
    }
    static String prepend(String line,String old,int cap,boolean unique){
        StringBuilder out=new StringBuilder(line);int n=1;
        for(String row:old.split("\n")){
            if(n>=cap)break;
            if(row.isEmpty()||(unique&&row.equals(line)))continue;
            out.append('\n').append(row);n++;
        }
        return out.toString();
    }
    static String fingerprint(java.io.InputStream in,java.util.function.BooleanSupplier cancelled)throws Exception{
        java.security.MessageDigest digest=java.security.MessageDigest.getInstance("SHA-256");
        byte[] data=new byte[32768];int count=0;
        while(!cancelled.getAsBoolean()){
            int read=in.read(data);
            if(read<0)return count==0?"":java.util.Base64.getEncoder().encodeToString(digest.digest());
            if(read==0||read>32*1024*1024-count)return "";
            digest.update(data,0,read);count+=read;
        }
        return "";
    }
    static boolean seen(String list,String code){
        return !code.isEmpty()&&("\n"+list+"\n").contains("\n"+code+"\n");
    }
    static String battery(int n){return n<0||n>100?"未知":n+"%";}
    static String rate(int ok,int failed){
        return ok+failed==0?"—":String.format(java.util.Locale.ROOT,"%.1f%%",ok*100.0/(ok+failed));
    }
    static long delta(long a,long b){return Math.max(0,b-a);}
    static long mean(long sum,int count){return count<=0?-1:sum/count;}
    static String millis(long n){return n<0?"—":n+" ms";}
    static final int TAP=1,HOLD=2,DRAG=3,UP=4,DOWN=5,IGNORE=0;
    static final int WAIT=300,LONG=500;
    static int action(float dx,float dy,long ms,boolean moved,boolean dragged){
        if(dragged)return DRAG;
        if(!moved)return ms>=LONG?HOLD:TAP;
        if(ms<LONG && Math.abs(dy)>=48 && Math.abs(dy)>1.35f*Math.abs(dx))return dy<0?UP:DOWN;
        return IGNORE;
    }
    static boolean two(long first,long second){
        return first>0 && second>=first && second-first<=WAIT;
    }
    static int clamp(int x,int min,int max){return Math.max(min,Math.min(max,x));}
    static int edge(int x,int width,int size,int margin){
        return x+size/2<width/2?margin:Math.max(margin,width-size-margin);
    }

    static final long LIMIT=15000;
    static boolean recent(long tap,long changed){
        return changed>0 && changed<=tap && tap-changed<=LIMIT;
    }
    static String compact(String s){
        if(s==null)return "";
        return s.trim().toLowerCase(java.util.Locale.ROOT).replace(" ","").replace("_","").replace("-","");
    }
    static boolean folder(String name){
        switch(compact(name)){
            case "screenshots":case "screenshot":case "screencaptures":case "screencapture":
            case "截屏":case "截圖":case "截图":case "屏幕截图":case "屏幕截屏":
            case "屏幕截圖":case "螢幕截圖":case "屏幕快照":case "螢幕快照":case "系统截图":
            case "截屏与录屏":case "截屏录屏":case "截图与录屏":return true;
            default:return false;
        }
    }
    static boolean image(String name,String type,long size){
        if(name==null||name.isEmpty()||name.startsWith(".")||size==0)return false;
        if(type!=null&&!type.startsWith("image/")&&!type.equals("application/octet-stream"))return false;
        int dot=name.lastIndexOf('.');
        if(dot<1)return false;
        switch(name.substring(dot+1).toLowerCase(java.util.Locale.ROOT)){
            case "jpeg":case "jpg":case "png":case "webp":case "heic":case "heif":case "avif":break;
            default:return false;
        }
        String base=compact(name.substring(0,dot));
        return base.startsWith("screenshot")||base.startsWith("screencapture")
            ||base.startsWith("截屏")||base.startsWith("截图")||base.startsWith("屏幕截图")
            ||base.startsWith("屏幕截屏")||base.startsWith("螢幕截圖")||base.startsWith("截圖")
            ||base.startsWith("屏幕快照")||base.startsWith("屏幕截圖");
    }
    static boolean matches(long tap,long changed,String name,String type,long size){
        return recent(tap,changed) && image(name,type,size);
    }
    static boolean alive(long until,long now){return until==0 || until>now;}
    static boolean validRect(int left,int top,int right,int bottom,int w,int h){
        return left>=0 && top>=0 && right<=w && bottom<=h && right-left>=32 && bottom-top>=32;
    }
}
