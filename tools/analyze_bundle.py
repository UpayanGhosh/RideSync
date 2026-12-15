#!/usr/bin/env python3
"""Verify and summarize a RideSync phone export without extracting archive members."""
import argparse
import hashlib
import json
from collections import Counter, defaultdict
from pathlib import Path
from zipfile import ZipFile

def analyze(path):
    sessions=defaultdict(list)
    with ZipFile(path) as archive:
        members=archive.infolist()
        names=[p.filename for p in members]
        if len(names)!=len(set(names)) or len(names)>20 or sum(p.file_size for p in members)>64*1024*1024:
            raise ValueError('Duplicate, oversized or unexpectedly large archive')
        for name in names:
            if name.startswith('/') or '..' in Path(name).parts:
                raise ValueError('Unsafe archive member name')
        hashes=json.loads(archive.read('sha256.json'))
        if set(hashes)!=(set(names)-{'sha256.json'}):
            raise ValueError('Integrity manifest does not cover exactly all members')
        for name,digest in hashes.items():
            if hashlib.sha256(archive.read(name)).hexdigest()!=digest:
                raise ValueError('SHA-256 mismatch: '+name)
        device=json.loads(archive.read('device.json'))
        for name in sorted(names):
            if name.startswith('logs/') and name.endswith('.jsonl'):
                for number,line in enumerate(archive.read(name).decode('utf-8').splitlines(),1):
                    if not line.strip(): continue
                    try:
                        record=json.loads(line)
                        if record.get('schema')!=1 or not isinstance(record['elapsed_ms'],(int,float)) or not isinstance(record['data'],dict):
                            raise ValueError('Unsupported record schema')
                        sessions[record['session']].append(record)
                    except (ValueError,KeyError,TypeError) as e:
                        raise ValueError(f'Invalid log record in {name}:{number}') from e
    report={'integrity':'verified','bundle_sha256':hashlib.sha256(Path(path).read_bytes()).hexdigest(),'device':device,'application_events':dict(Counter(r['event'] for r in sessions.get('application',[]))),'sessions':[],'limit':'Phone-side evidence only; TFT display/reception is not established.'}
    for identity,records in sessions.items():
        if identity=='application': continue
        records.sort(key=lambda r:r['elapsed_ms'])
        samples=[r for r in records if r['event']=='pipeline.sample']
        markers=[r for r in records if r['event']=='user.issue_marked']
        errors=[r for r in records if r['event']=='error']
        report['sessions'].append({
            'session':identity,'records':len(records),'events':dict(Counter(r['event'] for r in records)),
            'start_record_present':any(r['event']=='session.started' for r in records),
            'end_record_present':any(r['event']=='session.ended' for r in records),
            'last_pipeline_sample':samples[-1] if samples else None,
            'locked_samples':sum(r['data'].get('locked') is True for r in samples),
            'errors':[{'at':r['at'],**r['data']} for r in errors][-10:],
            'issue_windows':[{'marker_at':marker['at'],'events':[r for r in records if abs(r['elapsed_ms']-marker['elapsed_ms'])<=10_000][:80]} for marker in markers][-5:],
        })
    return report

if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('zip',type=Path)
    parser.add_argument('--output',type=Path)
    args=parser.parse_args()
    try:
        result=analyze(args.zip)
    except Exception as error:
        raise SystemExit(str(error))
    if args.output:
        args.output.write_text(json.dumps(result,indent=2)+'\n')
    print(json.dumps({'integrity':result['integrity'],'bundle_sha256':result['bundle_sha256'],'sessions':[{'id':s['session'],'records':s['records'],'started':s['start_record_present'],'ended':s['end_record_present'],'locked_samples':s['locked_samples'],'errors':len(s['errors'])} for s in result['sessions']],'report':str(args.output) if args.output else None,'limit':result['limit']},indent=2))
