package com.selva.authportal.service;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

final class AcademicRosterRows {
    private static final Pattern CLASS_CODE = Pattern.compile(
            "^(E[1-4]|PG[12])?(CSEAIML|AIML|MTECH|CIVIL|MECH|CHEM|CSE|ECE|EEE|MME|ME|CE|CHE)([0-9]{1,2})$");
    private static final Pattern ROOM = Pattern.compile("^(?:AB|LAB|ROOM)[0-9].*", Pattern.CASE_INSENSITIVE);

    record Student(int row, String id, String name, String email, String branch, String year, String section) {}
    record Source(String sheet, List<Student> students, List<String> academicYears) {}
    private record ClassCode(String year, String branch, String section) {}

    static Source read(AcademicWorkbook.Sheet sheet) {
        List<AcademicWorkbook.Row> rows = sheet.rows();
        for (int index = 0; index < rows.size(); index++) {
            Map<String, Integer> columns = headers(rows.get(index));
            if (!columns.containsKey("studentid") || !columns.containsKey("name")) continue;
            var records = rows.subList(index + 1, rows.size()).stream()
                    .filter(row -> !value(row, columns, "studentid").isBlank() || !value(row, columns, "name").isBlank())
                    .toList();
            if (records.isEmpty()) break;
            return new Source(sheet.name(), records.stream().map(row -> student(row, columns)).toList(),
                    records.stream().map(row -> value(row, columns, "ay")).filter(value -> !value.isBlank()).distinct().sorted().toList());
        }
        throw new IllegalArgumentException("The workbook needs a student ID and name header followed by student rows.");
    }

    private static Map<String, Integer> headers(AcademicWorkbook.Row row) {
        var columns = new HashMap<String, Integer>();
        row.cells().entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            String label = compact(entry.getValue()).toLowerCase(Locale.ROOT);
            String field = switch (label) {
                case "id", "studentid", "studentidno", "idnum", "idnumber" -> "explicitid";
                case "idno" -> "studentid";
                case "studentname", "fullname", "nameofthestudent", "nameofstudent" -> "name";
                case "institutionalemail", "emailaddress", "emailid" -> "email";
                case "academicyear", "yearlevel", "classyear" -> "year";
                case "classcode", "calsscode" -> "class";
                default -> label;
            };
            columns.putIfAbsent(field, entry.getKey());
        });
        if (columns.containsKey("explicitid")) columns.put("studentid", columns.get("explicitid"));
        return columns;
    }

    private static Student student(AcademicWorkbook.Row row, Map<String, Integer> columns) {
        String id = value(row, columns, "studentid").toUpperCase(Locale.ROOT);
        String name = value(row, columns, "name");
        String email = value(row, columns, "email");
        var values = row.cells().entrySet().stream().sorted(Map.Entry.comparingByKey())
                .filter(entry -> !entry.getKey().equals(columns.get("name")))
                .map(Map.Entry::getValue).toList();
        if (email.isBlank()) {
            email = values.stream().filter(value -> value.regionMatches(true, 0, id + "@", 0, id.length() + 1))
                    .findFirst().orElse("");
        }
        String branch = value(row, columns, "branch");
        String year = value(row, columns, "year");
        String section = value(row, columns, "section");
        ClassCode code = classCode(value(row, columns, "class"));
        ClassCode directSection = classCode(section);
        if (code == null) code = directSection;
        if (code == null || code.year() == null) {
            var candidate = values.stream().map(AcademicRosterRows::classCode)
                    .filter(item -> item != null && item.year() != null).findFirst().orElse(null);
            if (candidate != null) code = candidate;
        }
        if (code != null) {
            if (branch.isBlank()) branch = code.branch();
            if (year.isBlank() && code.year() != null) year = code.year();
            if (section.isBlank() || directSection != null || ROOM.matcher(section).matches()) section = code.section();
        }
        if (section.matches("[0-9]{1,2}")) section = Integer.toString(Integer.parseInt(section));
        return new Student(row.number(), id, name, email.toLowerCase(Locale.ROOT), branch, year, section);
    }

    private static ClassCode classCode(String value) {
        var match = CLASS_CODE.matcher(compact(value));
        if (!match.matches()) return null;
        return new ClassCode(match.group(1), AcademicScope.branchCode(match.group(2)),
                Integer.toString(Integer.parseInt(match.group(3))));
    }

    private static String value(AcademicWorkbook.Row row, Map<String, Integer> headers, String key) {
        return row.cells().getOrDefault(headers.getOrDefault(key, -1), "");
    }

    private static String compact(String value) {
        return value.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
    }

    private AcademicRosterRows() {}
}
