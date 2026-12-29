package cn.jingjing.ledger;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.time.*;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;
import static cn.jingjing.ledger.Book.*;

/** One import session. No URI, payment instrument or source order number is persisted. */
final class WechatImport {
    static final int ENTRY=16*1024*1024, TOTAL=2*ENTRY;
    static final String PASSWORD="暂不支持带密码的 ZIP。\n1. 在微信支付服务通知中查看 6 位密码。\n2. 用系统文件管理器输入密码，解压出 .xlsx 或 .csv。\n3. 回到本页，选择解压后的文件。";
    static final String PDF="PDF 是交易证明，缺少对账字段。\n1. 在微信钱包打开账单，选择「下载账单」。\n2. 选择「用于个人对账」，接收邮件并解压。\n3. 回到本页选择 .xlsx 或 .csv。";
    static final class Preview {
        final List<Row> rows=new ArrayList<>();
        final Map<String,Integer> revisions=new HashMap<>();
        final int[] counts=new int[4];
        int total,duplicates,invalid,future,drafts;
        void verify(List<Row> current){
            String msg="预览后账本已变更，请重新选择文件";
            check(current.size()==revisions.size(),msg);
            for(Row r:current)check(Integer.valueOf(r.rev).equals(revisions.get(r.id)),msg);
            check(current.size()+rows.size()<=MAX,"导入后将超过个人账本 2 万条上限");
        }
        String summary(){
            return "共解析 "+total+" 笔，可导入 "+rows.size()+" 笔\n支出 "+counts[OUT]+" · 收入 "+counts[IN]
                +" · 退款 "+counts[REFUND]+" · 内部划转 "+counts[MOVE]+"\n其中需关联原单的退款草稿 "+drafts+" 笔"
                +"\n跳过重复 "+duplicates+" 笔，无效或关闭 "+invalid+" 笔（含未来日期 "+future+" 笔）"
                +"\n\n仅写入本机个人账本，不自动同步。请核对是否已有手记或截图记录。";
        }
    }
    final Preview result=new Preview();
    final LocalDate today=Book.today();
    final Map<String,Integer> header=new HashMap<>();
    final Map<String,Row> seen=new HashMap<>();
    final Map<String,Long> refunded=new HashMap<>();
    final Map<String,Tx> originals=new LinkedHashMap<>();
    final List<Tx> batch=new ArrayList<>();
    int lines,expanded;

    static Preview parse(InputStream in,String filename,List<Row> existing)throws Exception{
        WechatImport w=new WechatImport();
        for(Row r:existing){
            w.result.revisions.put(r.id,r.rev);
            if(r.state==VOID)continue;
            if(!r.hash.isEmpty())w.seen.put(r.hash,r);
            if(r.state!=LIVE||r.pay!=0)continue;
            if(r.type==REFUND)w.refunded.merge(r.parent,r.amount,Long::sum);
            if(r.type==OUT)w.originals.put(r.id,new Tx(r,r.note.split(" · ",2)[0],"","",""));
        }
        check(!filename.toLowerCase(Locale.ROOT).endsWith(".pdf"),PDF);
        w.load(w.bytes(in,false),filename,false);
        check(!w.header.isEmpty(),"未找到微信个人对账表头，请检查导出用途与文件格式");
        return w.finish();
    }
    byte[] bytes(InputStream in,boolean entry)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        byte[] buf=new byte[16384];int n;
        while((n=in.read(buf))!=-1){
            if(entry){
                check(out.size()+n<=ENTRY,"ZIP 单项超过 16 MiB");
                expanded+=n;check(expanded<=TOTAL,"解压总量超过 32 MiB");
            }else check(out.size()+n<=TOTAL,"文件超过 32 MiB");
            out.write(buf,0,n);
        }
        return out.toByteArray();
    }
    void load(byte[] data,String name,boolean inner)throws Exception{
        String ext=name.toLowerCase(Locale.ROOT);
        check(!ext.endsWith(".pdf")&&!new String(data,0,Math.min(4,data.length),StandardCharsets.US_ASCII).equals("%PDF"),PDF);
        if(data.length<4||data[0]!='P'||data[1]!='K'||data[2]!=3||data[3]!=4){
            check(!ext.endsWith(".xlsx")&&!ext.endsWith(".zip"),"文件格式不正确，请选择未加密的 XLSX 或 CSV");
            csv(data);return;
        }
        check(data.length>6&&(data[6]&1)==0,PASSWORD);
        byte[] strings=null,sheet=null,bill=null;
        String nested="";int entries=0,files=0;
        try(ZipInputStream zip=new ZipInputStream(new ByteArrayInputStream(data))){
            for(ZipEntry e;(e=zip.getNextEntry())!=null;){
                check(++entries<=1024,"压缩包文件数过多");
                byte[] content=bytes(zip,true);
                if(e.isDirectory())continue;
                files++;
                String path=e.getName().toLowerCase(Locale.ROOT);
                if(path.equals("xl/sharedstrings.xml")){check(strings==null,"重复字符串表");strings=content;}
                if(path.equals("xl/worksheets/sheet1.xml")){check(sheet==null,"重复工作表");sheet=content;}
                if(path.endsWith(".csv")||path.endsWith(".xlsx")||path.endsWith(".pdf")){nested=path;bill=content;}
            }
        }catch(ZipException e){
            if(String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT).contains("encrypt"))throw new IllegalArgumentException(PASSWORD);
            throw e;
        }
        if(sheet==null){
            check(!inner&&files==1&&bill!=null,"请仅压缩一份 .xlsx 或 .csv 个人对账单");
            load(bill,nested,true);return;
        }
        List<String> shared=new ArrayList<>();
        if(strings!=null)BillXml.read(strings,new Sheet(this,shared,true));
        BillXml.read(sheet,new Sheet(this,shared,false));
    }
    static final class Sheet {
        final WechatImport owner;
        final List<String> shared;
        final boolean dictionary;
        final StringBuilder value=new StringBuilder();
        List<String> cells;
        String type;
        boolean capture;
        int col;
        Sheet(WechatImport owner,List<String> shared,boolean dictionary){
            this.owner=owner;this.shared=shared;this.dictionary=dictionary;
        }
        void start(String tag,String ref,String t){
            if(dictionary&&tag.equals("si"))value.setLength(0);
            if(!dictionary&&tag.equals("row"))cells=new ArrayList<>();
            if(cells!=null&&tag.equals("c")){
                type=t;value.setLength(0);col=cells.size();
                if(ref!=null){
                    col=0;
                    for(int i=0;i<ref.length()&&ref.charAt(i)>='A'&&ref.charAt(i)<='Z';i++){
                        col=col*26+ref.charAt(i)-'A'+1;check(col<=16384,"列号无效");
                    }
                    col--;check(col>=0,"列号无效");
                }
            }
            if(tag.equals("t")||tag.equals("v"))capture=true;
        }
        void text(String s){
            if(capture&&s!=null){check(value.length()+s.length()<=32768,"单元格过长");value.append(s);}
        }
        void end(String tag)throws Exception{
            if(tag.equals("t")||tag.equals("v"))capture=false;
            if(dictionary&&tag.equals("si")){
                check(shared.size()<MAX*12,"共享字符串过多");shared.add(value.toString());
            }
            if(cells!=null&&tag.equals("c")&&col<128){
                String s=value.toString();
                if("s".equals(type)&&!s.isEmpty())s=shared.get(Integer.parseInt(s.trim()));
                while(cells.size()<=col)cells.add("");
                cells.set(col,s);
            }
            if(cells!=null&&tag.equals("row")){owner.line(cells);cells=null;}
        }
    }
    void csv(byte[] data)throws Exception{
        String s;
        try{s=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();}
        catch(CharacterCodingException ignored){s=Charset.forName("GB18030").newDecoder().decode(ByteBuffer.wrap(data)).toString();}
        boolean quote=false;
        List<String> cells=new ArrayList<>();
        StringBuilder field=new StringBuilder();
        for(int i=s.startsWith("\ufeff")?1:0;i<=s.length();i++){
            char c=i==s.length()?'\n':s.charAt(i);
            if(c=='"'&&(quote||field.length()==0)){
                if(quote&&i+1<s.length()&&s.charAt(i+1)=='"'){field.append('"');i++;}
                else quote=!quote;
            }else if(!quote&&(c==','||c=='\n'||c=='\r')){
                check(cells.size()<128,"CSV 列数过多");cells.add(field.toString());field.setLength(0);
                if(c!=','){
                    if(i<s.length()||cells.size()>1||!cells.get(0).isEmpty())line(cells);
                    cells.clear();
                    if(c=='\r'&&i+1<s.length()&&s.charAt(i+1)=='\n')i++;
                }
            }else{check(field.length()<32768,"CSV 字段过长");field.append(c);}
        }
        check(!quote,"CSV 引号不完整");
    }
    static String clean(String s){
        s=s.trim().replaceFirst("^['\\s]+","");return s.equals("/")?"":s;
    }
    String get(List<String> cells,String name){
        int i=header.getOrDefault(name,-1);
        return i<0||i>=cells.size()?"":cells.get(i).trim().replaceFirst("^['\\s]+","");
    }
    static LocalDateTime when(String s){
        if(s.matches("[0-9]{1,6}(\\.[0-9]+)?"))
            return LocalDate.of(1899,12,30).atStartOfDay().plusSeconds(Math.round(Double.parseDouble(s)*86400));
        check(s.matches("\\d{4}[-/]\\d\\d[-/]\\d\\d \\d\\d:\\d\\d(:\\d\\d)?"),"时间格式错误");
        return LocalDateTime.parse(s.replace('/','-').replace(' ','T'));
    }
    static long amount(String s){
        String v=clean(s).replaceFirst("^[¥￥]\\s*","");
        if(v.contains(","))check(v.matches("\\d{1,3}(,\\d{3})+(\\.\\d{1,2})?"),"金额格式错误");
        return fen(v.replace(",",""));
    }
    static final String[][] KEYS={
        {"云服务器","云服务","云计算","api","阿里云","腾讯云","主机","域名"},
        {"订阅","软件","会员","应用商店","网盘"},
        {"数码","耳机","键盘","电脑","手机配件"},
        {"医院","药","医疗","诊所","挂号"},
        {"缴费","电费","水费","话费","宽带","燃气","物业","房租"},
        {"娱乐","电影","游戏","演出","乐园"},
        {"学习","书店","图书","课程","学费","教材","培训"},
        {"购物","商城","商店","超市","淘宝","京东","百货","便利店","拼多多"},
        {"交通","打车","出租车","公交","地铁","出行","单车","停车","加油","滴滴","铁路","高铁"},
        {"餐","饭","食堂","外卖","咖啡","奶茶","茶饮","面馆","美团","早餐","饿了么"}
    };
    static int category(String s){
        s=s.toLowerCase(Locale.ROOT);
        for(int i=0;i<KEYS.length;i++)for(String key:KEYS[i])if(s.contains(key))return 9-i;
        return 10;
    }
    static String compact(String s){
        s=clean(s).replaceAll("[\\r\\n\\t]+"," ");
        int cut=s.length();
        while(cut>0){
            char c=s.charAt(cut-1);
            if(c>127||!(Character.isLetterOrDigit(c)||c=='_'||c=='-'))break;
            cut--;
        }
        if(s.length()-cut>=14)s=s.substring(0,cut).replaceFirst("[ ·，,;：:#_-]{0,16}(?:平台)?(?:订单号?|单号)?[:： ]{0,16}$","");
        return s.trim();
    }
    void line(List<String> cells)throws Exception{
        check(++lines<=MAX,"文件超过 20000 行");
        if(header.isEmpty()){
            Map<String,Integer> names=new HashMap<>();
            for(int i=0;i<cells.size();i++)names.put(clean(cells.get(i)).replace('（','(').replace('）',')'),i);
            if(names.keySet().containsAll(Arrays.asList("交易时间","交易类型","金额(元)"))){
                check(names.containsKey("收/支"),"账单缺少收/支字段");header.putAll(names);
            }
            return;
        }
        if(cells.stream().allMatch(s->s.trim().isEmpty()))return;
        result.total++;
        String kind=get(cells,"交易类型"),state=get(cells,"当前状态"),dir=get(cells,"收/支");
        String peer=clean(get(cells,"交易对方")),goods=clean(get(cells,"商品")),id=clean(get(cells,"交易单号"));
        Row r=new Row();r.rev=1;r.pay=0;
        LocalDateTime dt;
        try{
            check(!state.matches(".*(交易关闭|已取消|支付失败|未支付).*"),"交易未完成");
            dt=when(get(cells,"交易时间"));r.day=dt.toLocalDate();
            if(r.day.isAfter(today)){result.future++;result.invalid++;return;}
            check(r.day.getYear()>=1900,"日期无效");
            r.time=dt.toLocalTime().toString().substring(0,5);
            r.amount=amount(get(cells,"金额(元)"));
            if(dir.equals("/"))r.type=MOVE;
            else if(dir.equals("支出")){r.type=OUT;r.cat=category(peer+" "+goods+" "+kind);}
            else if(dir.equals("收入")){
                if(kind.contains("退款")||state.contains("退款")||state.contains("退还"))r.type=REFUND;
                else{r.type=IN;r.cat=kind.contains("红包")?4:5;}
            }else throw new IllegalArgumentException();
        }catch(IllegalArgumentException|DateTimeException bad){result.invalid++;return;}
        String a=compact(peer),b=compact(goods);
        r.note=a.isEmpty()?b:b.isEmpty()||b.equals(a)?a:a+" · "+b;
        if(r.note.length()>100)r.note=r.note.substring(0,Character.isHighSurrogate(r.note.charAt(99))?99:100);
        String key=id.isEmpty()?"wxrow|"+dt+"|"+dir+"|"+r.amount+"|"+peer+"|"+goods:"wxid|"+id;
        r.hash="wx:"+SyncLogic.sha256(key).substring(0,61);
        Row prior=seen.putIfAbsent(r.hash,r);
        if(prior!=null){
            result.duplicates++;
            // An overlapping export may supply the refund status missing in local history.
            if(originals.containsKey(prior.id)&&prior.amount==r.amount&&prior.day.equals(r.day)&&r.type==OUT)
                originals.put(prior.id,new Tx(prior,a,kind,state,dt.toString()));
            return;
        }
        batch.add(new Tx(r,a,kind,state,dt.toString()));
    }
    static final Pattern PART=Pattern.compile("已退款[（(]\\s*([¥￥]?[0-9.,]+)\\s*[）)]");
    static String merchant(String s){
        return s.replaceFirst("[-－]?退款$","").replaceFirst("(平台商户|平台|商户)$","").trim();
    }
    static final class Tx {
        final Row row;
        final String peer,kind;
        final boolean marked,transfer;
        final long second;
        long partial;
        Tx(Row r,String party,String type,String status,String time){
            row=r;peer=merchant(party);kind=type;
            marked=status.contains("退款")||status.contains("退还");
            transfer=type.equals("转账")&&(status.contains("对方已退还")||status.contains("已全额退款"));
            second=time.isEmpty()?r.day.toEpochDay()*86400+(r.time.isEmpty()?0:LocalTime.parse(r.time).toSecondOfDay())
                :LocalDateTime.parse(time).toEpochSecond(ZoneOffset.UTC);
            Matcher m=PART.matcher(status);
            if(m.find())try{partial=amount(m.group(1));}catch(IllegalArgumentException ignored){}
        }
    }
    static boolean overlaps(String a,String b){
        if(a.isEmpty()||b.isEmpty())return false;
        return a.equals(b)||(Math.min(a.length(),b.length())>=2&&(a.contains(b)||b.contains(a)
            ||a.regionMatches(0,b,0,Math.min(4,Math.min(a.length(),b.length())))));
    }
    String match(Tx refund){
        Row r=refund.row;
        boolean transfer=refund.kind.contains("转账");
        String kind=merchant(refund.kind);
        if(kind.equals("转账")||kind.equals("商户消费"))kind="";
        int best=0;long latest=Long.MIN_VALUE;String parent="";
        for(Tx candidate:originals.values()){
            Row p=candidate.row;
            if(candidate.second>refund.second||p.amount-refunded.getOrDefault(p.id,0L)<r.amount)continue;
            boolean same=p.amount==r.amount;
            boolean peer=overlaps(candidate.peer,refund.peer)||overlaps(candidate.peer,kind);
            int score;
            boolean unknownParty=candidate.peer.isEmpty()||refund.peer.isEmpty();
            if(transfer){
                if(!same||!candidate.transfer||(!peer&&!unknownParty))continue;
                score=peer?6:5;
            }else if(candidate.transfer){
                continue;
            }else if(candidate.partial==r.amount&&(peer||unknownParty)){
                score=peer?8:7;
            }else if(peer){
                score=(candidate.marked?4:1)+(same?1:0);
            }else if(unknownParty&&candidate.marked&&same&&candidate.partial==0){
                score=3;
            }else continue;
            // A status/amount alone cannot disambiguate two unrelated purchases.
            if(score==best&&!peer){parent="";continue;}
            if(score>best||(score==best&&candidate.second>latest)){
                best=score;latest=candidate.second;parent=p.id;
            }else if(score==best&&candidate.second==latest)parent="";
        }
        return parent;
    }
    Preview finish(){
        batch.sort(Comparator.comparingInt((Tx t)->t.row.type==REFUND?1:0).thenComparingLong(t->t.second));
        for(Tx t:batch){
            Row r=t.row;
            if(r.type==OUT)originals.put(r.id,t);
            if(r.type==REFUND){
                r.parent=match(t);
                if(r.parent.isEmpty()){r.state=DRAFT;result.drafts++;}
                else refunded.merge(r.parent,r.amount,Long::sum);
            }
            result.rows.add(r);result.counts[r.type]++;
        }
        return result;
    }
}
