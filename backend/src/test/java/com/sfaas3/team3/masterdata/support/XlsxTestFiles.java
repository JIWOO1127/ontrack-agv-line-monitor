package com.sfaas3.team3.masterdata.support;

import com.sfaas3.team3.masterdata.domain.MasterDataSheets;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** 시험용 xlsx 만들기·고치기. 내보내기 파일(MasterDataExportService)을 풀어 XML을 바꾸고 다시 묶는다. */
public final class XlsxTestFiles {

    private XlsxTestFiles() {
    }

    public static Map<String, String> unzip(byte[] xlsx) {
        Map<String, String> parts = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(xlsx))) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                parts.put(e.getName(), new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return parts;
    }

    public static byte[] zip(Map<String, String> parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, String> p : parts.entrySet()) {
                zip.putNextEntry(new ZipEntry(p.getKey()));
                zip.write(p.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    /** 내보내기의 시트 XML 경로. file은 zones.json 같은 기준정보 파일 이름 */
    public static String sheetPart(String file) {
        int index = MasterDataSheets.fileNames().indexOf(file);
        if (index < 0) {
            throw new IllegalArgumentException(file);
        }
        return "xl/worksheets/sheet" + (index + 1) + ".xml";
    }

    /** 시트 하나의 XML을 바꾼다 */
    public static byte[] editSheet(byte[] xlsx, String file, UnaryOperator<String> change) {
        Map<String, String> parts = unzip(xlsx);
        String part = sheetPart(file);
        String before = parts.get(part);
        String after = change.apply(before);
        if (before.equals(after)) {
            throw new IllegalStateException("바뀐 것이 없다: " + part);
        }
        parts.put(part, after);
        return zip(parts);
    }

    /** 처음 나오는 text만 바꾼다 */
    public static UnaryOperator<String> replaceFirst(String text, String replacement) {
        return xml -> {
            int i = xml.indexOf(text);
            if (i < 0) {
                throw new IllegalStateException("없다: " + text);
            }
            return xml.substring(0, i) + replacement + xml.substring(i + text.length());
        };
    }

    /** 칸 하나(예: K2)를 문자열 칸으로 바꾼다. 지금 값과 관계없이 바꾸므로 시험 순서에 기대지 않는다 */
    public static UnaryOperator<String> setText(String cellRef, String text) {
        return xml -> {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("<c r=\"" + cellRef + "\"(?:/>|[^>]*>.*?</c>)").matcher(xml);
            if (!m.find()) {
                throw new IllegalStateException("없는 칸: " + cellRef);
            }
            return xml.substring(0, m.start()) + "<c r=\"" + cellRef + "\" t=\"inlineStr\"><is><t>" + text
                    + "</t></is></c>" + xml.substring(m.end());
        };
    }

    /**
     * 데이터 행 하나 앞에 빈 행을 끼워 넣는다(그 뒤 행 번호가 1씩 밀린다). 행 번호가 r="N"으로 적혀 있으므로 다시 매긴다.
     *
     * @param excelRow 이 Excel 행 앞에 빈 행을 넣는다(2 이상)
     */
    public static UnaryOperator<String> insertBlankRowBefore(int excelRow) {
        return xml -> {
            StringBuilder out = new StringBuilder();
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("<row r=\"(\\d+)\">(.*?)</row>").matcher(xml);
            int last = 0;
            while (m.find()) {
                out.append(xml, last, m.start());
                int r = Integer.parseInt(m.group(1));
                if (r == excelRow) {
                    out.append("<row r=\"").append(r).append("\"><c r=\"A").append(r).append("\"/></row>");
                }
                int nr = r >= excelRow ? r + 1 : r;
                out.append("<row r=\"").append(nr).append("\">")
                        .append(m.group(2).replaceAll("r=\"([A-Z]+)" + r + "\"", "r=\"$1" + nr + "\""))
                        .append("</row>");
                last = m.end();
            }
            return out.append(xml.substring(last)).toString();
        };
    }

    /**
     * text 칸이 있는 첫 데이터 행을 빈 행으로 바꾼다(행 번호는 그대로). 업로드는 빈 행을 건너뛰므로 그 행을 지운 것과 같다.
     *
     * @param text 칸 값 그대로(예: S2-EQ1)
     */
    public static UnaryOperator<String> blankRowContaining(String text) {
        return xml -> {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("<row r=\"(\\d+)\">(.*?)</row>").matcher(xml);
            while (m.find()) {
                if (m.group(2).contains(">" + text + "<")) {
                    String r = m.group(1);
                    return xml.substring(0, m.start()) + "<row r=\"" + r + "\"><c r=\"A" + r + "\"/></row>"
                            + xml.substring(m.end());
                }
            }
            throw new IllegalStateException("없는 행: " + text);
        };
    }
}
