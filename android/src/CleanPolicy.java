package cn.jingjing.ledger;

final class CleanPolicy {
    static final int KEEP=0,ASK=1,AUTO=2;
    static boolean selected(int mode,boolean checked,boolean live){
        return live&&checked&&(mode==ASK||mode==AUTO);
    }
    // The document provider can return the Files collection, which cannot
    // be sent directly to createTrashRequest for an image.
    static String imagePath(String path,String volume,long id){
        if(id<=0||volume==null||!volume.matches("[a-zA-Z0-9_-]+")||"internal".equals(volume))return null;
        String root="/"+volume+"/",image=root+"images/media/"+id;
        return image.equals(path)||(root+"file/"+id).equals(path)?image:null;
    }
    static boolean sameMedia(String captured,String first,String last){
        return first!=null&&!first.isEmpty()&&first.equals(last)&&(captured==null||captured.equals(first));
    }
    static boolean eligible(int scope,boolean ai,boolean practice,boolean pending,boolean quick,
                            boolean original,boolean mistake,boolean fresh){
        return scope==0&&ai&&!practice&&!pending&&quick&&original&&!mistake&&fresh;
    }
    static boolean permit(int mode,boolean checked,boolean eligible,boolean committed,boolean live,boolean foreground){
        return selected(mode,checked,live)&&eligible&&committed&&foreground;
    }
    static boolean matches(String id,String now,long size,long bytes,long time,long modified,String hash,String current){
        return id!=null&&!id.isEmpty()&&id.equals(now)&&size>0&&size==bytes&&time>0&&time==modified
            &&hash!=null&&!hash.isEmpty()&&hash.equals(current);
    }
    private int state;
    boolean start(){if(state!=0)return false;state=1;return true;}
    boolean launch(){if(state!=1)return false;state=2;return true;}
    boolean finish(){if(state!=2)return false;state=3;return true;}
    void cancel(){state=3;}
    boolean verifying(){return state==1;}
}
