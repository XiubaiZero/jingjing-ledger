package cn.jingjing.ledger;

import java.security.MessageDigest;
import java.util.*;
import static cn.jingjing.ledger.Book.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Pure JVM sync rules shared by Android Sync and host unit tests. */
final class SyncLogic {
    static final int BIND_OK=0, BIND_CONFIRM_MIGRATE=1, BIND_BLOCKED_QUEUE=2;

    static String summaryStatus(boolean bound,boolean enabled,boolean blocked){
        if(!bound)return "默认关闭 · 仅本机记账";
        if(!enabled)return "已暂停";
        return blocked?"已启用（同步受阻，需处理）":"已启用";
    }

    static boolean shouldSkipAutoRun(boolean enabled,boolean blocked,boolean manual,long nowMs,long nextMs){
        if(!enabled)return true;
        if(manual)return false;
        return blocked||nowMs<nextMs;
    }

    static String describeNetworkError(String className,String detail){
        String cls=className==null?"":className;
        String msg=detail==null?"":detail.toLowerCase(Locale.ROOT);
        if(cls.contains("SSLHandshake")||cls.contains("SSLPeerUnverified")
            ||cls.contains("CertPathValidator")||cls.contains("Certificate")
            ||cls.contains("SSLException")||msg.contains("cert")||msg.contains("handshake")||msg.contains("hostname")){
            return "证书校验失败（请检查 IP 证书链与有效期）";
        }
        if(msg.contains("econnrefused")||msg.contains("connection refused")||
            (cls.contains("ConnectException")&&!msg.contains("enetunreach")&&!msg.contains("ehostunreach"))){
            return "连接被拒绝（服务器 443 端口暂无监听，请检查路线 A Nginx Sidecar 是否在线）";
        }
        if(cls.contains("NoRouteToHost")||msg.contains("failed to connect")||msg.contains("enetunreach")||msg.contains("ehostunreach")){
            return "端口或网络不可达（请检查手机网络、云安全组 443 规则与容器映射）";
        }
        if(cls.contains("EOFException")||msg.contains("unexpected end of stream")||msg.contains("connection reset")){
            return "服务端直接断链（可能被 Nginx 444 拦截，请核对地址与路径）";
        }
        if(cls.contains("SocketTimeout")||cls.contains("Timeout")||msg.contains("timed out")){
            return "连接超时（请检查网络或防火墙）";
        }
        if(cls.contains("UnknownHost")||msg.contains("unable to resolve host")){
            return "域名无法解析（若用 Tailscale 请确认已开启）";
        }
        return "连接或响应异常";
    }

    static String describeThrowable(Throwable t){
        Throwable cur=t;
        for(int depth=0;cur!=null&&depth<5;depth++,cur=cur.getCause()){
            String desc=describeNetworkError(cur.getClass().getSimpleName(),cur.getMessage());
            if(!"连接或响应异常".equals(desc))return desc;
        }
        return "连接或响应异常";
    }

    static int evaluateHostSwitch(String previousAddress,String newAddress,int pendingQueueCount){
        if(previousAddress==null||previousAddress.isEmpty()||previousAddress.equals(newAddress))return BIND_OK;
        return pendingQueueCount==0?BIND_CONFIRM_MIGRATE:BIND_BLOCKED_QUEUE;
    }

    static List<Row> selectUnsynced(List<Row> rows,Set<String> trackedIds){
        ArrayList<Row> out=new ArrayList<>();
        for(Row r:rows)if(r.state==LIVE&&!trackedIds.contains(r.id))out.add(r);
        out.sort((a,b)->{
            int ra=a.type==REFUND?1:0,rb=b.type==REFUND?1:0;
            if(ra!=rb)return Integer.compare(ra,rb);
            int d=a.day.compareTo(b.day);
            if(d!=0)return d;
            return a.id.compareTo(b.id);
        });
        return out;
    }

    static boolean wasSynced(String mirrorOp){
        return "upsert".equals(mirrorOp)||"void".equals(mirrorOp);
    }

    static boolean defaultShare(int rev,int state,String mirrorOp,boolean restoring){
        if(rev==0||state==WAIT||state==DRAFT)return true;
        if("upsert".equals(mirrorOp))return true;
        return restoring&&"void".equals(mirrorOp);
    }

    static String sha256(String text)throws Exception{
        byte[] b=MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8));
        StringBuilder s=new StringBuilder(64);
        for(byte x:b)s.append(Integer.toHexString(256+(x&255)).substring(1));
        return s.toString();
    }

    static String entryDigest(String platform,String kind,long amountFen,String transactionDate,int category,String parent)throws Exception{
        return sha256(platform+"|"+kind+"|"+amountFen+"|"+transactionDate+"|"+category+"|"+parent);
    }

    static String mirrorLine(String id,int rev,String op,String digest){
        return id+"|"+rev+"|"+op+"|"+digest;
    }

    static String globalDigest(Map<String,String> localLines)throws Exception{
        TreeMap<String,String> sorted=new TreeMap<>(localLines);
        return sha256(String.join("\n",sorted.values()));
    }

    static final class SyncItem {
        final String id,op;
        final boolean isRefund,kindKnown;
        final long firstRemovalSeq;
        SyncItem(String id,String op,boolean isRefund,boolean kindKnown,long firstRemovalSeq){
            this.id=id;this.op=op;this.isRefund=isRefund;this.kindKnown=kindKnown;this.firstRemovalSeq=firstRemovalSeq;
        }
        int tier(){
            if("upsert".equals(op))return isRefund?4:3;
            if(kindKnown)return isRefund?0:2;
            return 1;
        }
    }

    static List<String> orderMissing(List<SyncItem> items){
        ArrayList<SyncItem> copy=new ArrayList<>(items);
        copy.sort((a,b)->{
            int t=Integer.compare(a.tier(),b.tier());
            if(t!=0)return t;
            if(a.tier()==1){
                int s=Long.compare(a.firstRemovalSeq,b.firstRemovalSeq);
                if(s!=0)return s;
            }
            return a.id.compareTo(b.id);
        });
        ArrayList<String> out=new ArrayList<>(copy.size());
        for(SyncItem item:copy)out.add(item.id);
        return out;
    }

    static final class ManifestDiff {
        final Set<String> missing;
        final String conflict;
        ManifestDiff(Set<String> missing,String conflict){
            this.missing=missing;this.conflict=conflict;
        }
    }

    static ManifestDiff diffManifest(Map<String,String> localLines,List<String> remoteRows){
        Set<String> missing=new LinkedHashSet<>(localLines.keySet());
        for(String v:remoteRows){
            String[] seg=v.split("\\|");
            if(seg.length<2)return new ManifestDiff(Collections.emptySet(),"副本记录格式异常");
            String l=localLines.get(seg[0]);
            if(l==null)return new ManifestDiff(Collections.emptySet(),"副本有未知或冲突记录，暂停核查");
            String[] localSeg=l.split("\\|");
            if(!v.equals(l)&&Integer.parseInt(seg[1])>=Integer.parseInt(localSeg[1])){
                return new ManifestDiff(Collections.emptySet(),"副本有未知或冲突记录，暂停核查");
            }
            if(v.equals(l))missing.remove(seg[0]);
        }
        return new ManifestDiff(missing,null);
    }
}
