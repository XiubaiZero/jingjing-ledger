"""Generate synthetic, identical CSV/XLSX bills under a fresh private QA directory."""
import csv
import io
import secrets
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED
from xml.sax.saxutils import escape

ROOT = Path(__file__).resolve().parents[1]
HEAD = "交易时间 交易类型 交易对方 商品 收/支 金额(元) 支付方式 当前状态 交易单号 商户单号 备注".split()
rows = [["合成说明"] for _ in range(17)] + [HEAD]


def tx(hour, kind, peer, direction, amount, status, tag):
    rows.append([f"2024-01-02 {hour:02}:00:00", kind, peer, "/", direction, amount,
                 "模拟渠道", status, "'synthetic-" + tag, "", "/"])


tx(18, "商户-退款", "模拟外卖", "收入", "1.00", "已退还", "refund")
tx(17, "商户-退款", "未找到的模拟店", "收入", "9.00", "已退款", "draft")
tx(16, "零钱提现", "/", "/", "23.00", "成功", "move")
tx(15, "微信红包", "/", "收入", "25.00", "已到账", "income")
tx(14, "商户消费", "模拟外卖", "支出", "71.00", "已退款(¥1.00)", "food")
tx(13, "商户消费", "模拟地铁", "支出", "18.00", "支付成功", "metro")
tx(12, "商户消费", "模拟电影", "支出", "10.00", "支付成功", "cinema")
tx(11, "商户消费", "模拟书店", "支出", "1.00", "支付成功", "book")
tx(10, "商户消费", "模拟商店", "支出", "8.00", "交易关闭", "closed")
rows.append(rows[-3].copy())


def generate():
    (ROOT / ".work").mkdir(exist_ok=True)
    folder = ROOT / ".work" / ("qa-" + secrets.token_hex(6))
    folder.mkdir()
    text = io.StringIO()
    csv.writer(text).writerows(rows)
    for enc in ("utf-8-sig", "gb18030"):
        (folder / (enc+".csv")).write_bytes(text.getvalue().encode(enc))
    with ZipFile(folder / "bill.zip", "w", ZIP_DEFLATED) as z:
        z.write(folder / "gb18030.csv", "bill.csv")
    ns = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    package = "http://schemas.openxmlformats.org/package/2006/"
    mime = "application/vnd.openxmlformats-officedocument.spreadsheetml."
    data = []
    for i, row in enumerate(rows, 1):
        cells = []
        for j, value in enumerate(row):
            if not value:
                continue
            ref = chr(65+j) + str(i)
            if i == 18:
                cell = f't="s"><v>{j}</v>'
            elif i > 18 and j == 5:
                cell = f't="n"><v>{value}</v>'
            elif i > 18 and j == 0:
                cell = f't="n"><v>{45293+int(value[11:13])/24}</v>'
            else:
                cell = f't="inlineStr"><is><t>{escape(value)}</t></is>'
            cells.append(f'<c r="{ref}" {cell}</c>')
        data.append(f'<row r="{i}">{"".join(cells)}</row>')
    with ZipFile(folder / "bill.xlsx", "w", ZIP_DEFLATED) as z:
        z.writestr("[Content_Types].xml", f'<Types xmlns="{package}content-types">'
                   '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
                   f'<Override PartName="/xl/workbook.xml" ContentType="{mime}sheet.main+xml"/>'
                   f'<Override PartName="/xl/sharedStrings.xml" ContentType="{mime}sharedStrings+xml"/>'
                   f'<Override PartName="/xl/worksheets/sheet1.xml" ContentType="{mime}worksheet+xml"/></Types>')
        z.writestr("_rels/.rels", f'<Relationships xmlns="{package}relationships"><Relationship Id="rId1" Type="{rel}/officeDocument" Target="xl/workbook.xml"/></Relationships>')
        z.writestr("xl/workbook.xml", f'<workbook xmlns="{ns}" xmlns:r="{rel}"><sheets><sheet name="合成" sheetId="1" r:id="rId1"/></sheets></workbook>')
        z.writestr("xl/_rels/workbook.xml.rels", f'<Relationships xmlns="{package}relationships"><Relationship Id="rId1" Type="{rel}/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="{rel}/sharedStrings" Target="sharedStrings.xml"/></Relationships>')
        z.writestr("xl/sharedStrings.xml", f'<sst xmlns="{ns}">' + ''.join(f"<si><t>{h}</t></si>" for h in HEAD) + "</sst>")
        z.writestr("xl/worksheets/sheet1.xml", f'<worksheet xmlns="{ns}"><sheetData>{"".join(data)}</sheetData></worksheet>')
    print(folder)


if __name__ == "__main__":
    generate()
