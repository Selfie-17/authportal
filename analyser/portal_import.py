"""Verify an authportal AI Evaluation Export v2.0 and make private weekly inboxes."""
import argparse
from hashlib import sha256
from html import escape
import json
import re
from pathlib import Path
import subprocess
import tempfile
import zipfile
import weekly

MATERIAL={'.txt','.md','.c','.h','.cpp','.java','.py','.html','.css','.js','.sql','.csv','.ipynb'}

def require(test, message):
    if not test:
        raise ValueError(message)

def positive(n):
    return type(n) is int and n>0

def write(path,data):
    path.write_text(json.dumps(data,indent=2,ensure_ascii=False),encoding="utf-8")

class Archive:
    def __init__(self,z):
        self.z=z
        self.entries={}
        self.used=set()
        names=set()
        entries=z.infolist()
        require(len(entries)<=20000 and sum(e.file_size for e in entries)<=weekly.MAX_BATCH,
                "Export exceeds 20,000 entries or 2 GiB expanded. Filter to fewer assignments.")
        for entry in entries:
            name=weekly._name(entry)
            require(name.casefold() not in names,"Duplicate archive path")
            names.add(name.casefold())
            if not entry.is_dir():
                self.entries[name]=entry

    def take(self,path):
        require(path in self.entries and path not in self.used, f"Missing or reused entry {path}")
        self.used.add(path)
        return self.entries[path]

    def read(self,path):
        entry=self.take(path)
        require(entry.file_size<=8*1024**2, "Excessive JSON size")
        data=json.loads(self.z.read(entry))
        require(data.get('schema_version')=='2.0', "Use the portal's AI Evaluation Export v2.0")
        return data

    def file(self,parent,kind,record,dest=None):
        sub=record['path']
        require(sub.startswith(kind+'/') and sub.count('/')==1, "Wrong file location")
        entry=self.take(parent+'/'+sub)
        require(record['size_bytes']==entry.file_size, "File size mismatch")
        digest=sha256()
        with self.z.open(entry) as src:
            for buf in iter(lambda:src.read(1024*1024),b''):
                digest.update(buf)
                if dest is not None:
                    dest.write(buf)
        require(record['sha256']==digest.hexdigest(),f"SHA-256 mismatch: {entry.filename}")
        return entry

def load_student(archive,root,base,work,ref,file_ids):
    sid=ref['student_id']
    require(weekly.STUDENT.fullmatch(sid),"Invalid student ID")
    rel=ref['metadata_path']
    # The portal collapses consecutive hyphens in path slugs.
    slug=re.sub('-+','-',sid).strip('-')
    require(rel==f'submissions/{slug}/metadata.json',"Student path mismatch")
    meta=archive.read(base+'/'+rel)
    status=meta['submission_status']
    require(meta['student_id']==sid and meta['work_id']==work and ref['submission_status']==status,
            "Student, work or status mismatch")
    require(status in ('submitted','not_submitted','incomplete'),"Unknown hand-in status")
    files=[]
    for kind in ('code','report'):
        for rec in meta[kind+'_files']:
            fid=rec['file_id']
            require(positive(fid) and fid not in file_ids, "Duplicate or invalid file ID")
            file_ids.add(fid)
            entry=archive.file(base+'/submissions/'+slug,kind,rec)
            require((Path(entry.filename).suffix.lower()=='.pdf')==(kind=='report'),"Unexpected PDF classification")
            files.append((fid,Path(entry.filename).name,entry))
    if status=='not_submitted':
        require(not files and meta['handin_id'] is None and meta['revision'] is None,"Conflicting absent submission")
        row=dict(student_id=sid,status='not_submitted',issues=['Not submitted'],pdf=None,code=[],files=[])
    else:
        require(positive(meta['handin_id']) and positive(meta['revision']),"Missing hand-in or revision ID")
        row=weekly._prepare_student(archive.z,root,sid,files,structured=True)
        if status=='incomplete' or meta['missing_required_pdf'] or meta['missing_required_code']:
            row['issues'].append('Portal marked required work incomplete')
        row['issues'].extend(meta.get('warnings',[]))
        if row['issues']:
            row['status']='needs_review'
    row['portal']=meta
    return row

def load_work(archive,root,manifest,ref,file_ids):
    path=ref['batch_path']
    require(path.startswith('batches/') and path.endswith('/batch.json'),"Unexpected batch path")
    base=path.rsplit('/',1)[0]
    b=archive.read(path)
    for k in ('work_id','lab_id','section_id','course_id'):
        require(positive(b[k]) and b[k]==ref[k], "Batch identifier mismatch")
    work=b['work_id']
    folder=root/f'work-{work}'
    folder.mkdir(mode=0o700)
    designated=[m for m in b['manuals'] if m['role']=='LAB_MANUAL']
    notes=list(b.get('warnings',[]))
    for m in b['manuals']:
        if len(designated)==1 and m is designated[0] and m['path'].lower().endswith('.pdf'):
            pdf=folder/'manual.pdf'
            with pdf.open('xb') as dst:
                archive.file(base,'manual',m,dst)
            try:
                subprocess.run(['/usr/bin/pdftotext','-layout',str(pdf.resolve()),str((folder/'manual-candidate.txt').resolve())],
                               timeout=60,check=True)
                if not (folder/'manual-candidate.txt').read_text().strip():
                    notes.append('Scanned manual needs transcription')
            except (OSError,subprocess.SubprocessError):
                notes.append('Manual needs manual text extraction')
        elif Path(m['path']).suffix.lower() in MATERIAL and m['size_bytes']<=200_000:
            # Evaluator v0 reads the teacher's other texts for the week as well. The other evaluators leave them out.
            material=folder/'materials'
            material.mkdir(mode=0o700,exist_ok=True)
            with (material/f"{m['order']:03}-{Path(m['path']).name}").open('xb') as dst:
                archive.file(base,'manual',m,dst)
        else:
            archive.file(base,'manual',m)
    if not (folder/'manual.pdf').exists():
        notes.append('Select or supply the assigned manual')
    if not b.get('lab_profile'):
        notes.append('Select the subject profile before grading')
    (folder/'instructions.txt').write_text(b.get('instructions') or '')
    refs=b['students']
    require(len({x['student_id'].casefold() for x in refs})==len(refs),"Duplicate student in work")
    rows=[load_student(archive,folder,base,work,r,file_ids) for r in refs]
    course=b['course_code'] or b['course_name']
    context={k:v for k,v in b.items() if k not in ['students','instructions']}
    context.update(export_id=manifest['export_id'],snapshot_hash=manifest['snapshot_hash'])
    write(folder/'manifest.json',dict(course=course,week=b['week_number'],semester=b['semester'],
                                     work_id=work,portal=context,students=rows))
    title=f"{b['academic_session']} · Sem {b['semester']} · {b['branch']} {b['year_level']} · {course} · Sec {b['section_name']} · Week {b['week_number']} · W{work}"
    counts={k:sum(row['status']==k for row in rows) for k in ('ready','needs_review','not_submitted')}
    (folder/'index.html').write_text('<meta charset="utf-8"><h2>'+escape(title)+'</h2><p>Run the scan step to review records.</p>'+
         ''.join(f"<p>{escape(r['student_id'])} · {escape(r['status'])} · {escape(' / '.join(r['issues']))}</p>" for r in rows))
    return dict(work_id=work,title=title,folder=folder.name,**counts,notes=notes)

def prepare_export(path,out):
    out=Path(out)
    require(not out.exists(),"Choose a new output directory")
    require(Path(path).stat().st_size<=weekly.MAX_BATCH,'Export exceeds 2 GiB')
    out.parent.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(dir=out.parent) as td,zipfile.ZipFile(path) as z:
        root=Path(td)/'inbox'
        root.mkdir(mode=0o700)
        a=Archive(z)
        manifest=a.read('manifest.json')
        batches=manifest['batches']
        require(len(batches)==manifest['batch_count'] and batches, "Unexpected batch count")
        require(len(set(x['work_id'] for x in batches))==len(batches),"Repeated assignment")
        file_ids=set()
        items=[load_work(a,root,manifest,b,file_ids) for b in batches]
        require(set(a.entries)==a.used,"Unlisted files in archive")
        write(root/'export.json',manifest)
        write(root/'summary.json',items)
        html='<meta charset="utf-8"><title>RGUKT export</title><style>body{font:16px/1.6 system-ui;max-width:940px;margin:4% auto;color:#173747}a{color:#075e58}</style><h1>RGUKT · Imported assignments</h1>'
        for item in items:
            html+=f"""<h3><a href="{item['folder']}/index.html">{escape(item['title'])}</a></h3>
            <p>{item['ready']} ready for transcription · {item['needs_review']} need review · {item['not_submitted']} not submitted<br>
            {escape(' · '.join(item['notes']))}</p>"""
        (root/'index.html').write_text(html)
        root.rename(out)
    return items

if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('zip',type=Path)
    p.add_argument('out',type=Path)
    args=p.parse_args()
    try:
        for item in prepare_export(args.zip,args.out):
            print(item['folder'],item['title'],item['ready'],'ready')
        print(args.out/'index.html')
    except (OSError,ValueError,KeyError,TypeError,AttributeError,zipfile.BadZipFile) as error:
        p.error(str(error))
