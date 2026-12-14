package com.selva.authportal.service;

import org.springframework.web.multipart.MultipartFile;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipInputStream;

final class AcademicWorkbook {
    private static final int MAX_EXPANDED = 28 * 1024 * 1024;
    private static final int MAX_ROWS = 3000;

    record Row(int number, Map<Integer, String> cells) {}
    record Sheet(String name, List<Row> rows) {}

    static List<Row> read(MultipartFile file) {
        return readRosterSheet(file).rows();
    }

    static Sheet readRosterSheet(MultipartFile file) {
        if (file.isEmpty() || file.getSize() > 5 * 1024 * 1024) {
            throw new IllegalArgumentException("Upload an Excel .xlsx file of up to 5 MB.");
        }
        try {
            Map<String, byte[]> entries = workbookParts(file);
            Element workbook = xml(entries.get("xl/workbook.xml"));
            NodeList sheets = workbook.getElementsByTagNameNS("*", "sheet");
            if (sheets.getLength() == 0) throw new IllegalArgumentException("The workbook has no sheets.");
            Element selected = (Element) sheets.item(0);
            for (int i = 0; i < sheets.getLength(); i++) {
                Element sheet = (Element) sheets.item(i);
                String name = sheet.getAttribute("name").strip().toLowerCase(java.util.Locale.ROOT);
                if ("students".equals(name)) {
                    selected = sheet;
                    break;
                }
                if (name.startsWith("total") && name.endsWith("list")) selected = sheet;
            }
            String relationshipId = selected.getAttributeNS(
                    "http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id");
            NodeList relations = xml(entries.get("xl/_rels/workbook.xml.rels")).getElementsByTagNameNS("*", "Relationship");
            for (int i = 0; i < relations.getLength(); i++) {
                Element relation = (Element) relations.item(i);
                if (!relationshipId.equals(relation.getAttribute("Id"))) continue;
                String target = relation.getAttribute("Target");
                String path = target.startsWith("/") ? target.substring(1) : "xl/" + target;
                return new Sheet(selected.getAttribute("name"), rows(xml(entries.get(path)),
                        sharedStrings(entries.get("xl/sharedStrings.xml"))));
            }
            throw new IllegalArgumentException("The Excel sheet could not be located.");
        } catch (IOException | SAXException | ParserConfigurationException | IndexOutOfBoundsException e) {
            throw new IllegalArgumentException("The file could not be read as an Excel .xlsx workbook.");
        }
    }

    private static Map<String, byte[]> workbookParts(MultipartFile file) throws IOException {
        Map<String, byte[]> contents = new HashMap<>();
        int remaining = MAX_EXPANDED;
        try (var zip = new ZipInputStream(file.getInputStream())) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                byte[] bytes = zip.readNBytes(remaining + 1);
                remaining -= bytes.length;
                if (remaining < 0) throw new IllegalArgumentException("The expanded workbook is too large.");
                String name = entry.getName();
                if (name.startsWith("xl/") && (name.endsWith(".xml") || name.endsWith(".rels"))) {
                    contents.put(name, bytes);
                }
            }
        }
        return contents;
    }

    private static Element xml(byte[] bytes) throws IOException, SAXException, ParserConfigurationException {
        if (bytes == null) throw new IllegalArgumentException("A required Excel workbook part is missing.");
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        return factory.newDocumentBuilder().parse(new ByteArrayInputStream(bytes)).getDocumentElement();
    }

    private static List<String> sharedStrings(byte[] xml) throws IOException, SAXException, ParserConfigurationException {
        if (xml == null) return List.of();
        NodeList strings = xml(xml).getElementsByTagNameNS("*", "si");
        List<String> values = new ArrayList<>();
        for (int i = 0; i < strings.getLength(); i++) values.add(text((Element) strings.item(i), "t"));
        return values;
    }

    private static List<Row> rows(Element sheet, List<String> strings) {
        List<Row> rows = new ArrayList<>();
        NodeList elements = sheet.getElementsByTagNameNS("*", "row");
        if (elements.getLength() > MAX_ROWS + 1) throw new IllegalArgumentException("Upload up to 3,000 students per workbook.");
        for (int i = 0; i < elements.getLength(); i++) {
            Element row = (Element) elements.item(i);
            var cells = new HashMap<Integer, String>();
            NodeList items = row.getElementsByTagNameNS("*", "c");
            for (int j = 0; j < items.getLength(); j++) {
                Element cell = (Element) items.item(j);
                String type = cell.getAttribute("t");
                if ("e".equals(type) || (cell.getElementsByTagNameNS("*", "f").getLength() > 0 && !"str".equals(type))) continue;
                var value = switch (type) {
                    case "s" -> strings.get(Integer.parseInt(text(cell, "v")));
                    case "inlineStr" -> text(cell, "t");
                    default -> text(cell, "v");
                };
                if (!value.isBlank()) cells.put(column(cell.getAttribute("r"), j), value.strip());
            }
            if (!cells.isEmpty()) rows.add(new Row(row.hasAttribute("r") ? Integer.parseInt(row.getAttribute("r")) : i + 1, cells));
        }
        return rows;
    }

    private static int column(String address, int fallback) {
        int result = 0;
        for (int i = 0; i < address.length() && address.charAt(i) >= 'A' && address.charAt(i) <= 'Z'; i++) {
            result = result * 26 + address.charAt(i) - 'A' + 1;
        }
        return result == 0 ? fallback : result - 1;
    }

    private static String text(Element element, String tag) {
        NodeList values = element.getElementsByTagNameNS("*", tag);
        var result = new StringBuilder();
        for (int i = 0; i < values.getLength(); i++) result.append(values.item(i).getTextContent());
        return result.toString();
    }

    private AcademicWorkbook() {}
}
