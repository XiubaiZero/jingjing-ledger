package cn.jingjing.ledger;

import java.io.ByteArrayInputStream;
import org.xmlpull.v1.XmlPullParser;

/** Pull only the fields used in the two supported workbook parts. */
final class BillXml {
    static void read(byte[] bytes,WechatImport.Sheet sheet)throws Exception{
        XmlPullParser p=android.util.Xml.newPullParser();
        p.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false);
        p.setInput(new ByteArrayInputStream(bytes),null);
        for(int event=p.nextToken();event!=XmlPullParser.END_DOCUMENT;event=p.nextToken()){
            Book.check(p.getDepth()<64&&event!=XmlPullParser.DOCDECL,"不支持此工作表结构");
            if(event==XmlPullParser.START_TAG)sheet.start(p.getName(),p.getAttributeValue(null,"r"),p.getAttributeValue(null,"t"));
            else if(event==XmlPullParser.END_TAG)sheet.end(p.getName());
            else if(event==XmlPullParser.TEXT||event==XmlPullParser.CDSECT||event==XmlPullParser.ENTITY_REF)
                sheet.text(p.getText());
        }
    }
}
