package com.selva.authportal.service;

import org.springframework.stereotype.Service;

import java.util.*;

/** Puts both searches together: no text twice, this week before the whole subject, and not more than the model should read. */
@Service
public class ContextFusionService {
    /** kind: KNOWLEDGE or RELATION. status: VERIFIED for approved material, or that of the relationship. */
    public record Item(String ref,String kind,String text,String label,String source,String status,double score,boolean thisWeek,Long linkId) {}

    List<Item> fuse(List<KnowledgeStore.Hit> hits,List<ContextGraphService.Path> paths,int mostChars) {
        var items=new ArrayList<Item>();
        var texts=new HashSet<String>();
        int left=mostChars,number=0;
        var ordered=hits.stream().sorted(Comparator.comparing((KnowledgeStore.Hit h) -> h.workId()==0).thenComparing(h -> -h.similarity())).toList();
        for (var hit:ordered) {
            String text=hit.content().strip();
            if (text.length()>left || !texts.add(plain(text))) continue;
            left-=text.length();
            items.add(new Item("K"+(++number),"KNOWLEDGE",text,hit.label(),hit.sourceType()+"/"+hit.sourceId()+"#"+hit.part(),ContextGraphService.VERIFIED,
                    Math.round(hit.similarity()*1000)/1000.0,hit.workId()!=0,null));
        }
        number=0;
        for (var path:paths) {
            if (path.text().length()>left || !texts.add(plain(path.text()))) continue;
            left-=path.text().length();
            items.add(new Item("G"+(++number),"RELATION",path.text(),"Academic relationship",String.join("; ",path.sources()),path.status(),path.confidence(),true,path.linkId()));
        }
        return items;
    }

    private static String plain(String text) { return text.toLowerCase(Locale.ROOT).replaceAll("\\s+"," "); }
}
