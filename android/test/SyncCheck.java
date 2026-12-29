package cn.jingjing.ledger;

import java.util.*;
import static cn.jingjing.ledger.Book.*;
import static cn.jingjing.ledger.SyncLogic.*;

public class SyncCheck {
    static int n;
    static void ok(boolean yes){if(!yes)throw new AssertionError("4E sync check "+(n+1));n++;}

    static final class MockServer {
        final Map<String,String> events=new HashMap<>();
        final Map<String,String> lines=new TreeMap<>();
        final Map<String,Integer> revs=new HashMap<>();
        final Map<String,String> ops=new HashMap<>();
        final Map<String,String> kinds=new HashMap<>();
        final Map<String,String> parents=new HashMap<>();
        final Map<String,Long> amounts=new HashMap<>();
        int commits;

        String submit(String eventId,String entryId,int rev,String op,String kind,String parent,long amount,String line){
            String hash=entryId+"|"+rev+"|"+op+"|"+line;
            if(events.containsKey(eventId)){
                if(!events.get(eventId).equals(hash))throw new IllegalStateException("409 event mismatch");
                return "committed";
            }
            Integer oldRev=revs.get(entryId);
            if(oldRev!=null&&oldRev>=rev&&!line.equals(lines.get(entryId)))throw new IllegalStateException("409 rev conflict");
            if("upsert".equals(op)&&"refund".equals(kind)){
                if(!"upsert".equals(ops.get(parent))||!"expense".equals(kinds.get(parent)))
                    throw new IllegalStateException("409 missing parent");
            }
            if(!"upsert".equals(op)){
                for(Map.Entry<String,String> e:ops.entrySet()){
                    if("upsert".equals(e.getValue())&&"refund".equals(kinds.get(e.getKey()))&&entryId.equals(parents.get(e.getKey())))
                        throw new IllegalStateException("409 active refund blocks parent removal");
                }
            }
            events.put(eventId,hash);
            revs.put(entryId,rev);
            ops.put(entryId,op);
            lines.put(entryId,line);
            if("upsert".equals(op)){
                kinds.put(entryId,kind);parents.put(entryId,parent);amounts.put(entryId,amount);
            }else{
                kinds.remove(entryId);parents.remove(entryId);amounts.remove(entryId);
            }
            commits++;
            return "committed";
        }
    }

    public static void main(String[] args)throws Exception{
        // 1. A-01: defaultShare & wasSynced rules
        ok(wasSynced("upsert"));
        ok(wasSynced("void"));
        ok(!wasSynced("delete"));
        ok(!wasSynced(""));
        ok(!wasSynced(null));

        // New / draft / wait default checked
        ok(defaultShare(0,LIVE,"",false));
        ok(defaultShare(1,DRAFT,"",false));
        ok(defaultShare(1,WAIT,"",false));
        // Currently synced LIVE record default checked
        ok(defaultShare(2,LIVE,"upsert",false));
        // Never synced local LIVE record default unchecked
        ok(!defaultShare(2,LIVE,"",false));
        // Explicitly local-only (deleted copy) LIVE record default unchecked
        ok(!defaultShare(2,LIVE,"delete",false));
        // Voided synced record being restored -> default checked!
        ok(defaultShare(2,LIVE,"void",true));
        // Voided never-synced record being restored -> default unchecked!
        ok(!defaultShare(2,LIVE,"",true));
        // Voided record whose copy was already deleted (local-only) -> default unchecked!
        ok(!defaultShare(2,LIVE,"delete",true));
        // Previously restored with checkbox unchecked (now LIVE edit, mirror still void) -> unchecked!
        ok(!defaultShare(3,LIVE,"void",false));

        // 2. A-03: orderMissing rules
        // 2a. Upsert: expense before refund
        List<String> upOrder=orderMissing(Arrays.asList(
            new SyncItem("r1","upsert",true,true,Long.MAX_VALUE),
            new SyncItem("e1","upsert",false,true,Long.MAX_VALUE)
        ));
        ok(upOrder.equals(Arrays.asList("e1","r1")));

        // 2b. Void: refund void BEFORE parent expense void
        List<String> voidOrder=orderMissing(Arrays.asList(
            new SyncItem("e1","void",false,true,Long.MAX_VALUE),
            new SyncItem("r1","void",true,true,Long.MAX_VALUE)
        ));
        ok(voidOrder.equals(Arrays.asList("r1","e1")));

        // 2c. Permanently deleted refund & parent expense (not in entries): ordered by firstRemovalSeq
        List<String> delOrder=orderMissing(Arrays.asList(
            new SyncItem("e1","delete",false,false,12L),
            new SyncItem("r1","delete",false,false,10L)
        ));
        ok(delOrder.equals(Arrays.asList("r1","e1")));

        // 2d. Mixed: void old refund -> delete old unknown -> void old expense -> upsert expense -> upsert new refund
        List<String> mixed=orderMissing(Arrays.asList(
            new SyncItem("r_new","upsert",true,true,Long.MAX_VALUE),
            new SyncItem("e_new","upsert",false,true,Long.MAX_VALUE),
            new SyncItem("e_void","void",false,true,Long.MAX_VALUE),
            new SyncItem("u_del2","delete",false,false,20L),
            new SyncItem("u_del1","delete",false,false,15L),
            new SyncItem("r_void","void",true,true,Long.MAX_VALUE)
        ));
        ok(mixed.equals(Arrays.asList("r_void","u_del1","u_del2","e_void","e_new","r_new")));

        // 3. Server replay with void refund + void parent succeeds with 0 conflicts
        MockServer srv=new MockServer();
        String eLine1=mirrorLine("e1",1,"upsert",entryDigest("wechat","expense",1850,"2026-12-21",0,""));
        String rLine1=mirrorLine("r1",1,"upsert",entryDigest("wechat","refund",500,"2026-12-21",0,"e1"));
        srv.submit("ev1","e1",1,"upsert","expense","",1850,eLine1);
        srv.submit("ev2","r1",1,"upsert","refund","e1",500,rLine1);
        List<String> replayVoid=orderMissing(Arrays.asList(
            new SyncItem("e1","void",false,true,Long.MAX_VALUE),
            new SyncItem("r1","void",true,true,Long.MAX_VALUE)
        ));
        for(String id:replayVoid){
            srv.submit("ev-void-"+id,id,2,"void","","",0,mirrorLine(id,2,"void","-"));
        }
        ok("void".equals(srv.ops.get("r1"))&&"void".equals(srv.ops.get("e1")));

        // 4. Offline edit 18.50 -> 18.05 + dropped ACK idempotent retry
        MockServer srv2=new MockServer();
        String d1850=entryDigest("wechat","expense",1850,"2026-12-21",0,"");
        String d1805=entryDigest("wechat","expense",1805,"2026-12-21",0,"");
        String l1=mirrorLine("bill-a",1,"upsert",d1850);
        String l2=mirrorLine("bill-a",2,"upsert",d1805);
        // First send commits on server, suppose ACK lost -> client retries exact same event_id
        ok("committed".equals(srv2.submit("evt-1","bill-a",1,"upsert","expense","",1850,l1)));
        int afterFirst=srv2.commits;
        ok("committed".equals(srv2.submit("evt-1","bill-a",1,"upsert","expense","",1850,l1)));
        ok(srv2.commits==afterFirst); // idempotent, no duplicate commit
        // Second event rev=2 updates amount to 1805
        ok("committed".equals(srv2.submit("evt-2","bill-a",2,"upsert","expense","",1805,l2)));
        ok(srv2.amounts.get("bill-a")==1805L&&srv2.revs.get("bill-a")==2);
        Map<String,String> local=new TreeMap<>();local.put("bill-a",l2);
        ok(globalDigest(local).equals(globalDigest(srv2.lines)));

        // 5. Digest & manifest conflict detection
        Map<String,String> localMap=new TreeMap<>();
        localMap.put("a",mirrorLine("a",2,"upsert",d1805));
        localMap.put("b",mirrorLine("b",1,"upsert",d1850));
        // 5a. Identical
        ManifestDiff eq=diffManifest(localMap,Arrays.asList(localMap.get("a"),localMap.get("b")));
        ok(eq.conflict==null&&eq.missing.isEmpty());
        // 5b. Remote missing 'b'
        ManifestDiff miss=diffManifest(localMap,Collections.singletonList(localMap.get("a")));
        ok(miss.conflict==null&&miss.missing.equals(Collections.singleton("b")));
        // 5c. Remote has older rev for 'a' (rev 1 < rev 2) -> stays in missing to push
        ManifestDiff older=diffManifest(localMap,Arrays.asList(mirrorLine("a",1,"upsert",d1850),localMap.get("b")));
        ok(older.conflict==null&&older.missing.equals(Collections.singleton("a")));
        // 5d. Remote has unknown record 'z' -> conflict
        ManifestDiff unknown=diffManifest(localMap,Collections.singletonList(mirrorLine("z",1,"upsert",d1850)));
        ok(unknown.conflict!=null);
        // 5e. Remote has same rev with different digest -> conflict
        ManifestDiff sameRevDiff=diffManifest(localMap,Collections.singletonList(mirrorLine("a",2,"upsert",d1850)));
        ok(sameRevDiff.conflict!=null);
        // 5f. Remote has newer rev -> conflict
        ManifestDiff newer=diffManifest(localMap,Collections.singletonList(mirrorLine("a",3,"upsert",d1805)));
        ok(newer.conflict!=null);

        // 6. A-04: CleanPolicy gate finish state machine
        CleanPolicy gate=new CleanPolicy();
        ok(gate.start());
        ok(gate.launch());
        ok(gate.finish());
        ok(!gate.finish()); // second finish rejected

        // 7. 4G G-A02: selectUnsynced filters LIVE & untracked, orders non-refund before refund
        Row uExp=new Row();uExp.day=java.time.LocalDate.of(2026,12,20);uExp.type=OUT;uExp.amount=1850;uExp.rev=1;uExp.state=LIVE;
        Row uRef=new Row();uRef.day=java.time.LocalDate.of(2026,12,20);uRef.type=REFUND;uRef.amount=500;uRef.parent=uExp.id;uRef.rev=1;uRef.state=LIVE;
        Row uSynced=new Row();uSynced.day=java.time.LocalDate.of(2026,12,19);uSynced.type=OUT;uSynced.amount=1000;uSynced.rev=1;uSynced.state=LIVE;
        Row uDraft=new Row();uDraft.day=java.time.LocalDate.of(2026,12,20);uDraft.type=OUT;uDraft.amount=500;uDraft.rev=1;uDraft.state=DRAFT;
        Row uVoid=new Row();uVoid.day=java.time.LocalDate.of(2026,12,20);uVoid.type=OUT;uVoid.amount=500;uVoid.rev=2;uVoid.state=VOID;
        List<Row> unsynced=selectUnsynced(Arrays.asList(uRef,uDraft,uVoid,uSynced,uExp),Collections.singleton(uSynced.id));
        ok(unsynced.size()==2&&unsynced.get(0).id.equals(uExp.id)&&unsynced.get(1).id.equals(uRef.id));

        // 8. 4G G-A06: evaluateHostSwitch (same book Tailscale -> Route A public IP)
        ok(evaluateHostSwitch("","https://1.2.3.4",0)==BIND_OK);
        ok(evaluateHostSwitch("https://1.2.3.4","https://1.2.3.4",5)==BIND_OK);
        ok(evaluateHostSwitch("https://old.ts.net","https://1.2.3.4",0)==BIND_CONFIRM_MIGRATE);
        ok(evaluateHostSwitch("https://old.ts.net","https://1.2.3.4",2)==BIND_BLOCKED_QUEUE);

        // 9. 4G G-A01: Duplicate screenshot cleanup red line (empty hash -> original=false -> eligible=false)
        ok(!CleanPolicy.eligible(0,true,false,false,true,false,false,true));

        // 10. 4G.1 BUG-4G-01: describeNetworkError, describeThrowable, summaryStatus, backoff reset
        ok(describeNetworkError("SSLHandshakeException","").contains("证书校验失败"));
        ok(describeNetworkError("SSLPeerUnverifiedException","Hostname 1.2.3.4 not verified").contains("证书校验失败"));
        ok(describeNetworkError("CertPathValidatorException","Trust anchor not found").contains("证书校验失败"));
        ok(describeNetworkError("ConnectException","failed to connect").contains("Sidecar"));
        ok(describeNetworkError("NoRouteToHostException","").contains("手机网络"));
        ok(describeNetworkError("IOException","ECONNREFUSED").contains("连接被拒绝"));
        ok(describeNetworkError("IOException","failed to connect").contains("安全组 443"));
        ok(describeNetworkError("ConnectException","ENETUNREACH").contains("容器映射"));
        ok(describeThrowable(new java.net.ConnectException()).contains("443 端口"));
        ok(describeNetworkError("EOFException","unexpected end of stream").contains("Nginx 444"));
        ok(describeNetworkError("SocketTimeoutException","connect timed out").contains("连接超时"));
        ok(describeNetworkError("UnknownHostException","Unable to resolve host").contains("域名无法解析"));
        ok(describeNetworkError("IOException","weird").equals("连接或响应异常"));
        // Nested cause extraction
        Throwable wrapped=new RuntimeException("outer",new javax.net.ssl.SSLHandshakeException("cert expired"));
        ok(describeThrowable(wrapped).contains("证书校验失败"));
        // Summary status distinguishes blocked vs healthy
        ok(summaryStatus(false,false,false).contains("默认关闭"));
        ok(summaryStatus(true,false,true).equals("已暂停"));
        ok(summaryStatus(true,true,false).equals("已启用"));
        ok(summaryStatus(true,true,true).equals("已启用（同步受阻，需处理）"));
        // Backoff gate: auto run skips while now < next or blocked; resetting next=0 unblocks auto run; manual ignores backoff
        ok(shouldSkipAutoRun(true,false,false,1000L,5000L));
        ok(!shouldSkipAutoRun(true,false,false,1000L,0L)); // kickNow resets next=0 -> immediate run
        ok(shouldSkipAutoRun(true,true,false,6000L,0L));   // blocked skips auto
        ok(!shouldSkipAutoRun(true,true,true,1000L,5000L)); // manual ignores blocked & backoff
        ok(shouldSkipAutoRun(false,false,true,1000L,0L));   // disabled always skips

        MockServer remote=new MockServer();
        remote.submit("create","old",1,"upsert","expense","",1,"old|1|upsert|x");
        remote.submit("cancel","old",2,"void","","",0,"old|2|void|-");
        if(wasSynced(remote.ops.get("old")))remote.submit("erase","old",3,"delete","","",0,"old|3|delete|-");
        ok("delete".equals(remote.ops.get("old"))&&remote.revs.get("old")==3);
        ok(!wasSynced(remote.ops.get("old")));
        List<Row> monthly=new ArrayList<>();
        Row parent=sample(0);parent.rev=1;monthly.add(parent);
        for(int i=0;i<101;i++){
            Row child=sample(4);child.amount=1;child.rev=1;child.parent=parent.id;monthly.add(child);
        }
        validate(monthly);
        for(Row row:monthly)remote.submit("add-"+row.id,row.id,1,"upsert",row.type==REFUND?"refund":"expense",
            row.parent,row.amount,row.id+"|1|upsert|x");
        Queue<Row> fifo=new ArrayDeque<>(deleteRangePlan(monthly,parent.day,parent.day.plusDays(1)));
        ok(fifo.size()==102);
        int batches=0;
        while(!fifo.isEmpty()){
            for(int i=0;i<100&&!fifo.isEmpty();i++){
                Row row=fifo.remove();
                ok(row.type==REFUND||fifo.isEmpty());
                remote.submit("del-"+row.id,row.id,row.rev+1,"delete","","",0,row.id+"|2|delete|-");
            }
            if(++batches==1)ok(fifo.size()==2&&"upsert".equals(remote.ops.get(parent.id)));
        }
        ok(batches==2&&remote.parents.isEmpty());
        ok(remote.ops.values().stream().allMatch("delete"::equals));
        System.out.println("PASS "+n+" 4E/4G/4G.1 sync checks");
    }
}
