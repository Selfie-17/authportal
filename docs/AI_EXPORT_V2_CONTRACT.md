# AI Evaluation Export API & Archive Contract (v2.0)

## Scope
Currently restricted to **`ADMIN`** (`@PreAuthorize("hasRole('ADMIN')")`). Legacy endpoints (`/api/academics/weeks/{id}/zip` and `/api/submissions/teacher/download-zip`) remain untouched.

## Endpoints (`/api/academics/ai-exports`)

| Method | Path | Purpose |
|---|---|---|
| `POST` | `/api/academics/ai-exports/filters` | Returns dependent server-authorized options (`sessionYears`, `semesters`, `branches`, `years`, `courses`, `sections`, `works`). |
| `POST` | `/api/academics/ai-exports/preview` | Returns read-only per-work metrics, aggregate totals (`distinctStudents` vs `studentAssignments`), warnings, and `snapshotHash`. |
| `POST` | `/api/academics/ai-exports/download` | Streams a single v2.0 ZIP (`Cache-Control: private, no-store`). Returns `409 Conflict` (`STALE_PREVIEW`) if `expectedSnapshotHash` no longer matches. |

## Archive Structure (`schema_version: "2.0"`)

```text
manifest.json
batches/{session}/Sem-{semester}/{branchSlug}/{yearLevel}/{courseSlug}/Sec-{sectionSlug}/Week-{weekPadded}__W{workId}/
  batch.json
  manual/
    lab_manual.pdf                    (or uniquely named files when multiple exist)
  submissions/{studentId}/
    metadata.json
    code/
      {safeOriginalFilename}
    report/
      report.pdf                      (or report_01.pdf, report_02.pdf when multiple exist)
```

## Filename Conventions
- Single batch: `RGUKT_{session}_Sem{sem}_{branch}_{year}_{course}_Sec{sec}_W{ww}_WID{workId}.zip`
- Multiple batches: `RGUKT_LabExport_{yyyyMMdd_HHmmss}_{batchCount}batches.zip`

## Machine-Readable JSON Rules
- UTF-8, `schema_version: "2.0"`, `snake_case` keys, ISO 8601 UTC timestamps (`+00:00` / `Z`).
- `null` for unavailable optional fields (including `lab_profile` when no explicit profile mapping exists).
- Never includes student emails, contact details, credentials, storage keys, or unrelated marks.
- Every file entry records `file_id` (or `resource_id`), `original_filename`, relative `path`, exact `size_bytes`, `content_type`, `sha256` (computed while streaming), and `order`.

## Python Analyser Integration Changes (Separate Repo)
1. Detect `manifest.json` at ZIP root (`schema_version == "2.0"`); keep legacy `studentId/fileId-filename` fallback intact.
2. Discover batches solely from `manifest.batches[].batch_path` (never by parsing folder names).
3. Load each batch's `batch.json`, iterate `students[]`, read `metadata_path` relative to the batch folder.
4. Resolve `code_files[].path` and `report_files[].path` relative to the student folder, and `manuals[].path` relative to the batch folder.
5. Verify `sha256` before evaluation and honour `submission_status` (`"submitted"`, `"incomplete"`, `"not_submitted"`) and `warnings[]`.
