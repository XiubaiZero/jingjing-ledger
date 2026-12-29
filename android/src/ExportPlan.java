package cn.jingjing.ledger;

import java.io.*;
import java.util.Arrays;

/** Only a fully encrypted backup can be passed to the system save picker. */
final class ExportPlan {
    interface Destination {
        OutputStream open() throws IOException;
        byte[] read() throws IOException;
    }
    static boolean pin(CharSequence digits){
        if(digits==null||digits.length()!=4)return false;
        for(int i=0;i<4;i++)if(digits.charAt(i)<'0'||digits.charAt(i)>'9')return false;
        return true;
    }
    static boolean match(CharSequence a,CharSequence b){
        return pin(a)&&pin(b)&&a.toString().contentEquals(b);
    }
    final int scope;
    final String report;
    private byte[] payload;
    ExportPlan(int scope,String report,byte[] encrypted){
        if((scope!=0&&scope!=1)||encrypted==null||encrypted.length<=49||encrypted.length>Archive.LIMIT)
            throw new IllegalArgumentException();
        this.scope=scope;this.report=report;payload=encrypted;
    }
    void discard(){
        if(payload!=null)Arrays.fill(payload,(byte)0);
        payload=null;
    }
    boolean finish(int target,Destination output)throws IOException{
        try{
            if(payload==null||output==null||target!=scope)return false;
            try(OutputStream out=output.open()){
                if(out==null)throw new IOException();
                out.write(payload);
            }
            if(!Arrays.equals(payload,output.read()))throw new IOException();
            return true;
        }finally{discard();}
    }
}
