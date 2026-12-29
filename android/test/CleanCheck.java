package cn.jingjing.ledger;
import static cn.jingjing.ledger.CleanPolicy.*;

public final class CleanCheck {
    static int cases;
    static void ok(boolean result){if(!result)throw new AssertionError("cleanup "+cases);cases++;}
    public static void main(String[] args){
        for(int i=0;i<256;i++){
            boolean accepted=eligible(i&1,(i&2)!=0,(i&4)!=0,(i&8)!=0,(i&16)!=0,(i&32)!=0,(i&64)!=0,(i&128)!=0);
            ok(accepted==(i==178));
        }
        for(int mode=-1;mode<4;mode++)for(int i=0;i<32;i++){
            boolean allowed=permit(mode,(i&1)!=0,(i&2)!=0,(i&4)!=0,(i&8)!=0,(i&16)!=0);
            ok(allowed==((mode==ASK||mode==AUTO)&&i==31));
        }
        for(int i=0;i<16;i++)ok(matches("A",(i&1)==0?"A":"B",20,(i&2)==0?20:10,50,(i&4)==0?50:49,"x",(i&8)==0?"x":"y")==(i==0));
        ok(!matches("A","A",-1,-1,10,10,"x","x"));
        ok(!matches("A","A",23,23,10,10,"",""));
        CleanPolicy s=new CleanPolicy();
        ok(!s.finish());ok(!s.launch());ok(s.start());ok(!s.start());ok(s.verifying());
        ok(s.launch());ok(!s.launch());ok(s.finish());ok(!s.finish());ok(!s.start());
        CleanPolicy cancelled=new CleanPolicy();ok(cancelled.start());cancelled.cancel();ok(!cancelled.launch());
        ok(!cancelled.finish());
        java.util.List<String> requested=new java.util.ArrayList<>();
        String selected="shot-A";
        String[] choices={selected,"shot-B","shot-C"};
        for(String observed:choices){
            CleanPolicy dry=new CleanPolicy();
            for(int callback=0;callback<2;callback++){
                if(permit(AUTO,true,eligible(0,true,false,false,true,true,false,true),true,true,true)
                    &&dry.start()&&matches(selected,observed,100,100,30,30,"same","same")&&dry.launch()){
                    requested.add(observed);
                }
            }
        }
        ok(requested.equals(java.util.Collections.singletonList(selected)));
        String path="/external_primary/images/media/72";
        ok(path.equals(imagePath("/external_primary/file/72","external_primary",72)));
        ok(path.equals(imagePath(path,"external_primary",72)));
        ok("/9A2B-234F/images/media/9".equals(imagePath("/9A2B-234F/file/9","9A2B-234F",9)));
        ok("/external/images/media/42".equals(imagePath("/external/file/42","external",42)));
        for(String invalid:new String[]{null,"/external_primary/file/73","/external_primary/video/media/72",
            "/external_primary/file/72/","/external_primary/files/72","/external_primary/file/072",
            "/external_primary/file/-1","/external/file/72","/external_primary/audio/media/72",
            "/external_primary/images/media/72?x=1"})ok(imagePath(invalid,"external_primary",72)==null);
        ok(imagePath("/internal/file/1","internal",1)==null);
        ok(imagePath("/external/file/0","external",0)==null);
        ok(imagePath(path,null,72)==null);
        ok(sameMedia(null,path,path)); // first lookup was too early
        ok(sameMedia(path,path,path));
        ok(!sameMedia(path,path,null));
        ok(!sameMedia(null,null,null));
        ok(!sameMedia(path,path+"1",path+"1"));
        ok(!sameMedia(null,path,path+"1"));
        ok(selected(AUTO,true,true));ok(selected(ASK,true,true));
        ok(!selected(AUTO,false,true));ok(!selected(KEEP,true,true));ok(!selected(AUTO,true,false));
        System.out.println("PASS "+cases+" cleanup policy cases");
    }
}
