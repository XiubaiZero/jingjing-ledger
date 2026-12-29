package cn.jingjing.ledger;

import static cn.jingjing.ledger.Logic.*;

public final class Check {
    static int n;
    static void verify(boolean ok){if(!ok)throw new AssertionError("Case "+(n+1));n++;}
    public static void main(String[] args)throws Exception{
        verify(action(0,0,20,false,false)==TAP);
        verify(action(4,6,499,false,false)==TAP);
        verify(action(0,0,500,false,false)==HOLD);
        verify(action(0,0,800,false,false)==HOLD);
        verify(action(0,-48,300,true,false)==UP);
        verify(action(0,48,300,true,false)==DOWN);
        verify(action(0,-47,100,true,false)==IGNORE);
        verify(action(55,-49,300,true,false)==IGNORE);
        verify(action(0,90,700,true,true)==DRAG);
        verify(action(40,-90,700,true,false)==IGNORE);
        verify(action(0,0,100,true,false)==IGNORE);
        verify(two(10,310));verify(!two(10,311));verify(!two(0,10));verify(!two(300,50));
        verify(clamp(2,5,8)==5);verify(clamp(20,5,8)==8);verify(clamp(6,5,8)==6);
        verify(edge(10,400,48,26)==26);verify(edge(250,400,48,26)==326);
        verify(alive(0,9999));verify(!alive(10,10));verify(alive(20,10));
        verify(validRect(0,0,32,32,80,80));verify(!validRect(0,0,31,32,80,80));
        verify(!validRect(0,0,32,32,31,32));verify(!validRect(5,80,50,60,80,90));
        verify(!validRect(-1,0,32,32,80,80));

        long tap=1800000000400L;
        verify(recent(tap,tap));verify(recent(tap,tap-1));
        verify(recent(tap,tap-15000));verify(recent(tap,tap-14999));
        verify(!recent(tap,tap-15001));verify(!recent(tap,tap+1));verify(!recent(tap,0));
        verify(!recent(tap,-1));verify(!recent(tap,tap-86400000));
        verify(folder("Screenshots"));verify(folder("screen shots"));verify(folder("截屏"));verify(folder("屏幕截图"));
        verify(!folder("DCIM"));verify(!folder("Pictures"));verify(!folder("Camera"));verify(!folder("ScreenshotsBackup"));
        verify(image("Screenshot_2026-12-21-01-00-01-01_WeChat.jpg","image/jpeg",234));
        verify(image("Screenshot 2026-12-21-12.png","image/png",6299));
        verify(image("截屏_001.PNG","image/png",-1));
        verify(image("屏幕截图-20261220.webp",null,1));
        verify(image("SCREEN_SHOT_123.HEIF","image/heif",234));
        verify(!image("IMG_123.jpg","image/jpeg",232));
        verify(!image("Screenrecording.mp4","video/mp4",29));
        verify(!image(".Screenshot.jpg","image/jpeg",23));
        verify(!image("Screenshot_123.png.tmp","image/png",32));
        verify(!image("Screenshot_123.png","image/png",0));
        verify(!image("Screenshot_123.jpg","video/mp4",32));
        verify(!image(null,"image/jpeg",32));
        verify(!image("Screenshot.png.exe","application/octet-stream",32));
        long[] t={tap-4000,tap-15001,tap+10,tap-2000,tap-2000,tap-800};
        int hits=0;
        for(int j=0;j<t.length;j++){
            if(matches(tap,t[j],j==5?"IMG.jpg":"Screenshot_"+j+".jpg","image/jpeg",4096))hits++;
        }
        verify(hits==3);
        verify(matches(tap,tap-15000,"截屏001.png","image/png",94));
        verify(!matches(tap,tap+1,"截屏002.png","image/png",94));
        verify(!matches(tap,tap-15001,"截屏003.png","image/png",94));
        verify(rapid(100,999));verify(!rapid(100,1000));verify(!rapid(0,50));verify(!rapid(100,99));
        verify(cpu(2000,100)==5.0);verify(cpu(1000,1500)==150.0);verify(cpu(0,1)<0);verify(cpu(50,-1)<0);
        verify(duration(3661000).equals("01:01:01"));verify(duration(-1).equals("00:00:00"));
        verify(battery(-1).equals("未知"));verify(battery(0).equals("0%"));verify(battery(101).equals("未知"));
        verify(rate(3,1).equals("75.0%"));verify(rate(0,0).equals("—"));
        verify(mean(8,3)==2);verify(mean(0,0)==-1);verify(millis(-1).equals("—"));
        byte[] img={1,2,3};
        String id=fingerprint(new java.io.ByteArrayInputStream(img),()->false);
        verify(!id.isEmpty());verify(id.equals(fingerprint(new java.io.ByteArrayInputStream(img),()->false)));
        verify(!id.equals(fingerprint(new java.io.ByteArrayInputStream(new byte[]{3,2,1}),()->false)));
        verify(fingerprint(new java.io.ByteArrayInputStream(img),()->true).isEmpty());
        verify(fingerprint(new java.io.ByteArrayInputStream(new byte[0]),()->false).isEmpty());
        String list="";for(int k=0;k<101;k++)list=prepend("i"+k,list,100,true);
        verify(list.split("\n").length==100);verify(!seen(list,"i0"));verify(seen(list,"i100"));
        verify(!seen(list,""));verify(!seen("i100","i10"));
        verify(prepend("b","a\nb\nc",3,true).equals("b\na\nc"));
        verify(prepend("b","a\nb\nc",3,false).equals("b\na\nb"));
        System.out.println("PASS "+n+" pure Java checks");
    }
}
