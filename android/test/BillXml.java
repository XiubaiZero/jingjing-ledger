package cn.jingjing.ledger;

import java.io.ByteArrayInputStream;
import javax.xml.stream.*;

/** Host-only pull-event adapter. Parsing, cell resolution and limits live in WechatImport. */
final class BillXml {
    static void read(byte[] bytes,WechatImport.Sheet sheet)throws Exception{
        XMLInputFactory f=XMLInputFactory.newFactory();
        f.setProperty(XMLInputFactory.SUPPORT_DTD,false);
        f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES,false);
        XMLStreamReader p=f.createXMLStreamReader(new ByteArrayInputStream(bytes));
        int depth=0;
        while(p.hasNext()){
            int event=p.next();
            Book.check(event!=XMLStreamConstants.DTD,"不支持此工作表结构");
            if(p.isStartElement()){
                Book.check(++depth<64,"不支持此工作表结构");
                sheet.start(p.getLocalName(),p.getAttributeValue(null,"r"),p.getAttributeValue(null,"t"));
            }else if(p.isEndElement()){depth--;sheet.end(p.getLocalName());}
            else if(p.isCharacters())sheet.text(p.getText());
        }
        p.close();
    }
}
