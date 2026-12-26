package com.selva.authportal.service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public record AcademicScope(int sessionYear, int semester, String branch) {
    public static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    public static final List<String> BRANCHES = List.of("CSE", "ECE", "EEE", "CSE AI & ML", "MTECH", "MECH", "CIVIL", "CHEM", "MME");

    public AcademicScope {
        branch = branchCode(branch);
        if (sessionYear < 2000 || sessionYear > 2100 || semester < 1 || semester > 2 || !BRANCHES.contains(branch)) {
            throw new IllegalArgumentException("Choose a valid academic session, semester, and branch.");
        }
    }

    public static int currentSessionYear() {
        LocalDate today = LocalDate.now(ZONE);
        return today.getMonthValue() >= 6 ? today.getYear() : today.getYear() - 1;
    }

    /** The latest session in which this semester has begun, for work that cannot belong to a future term. */
    public static int latestSessionYear(int semester) {
        return latestSessionYear(semester, LocalDate.now(ZONE));
    }

    static int latestSessionYear(int semester, LocalDate today) {
        int session = today.getMonthValue() >= 6 ? today.getYear() : today.getYear() - 1;
        boolean firstSemesterNow = today.getMonthValue() >= 6 && today.getMonthValue() <= 11;
        return semester == 2 && firstSemesterNow ? session - 1 : session;
    }

    /** Sessions run from June to May, in Indian time. */
    public static int sessionYearOf(java.time.Instant when) {
        LocalDate day = when == null ? LocalDate.now(ZONE) : LocalDate.ofInstant(when, ZONE);
        return day.getMonthValue() >= 6 ? day.getYear() : day.getYear() - 1;
    }

    public static int semesterOf(java.time.Instant when) {
        int month = (when == null ? LocalDate.now(ZONE) : LocalDate.ofInstant(when, ZONE)).getMonthValue();
        return month >= 6 && month <= 11 ? 1 : 2;
    }

    public static int currentSemester() {
        int month = LocalDate.now(ZONE).getMonthValue();
        return month >= 6 && month <= 11 ? 1 : 2;
    }

    public List<String> years() {
        return branch.equals("MTECH") ? List.of("PG1", "PG2") : List.of("E1", "E2", "E3", "E4");
    }

    public String year(String value) {
        String year = code(value, 50);
        if (year.matches("[1-4]")) year = (branch.equals("MTECH") ? "PG" : "E") + year;
        if (!years().contains(year)) throw new IllegalArgumentException("Choose a valid year for this branch.");
        return year;
    }

    static String branchCode(String value) {
        return switch (code(value, 50)) {
            case "ME", "MECHANICAL" -> "MECH";
            case "CE" -> "CIVIL";
            case "CHE", "CHEMICAL" -> "CHEM";
            case "CSE AI AND ML", "CSE AIML", "CSEAIML", "AIML", "AI&ML", "AI & ML" -> "CSE AI & ML";
            case "M.TECH" -> "MTECH";
            default -> code(value, 50);
        };
    }

    public Map<String, Object> params() {
        return Map.of("session", sessionYear, "semester", semester, "branch", branch);
    }

    static String code(String value, int limit) {
        return required(value, limit).toUpperCase(Locale.ROOT);
    }

    static String required(String value, int limit) {
        if (value == null || value.isBlank() || value.strip().length() > limit) {
            throw new IllegalArgumentException("Enter a value of 1 to " + limit + " characters.");
        }
        return value.strip();
    }
}
