package com.selva.authportal.service;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Approved teaching material with its vectors. Never student work. Every call can throw; the caller records that as FAILED. */
public interface KnowledgeStore {
    /** Where a chunk belongs. workId 0 means the whole subject. */
    record Scope(String institution,long courseId,int semester,long workId) {}
    record Key(String sourceType,String sourceId,int part) {}
    record Chunk(Key key,String label,String content,String sha,float[] vector) {}
    record Hit(String sourceType,String sourceId,int part,String label,String content,String sha,long workId,double similarity) {}

    /** Null when it can be used. Otherwise a sentence for the administrator, without addresses or passwords. */
    String unavailable();

    /** The content that is stored with a vector of this model. */
    Map<Key,String> known(Scope scope,String model);

    void save(Scope scope,String model,List<Chunk> chunks);

    /** Takes away what is no longer in the material of this scope. */
    void keepOnly(Scope scope,String model,Set<Key> present);

    /** The nearest approved chunks of this week and of its subject, best first. */
    List<Hit> search(Scope scope,String model,float[] query,int limit);
}
