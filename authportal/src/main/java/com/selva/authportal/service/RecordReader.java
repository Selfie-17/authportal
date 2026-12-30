package com.selva.authportal.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/**
 * Turns one handwritten record into saved text, page by page, for evaluator V3. A page that was read is saved at once and
 * never read again, so another try, a restart or a new evaluation asks Gemini only for what is still missing.
 */
@Slf4j
@Service
public class RecordReader {
    static final long LEASE_MS=300_000;
    /** A longer wait is not spent here: the student goes back to the queue, and others go on. */
    private static final long LONGEST_WAIT_MS=60_000;
    private static final int MAX_PAGES=200,TYPED_WORDS=50;

    record Pdf(String storageKey,String filename) {}
    /** note: what faculty must know about the choice of the PDF. */
    record Chosen(Path file,String note) {}
    record Extraction(String id,boolean reused) {}

    /** The document itself is the problem, so a person must look at it. */
    static class Unusable extends RuntimeException {
        Unusable(String message) { super(message); }
    }

    /** Not finished. Pages that were read are kept. again: a later try can work without any change. */
    static class Unfinished extends RuntimeException {
        final boolean again;
        final long waitMs;
        Unfinished(String message,boolean again,long waitMs) { super(message); this.again=again; this.waitMs=waitMs; }
    }

    /** Somebody else reads the same file now. Waiting for that is not a failed try. */
    static class Busy extends Unfinished {
        Busy() { super("The same record is being read for another evaluation.",true,5_000); }
    }

    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final StorageService storage;
    private final GeminiReader gemini;
    private final ExecutorService requests;
    /** After "too many requests" nobody asks before this moment. */
    private final AtomicLong pausedUntil=new AtomicLong();

    public RecordReader(JdbcTemplate db,ObjectMapper mapper,StorageService storage,GeminiReader gemini) {
        this.db=db;
        this.mapper=mapper;
        this.storage=storage;
        this.gemini=gemini;
        this.requests=Executors.newFixedThreadPool(gemini.concurrency,Thread.ofPlatform().name("gemini-",0).daemon().factory());
    }

    @PreDestroy
    void stop() { requests.shutdownNow(); }

    // ---- the PDF ----

    /** Of several PDFs the only handwritten one is used, as in V2. Two handwritten ones are never guessed between. */
    Chosen choose(List<Pdf> pdfs,Path folder) {
        if (pdfs.isEmpty()) throw new Unusable("Expected one PDF, found 0");
        var files=new ArrayList<Path>();
        for (int i=0;i<pdfs.size();i++) {
            Path file=folder.resolve("upload-"+i+".pdf");
            try (var in=storage.openStream(pdfs.get(i).storageKey())) { Files.copy(in,file); }
            catch (IOException | RuntimeException ex) { throw new Unfinished("The stored PDF could not be opened.",true,0); }
            files.add(file);
        }
        if (files.size()==1) return new Chosen(files.getFirst(),null);
        var scans=files.stream().filter(f -> !typed(f)).toList();
        if (scans.size()!=1) throw new Unusable("Expected one PDF, found "+files.size());
        var names=new StringJoiner(", ");
        for (int i=0;i<files.size();i++) if (!files.get(i).equals(scans.getFirst())) names.add(pdfs.get(i).filename());
        String note="More than one PDF was uploaded. Only the handwritten record was read. Check the typed PDF by hand: "+names+".";
        return new Chosen(scans.getFirst(),note.substring(0,Math.min(1000,note.length())));
    }

    private static boolean typed(Path pdf) {
        String text=run(List.of("/usr/bin/pdftotext",pdf.toString(),"-"),pdf.getParent());
        return text!=null && text.strip().split("\\s+").length>=TYPED_WORDS;
    }

    /** One file for each page, in order. */
    private static List<Path> split(Path pdf,Path folder) {
        String info=run(List.of("/usr/bin/pdfinfo",pdf.toString()),folder);
        var pages=info==null ? null : java.util.regex.Pattern.compile("(?m)^Pages:\\s+(\\d{1,6})\\s*$").matcher(info);
        if (pages==null || !pages.find() || Integer.parseInt(pages.group(1))<1) throw new Unusable("The record PDF is damaged or protected, so it could not be opened.");
        int count=Integer.parseInt(pages.group(1));
        if (count>MAX_PAGES) throw new Unusable("The record PDF has "+count+" pages. V3 reads up to "+MAX_PAGES+".");
        if (run(List.of("/usr/bin/pdfseparate",pdf.toString(),folder.resolve("page-%d.pdf").toString()),folder)==null)
            throw new Unusable("The record PDF is damaged or protected, so its pages could not be separated.");
        var files=new ArrayList<Path>();
        for (int page=1;page<=count;page++) files.add(folder.resolve("page-"+page+".pdf"));
        if (!files.stream().allMatch(Files::isRegularFile)) throw new Unusable("Not every page of the record PDF could be separated.");
        return files;
    }

    /** What the program wrote, or null when it failed. */
    private static String run(List<String> command,Path folder) {
        try {
            Path out=Files.createTempFile(folder,"out",".txt");
            var builder=new ProcessBuilder(command).redirectOutput(out.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
            builder.environment().clear();
            builder.environment().put("LC_ALL","C.UTF-8");
            var process=builder.start();
            if (!process.waitFor(60,TimeUnit.SECONDS)) { process.destroyForcibly(); return null; }
            return process.exitValue()==0 ? new String(Files.readAllBytes(out),StandardCharsets.UTF_8) : null;
        } catch (IOException ex) {
            return null;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    // ---- the reading ----

    /**
     * Reads what is still missing. alive: extends the claim of the caller and tells whether it still holds.
     * prepared gets the milliseconds that opening and separating the PDF took.
     */
    Extraction read(Path pdf,Path folder,String taskId,BooleanSupplier alive,java.util.function.LongConsumer prepared) {
        long start=System.nanoTime();
        byte[] data;
        try { data=Files.readAllBytes(pdf); } catch (IOException ex) { throw new Unfinished("The stored PDF could not be opened.",true,0); }
        String content=GeminiReader.sha(data),config=gemini.configSha();
        String id=find(content,config);
        if (id!=null && complete(id)) return new Extraction(id,true);
        var files=split(pdf,folder);
        prepared.accept((System.nanoTime()-start)/1_000_000);
        if (id==null) id=create(content,config,files.size());
        String lease=UUID.randomUUID().toString();
        long now=System.currentTimeMillis();
        // Two students with the same file, or the same file in two jobs: the second one waits and then uses the first reading.
        if (db.update("UPDATE lab_document_extractions SET lease_id=?,lease_until=? WHERE id=? AND lease_until<?",lease,now+LEASE_MS,id,now)==0)
            throw new Busy();
        try {
            readPages(id,lease,files,taskId,alive);
            return new Extraction(id,false);
        } finally {
            db.update("UPDATE lab_document_extractions SET lease_id=NULL,lease_until=0 WHERE id=? AND lease_id=?",id,lease);
        }
    }

    private String find(String content,String config) {
        return db.queryForList("SELECT id FROM lab_document_extractions WHERE content_sha=? AND config_sha=?",String.class,content,config).stream().findFirst().orElse(null);
    }

    private boolean complete(String id) {
        return "COMPLETED".equals(db.queryForObject("SELECT state FROM lab_document_extractions WHERE id=?",String.class,id));
    }

    private String create(String content,String config,int pages) {
        String id=UUID.randomUUID().toString();
        try {
            db.update("INSERT INTO lab_document_extractions(id,content_sha,config_sha,provider,model,config_json,state,page_count,created_ms) VALUES(?,?,?,?,?,?,'PENDING',?,?)",
                    id,content,config,GeminiReader.PROVIDER,gemini.model(),json(gemini.config()),pages,System.currentTimeMillis());
            return id;
        } catch (DuplicateKeyException ex) {
            return find(content,config);
        }
    }

    private void readPages(String id,String lease,List<Path> files,String taskId,BooleanSupplier alive) {
        db.update("UPDATE lab_document_extractions SET state='PROCESSING' WHERE id=?",id);
        db.batchUpdate("INSERT IGNORE INTO lab_extraction_pages(extraction_id,page,state) VALUES(?,?,'PENDING')",
                java.util.stream.IntStream.rangeClosed(1,files.size()).mapToObj(p -> new Object[]{id,p}).toList());
        var open=db.queryForList("SELECT page FROM lab_extraction_pages WHERE extraction_id=? AND state IN ('PENDING','FAILED') ORDER BY page",Integer.class,id);
        BooleanSupplier holding=() -> alive.getAsBoolean()
                && db.update("UPDATE lab_document_extractions SET lease_until=? WHERE id=? AND lease_id=?",System.currentTimeMillis()+LEASE_MS,id,lease)==1;
        var results=new ArrayList<Future<?>>();
        for (int page:open) results.add(requests.submit(() -> readPage(id,page,files.get(page-1),taskId,holding)));
        GeminiReader.Failure stop=null,again=null;
        for (var result:results) {
            try { result.get(); }
            catch (ExecutionException ex) {
                if (!(ex.getCause() instanceof GeminiReader.Failure failure)) throw new IllegalStateException("Page reading failed",ex.getCause());
                if (failure.kind==GeminiReader.Kind.STOP) stop=failure;
                else if (again==null || failure.waitMs>again.waitMs) again=failure;
            } catch (InterruptedException ex) {
                results.forEach(r -> r.cancel(true));
                Thread.currentThread().interrupt();
                throw new Unfinished("The portal was stopped.",true,0);
            }
        }
        if (stop==null && again==null) {
            db.update("UPDATE lab_document_extractions SET state='COMPLETED',finished_ms=? WHERE id=?",System.currentTimeMillis(),id);
            return;
        }
        db.update("UPDATE lab_document_extractions SET state='FAILED' WHERE id=?",id);
        int done=db.queryForObject("SELECT COUNT(*) FROM lab_extraction_pages WHERE extraction_id=? AND state IN ('OK','EMPTY','UNREAD')",Integer.class,id);
        var failure=stop!=null ? stop : again;
        throw new Unfinished(failure.getMessage()+" "+done+" of "+files.size()+" pages were read and are kept.",stop==null,failure.waitMs);
    }

    private void readPage(String id,int page,Path file,String taskId,BooleanSupplier holding) {
        byte[] data;
        try { data=Files.readAllBytes(file); } catch (IOException ex) { throw new IllegalStateException("Page file is missing",ex); }
        for (int attempt=1;;attempt++) {
            pause(pausedUntil.get()-System.currentTimeMillis());
            if (!holding.getAsBoolean()) throw interrupted();
            long at=System.currentTimeMillis(),start=System.nanoTime();
            try {
                var read=gemini.read(data);
                log(id,taskId,page,attempt,at,start,"ok",200,read.input(),read.output());
                String text=read.text();
                save(id,page,text.isBlank() ? "EMPTY" : "OK",text,read,raw(id,page,read.raw()));
                return;
            } catch (GeminiReader.Failure failure) {
                log(id,taskId,page,attempt,at,start,failure.result,failure.status,null,null);
                boolean last=attempt>gemini.retries;
                if (failure.kind==GeminiReader.Kind.UNREADABLE || last && Integer.valueOf(200).equals(failure.status)) {
                    save(id,page,"UNREAD",null,null,null);
                    return;
                }
                // Growing waits with some chance in them, so that pages do not all come back at the same moment.
                long wait=Math.max(failure.waitMs,(long) (Math.min(LONGEST_WAIT_MS,gemini.backoffMs<<(attempt-1))*(.5+ThreadLocalRandom.current().nextDouble()/2)));
                if (failure.kind==GeminiReader.Kind.STOP || last || wait>LONGEST_WAIT_MS || Thread.currentThread().isInterrupted()) {
                    save(id,page,"FAILED",null,null,null);
                    throw failure;
                }
                long until=System.currentTimeMillis()+wait;
                if ("rate_limited".equals(failure.result)) pausedUntil.accumulateAndGet(until,Math::max);
                pause(wait);
            }
        }
    }

    private static GeminiReader.Failure interrupted() {
        return new GeminiReader.Failure(GeminiReader.Kind.AGAIN,"interrupted","The reading was interrupted.",null,0);
    }

    private static void pause(long ms) {
        if (ms<=0) return;
        try { Thread.sleep(ms); }
        catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw interrupted(); }
    }

    private void save(String id,int page,String state,String text,GeminiReader.Page read,String raw) {
        db.update("UPDATE lab_extraction_pages SET state=?,text=?,blocks_json=?,unclear_json=?,raw_key=?,saved_ms=? WHERE extraction_id=? AND page=? AND state IN ('PENDING','FAILED')",
                state,text,read==null ? null : json(read.blocks()),read==null ? null : json(read.unclear()),raw,System.currentTimeMillis(),id,page);
    }

    /** Google's whole answer goes to the file storage. Losing it does not matter for the evaluation. */
    private String raw(String id,int page,String answer) {
        String key="evaluations/extractions/"+id+"/page-"+page+".json";
        byte[] data=answer.getBytes(StandardCharsets.UTF_8);
        try { return storage.storeFile(new ByteArrayInputStream(data),key,"application/json",data.length); }
        catch (IOException | RuntimeException ex) {
            log.warn("ai_ocr action=raw_answer result=not_saved extraction_id={} page={} error_type={}",id,page,ex.getClass().getSimpleName());
            return null;
        }
    }

    private void log(String id,String taskId,int page,int attempt,long at,long start,String result,Integer status,Long input,Long output) {
        db.update("INSERT INTO lab_extraction_calls(extraction_id,task_id,page,attempt,started_ms,duration_ms,result,http_status,input_tokens,output_tokens) VALUES(?,?,?,?,?,?,?,?,?,?)",
                id,taskId,page,attempt,at,(System.nanoTime()-start)/1_000_000,result,status,input,output);
    }

    private String json(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("Cannot encode page",ex); }
    }

    /** After a restart nobody holds a reading any more. */
    void release() { db.update("UPDATE lab_document_extractions SET lease_id=NULL,lease_until=0 WHERE lease_id IS NOT NULL"); }

    /** Pages without text are read again at the next try. Good pages stay. */
    void readAgain(String id) {
        db.update("UPDATE lab_extraction_pages SET state='PENDING' WHERE extraction_id=? AND state IN ('UNREAD','FAILED')",id);
        db.update("UPDATE lab_document_extractions SET state='PENDING' WHERE id=? AND lease_id IS NULL",id);
    }
}
