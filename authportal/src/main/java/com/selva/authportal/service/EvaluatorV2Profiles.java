package com.selva.authportal.service;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The V2 profile of each subject, as chosen by the administrator. A subject without an entry cannot use V2:
 * a profile is never guessed from the name. Add the subject here once its prompts exist.
 */
final class EvaluatorV2Profiles {
    /** key: what the workstation gets. reportProfile: the profile its report names. */
    record Profile(String key, String reportProfile, String label) {}

    private static final Profile BASIC_PYTHON = new Profile("basic_python", "data_science_python_lab",
            "Basic Python (temporary: Data Science Python)");
    private static final Profile ADVANCED_DS = new Profile("ads_python_lab", "ads_python_lab", "Advanced Data Structures (Python)");
    private static final Profile JAVA = new Profile("oop_java_lab", "oop_java_lab", "Object-Oriented Programming (Java)");
    private static final Profile WEB = new Profile("web_technologies_lab", "web_technologies_lab", "Web Technologies");

    private static final Map<String, Profile> BY_SUBJECT = Map.of("dsp", BASIC_PYTHON, "ds", ADVANCED_DS,
            "oops", JAVA, "oops lab e-04", JAVA, "wt", WEB);

    static Profile forSubject(String name) {
        return name == null ? null : BY_SUBJECT.get(name.strip().toLowerCase(Locale.ROOT));
    }

    /** The profile kept with the subject, or else the one that belongs to its name. */
    static Profile of(Object kept, Object name) {
        return kept == null ? forSubject((String) name) : byKey((String) kept);
    }

    static String label(Object kept, Object name) {
        Profile profile = of(kept, name);
        return profile == null ? null : profile.label();
    }

    static Profile byKey(String key) {
        return List.of(BASIC_PYTHON, ADVANCED_DS, JAVA, WEB).stream().filter(p -> p.key().equals(key)).findFirst().orElse(null);
    }

    private EvaluatorV2Profiles() {}
}
