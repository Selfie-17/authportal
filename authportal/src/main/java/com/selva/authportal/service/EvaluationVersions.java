package com.selva.authportal.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Which evaluators exist and which one runs when nobody chose. The website reads this list, so there is one place to change it. */
@Component
public class EvaluationVersions {
    public static final String V0="V0";
    /** The version of v0 that runs now: the same as "v0" in lab-evaluator/pipeline/ingest.py. A finished evaluation names its own. */
    static final String V0_NOW="0.2";
    /** The existing evaluator that people mean by "legacy". V1 and V3 stay available under their own names. */
    static final String LEGACY=LabEvaluationService.V2;
    private static final List<String> ALL=List.of(V0,LabEvaluationService.V1,LabEvaluationService.V2,LabEvaluationService.V3);

    private final String standard;

    /** A wrong setting stops the start: it must not quietly become another evaluator. */
    public EvaluationVersions(@Value("${app.evaluation.default-version:v0}") String standard) { this.standard=known(standard); }

    public String standard() { return standard; }

    /** The chosen evaluator, or the default when nothing was chosen. */
    public String choose(String asked) { return asked==null || asked.isBlank() ? standard : known(asked); }

    private static String known(String name) {
        String value=name.strip().toUpperCase(Locale.ROOT);
        if ("LEGACY".equals(value)) return LEGACY;
        if (!ALL.contains(value)) throw new IllegalArgumentException("Choose evaluator v0, V1, V2 or V3.");
        return value;
    }

    /** For the selection on the page. V2 is shown with the exact version that runs now, which the page knows. */
    public Map<String,Object> list() {
        var result=new LinkedHashMap<String,Object>();
        result.put("defaultVersion",standard);
        result.put("legacyVersion",LEGACY);
        result.put("versions",List.of(
                Map.of("id",V0,"label","v"+V0_NOW+" – Context-Aware Evaluation","legacy",false),
                Map.of("id",LabEvaluationService.V2,"label","Legacy – Existing Evaluation","legacy",true),
                Map.of("id",LabEvaluationService.V1,"label","Legacy – V1","legacy",true),
                Map.of("id",LabEvaluationService.V3,"label","Legacy – V3","legacy",true)));
        return result;
    }
}
