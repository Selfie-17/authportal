# Lab evaluator v1: decisions and open questions

## Decided by uday
- Students see the **provisional marks and the feedback**, by email.
- **Each experiment gets its own D1–D5 marks** (out of 100). There's no single weighted total.
- The **lab manual is always given**.
- There are **three models**: Stage 1 reads the code, Stage 2 reads the handwritten report, and Stage 3 synthesizes. This thread covers the prompts for Stages 1 and 3. Stage 2 is defined only by its output contract (`report_transcription_schema.json`).

- **Writing standard: ASD-STE100.** The student view follows the full STE writing rules. The faculty view and the code reader follow the STE sentence rules, with technical terms permitted. `validate_output.py` checks sentence lengths.

## Still guesses (marked [GUESS] in the prompts)
1. **Average across experiments.** Stage 3 also reports the simple average of the experiment totals as a reference. Should it be dropped?
2. **Experiment not attempted** scores 0 on all five dimensions.
3. **Score bands** are 17–20, 13–16, 9–12, 5–8 and 0–4 for every dimension. Faculty may want a separate descriptor for each dimension.
4. **No code is executed.** Results come only from saved notebook outputs.
5. **Input format.** The calling code turns `.ipynb` files into numbered cells and adds line numbers before Stage 1 runs.
6. **Stage 1 sees the manual's experiment list** so it can suggest which experiment each group of cells belongs to. Stage 3 makes the final call.
7. **Stage 3 also gets the raw code**, so it can check Stage 1's claims. It does not get the report images, only the Stage 2 transcription.
8. **Handwriting.** Neatness and spelling are never penalised. If a passage is illegible, the requirement it covers becomes "cannot determine", gets lower confidence, and is flagged for faculty to read the original page.
9. **3 to 5 viva questions** per student. These are given once per student, not per experiment.
10. **Plagiarism or AI authorship.** The evaluator gives no verdicts and only flags what it can observe.
11. **Schema features.** The schemas use JSON Schema 2020-12 with `if/then`. Some strict structured-output modes reject `if/then`. If your model's mode does, I'll make a simpler copy and leave those checks to `validate_output.py`.

## Prompts per subject (from the syllabi uploaded on 21 Dec)
Each lab now has its own standalone code reader and evaluator in `prompts/<lab>/`, built from `lab_profiles/<lab>.md`. Six are done. DBMS and Python for Data Science will be added once their syllabi arrive.
12. **Web Technologies, CO10 (Servlets).** No servlet experiment is listed, so servlets are evaluated only if the manual includes one.
13. **ANN Lab language.** Exp 5 is MATLAB, and pattern net is MATLAB too. I assumed Python is accepted for the other experiments.
14. **ANN Lab Exp 9 ("Image Net").** I read this as AlexNet/ImageNet-trained models, with pretrained models allowed.
15. **ADS Python Lab.** I assumed built-ins that do the work for the student (sorted(), itertools.combinations) don't count as implementing the experiment, unless the manual allows them.
16. **Data Science Lab granularity.** Each of the 4 experiments is marked out of 100, with its sub-parts (a–e) as requirements. Would you rather mark each sub-part as its own experiment?
17. **Programme level.** ADS Python Lab and ANN Lab are M.Tech (confirmed). They expect deeper analysis, and surface-level observations get at most "good" in D3 and D4. The other four labs are B.Tech (confirmed).
