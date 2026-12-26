package com.selva.authportal.util;

/** Shortens personal values before they are written to a log. */
public final class LogSafe {

    private LogSafe() {
    }

    /** {@code n210001@rguktn.ac.in} becomes {@code n2***@rguktn.ac.in}. */
    public static String email(String value) {
        if (value == null) return "none";
        int at = value.indexOf('@');
        if (at < 1) return "***";
        return clean(value.substring(0, Math.min(2, at)) + "***" + value.substring(at));
    }

    /** Removes line breaks so a value cannot forge a log line, and limits its length. */
    public static String clean(String value) {
        if (value == null) return "none";
        String flat = value.replaceAll("\\p{Cntrl}", " ");
        return flat.length() > 200 ? flat.substring(0, 200) : flat;
    }
}
