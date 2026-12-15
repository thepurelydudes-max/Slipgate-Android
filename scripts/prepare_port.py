#!/usr/bin/env python3
"""Adapt the original Slipgate BAT strategy catalog to Linux nfqws.
Original: tenstepsbeforedecay/Slipgate, tag 1.9.1; GPL-3.0.
Android adaptation, 2026-12-15. No third-party Android application source.
"""
import argparse, json, pathlib, re, shutil

ARG = re.compile(r'--[a-zA-Z0-9-]+(?:=(?:"[^"]*"|[^\s^]+))?')
PORT = re.compile(r'\d+(?:-\d+)?\Z')
VARIABLE = re.compile(r'%[^%]+%')

def ports(value):
    out=[]
    for p in value.split(','):
        if p in ('%GameFilterTCP%','%GameFilterUDP%',''): continue
        if not PORT.fullmatch(p): raise ValueError('unsupported port: '+p)
        n=list(map(int,p.split('-')))
        if not (1<=n[0]<=n[-1]<=65535): raise ValueError('invalid port: '+p)
        if p not in out: out.append(p)
    return out

def convert(text, available):
    # Only parse arguments of the original winws command; never execute BAT.
    m=re.search(r'(?im)^[^\r\n]*?%BIN%winws(?:\.exe)?"?[ \t]+(--[^\r\n]+)',text)
    if not m: raise ValueError('winws invocation not found')
    lines=text[m.start(1):].splitlines()
    command=[]
    for line in lines:
        command.append(line)
        if not line.rstrip().endswith('^'): break
    raw=ARG.findall('\n'.join(command))
    if not raw: raise ValueError('empty strategy')
    tcp=[]; udp=[]; groups=[[]]
    for a in raw:
        k, sep, v=a.partition('=')
        v=v.strip('"')
        if k=='--wf-tcp': tcp=ports(v); continue
        if k=='--wf-udp': udp=ports(v); continue
        if k.startswith('--wf-'): raise ValueError('unsupported WinDivert filter: '+k)
        if k=='--new': groups.append([]); continue
        groups[-1].append((k,sep,v))
    args=[]
    for group in groups:
        if not group: continue
        # Original game profiles are optional and disabled by default.
        if any('%GameFilter' in v for k,s,v in group): continue
        mapped=[]
        for k,sep,v in group:
            if k in ('--filter-tcp','--filter-udp'):
                for p in ports(v):
                    dst=tcp if k.endswith('tcp') else udp
                    if p not in dst: dst.append(p)
            is_bin='%BIN%' in v
            v=v.replace('%BIN%','bin/').replace('%LISTS%','lists/').replace('\\','/')
            if VARIABLE.search(v): raise ValueError('unresolved variable '+v)
            if is_bin and k.startswith('--dpi-desync-') and v.startswith('bin/'):
                # nfqws uses @filename for binary patterns in current releases.
                v='@'+v
            if (v.startswith(('lists/','bin/','@bin/')) and v.lstrip('@') not in available):
                raise ValueError('missing original resource '+v)
            mapped.append(k+(sep+v if sep else ''))
        if args: args.append('--new')
        args.extend(mapped)
    if not args or not (tcp or udp): raise ValueError('empty Linux profile')
    return args,tcp,udp

def prepare(source, engine, dest):
    bundle=source/'resources/zapret'
    if not (bundle/'general.bat').is_file(): raise SystemExit('Missing original Slipgate strategy bundle')
    dest.mkdir(parents=True,exist_ok=True)
    (dest/'lists').mkdir(exist_ok=True); (dest/'bin').mkdir(exist_ok=True)
    for p in (bundle/'lists').glob('*.txt'):
        shutil.copy2(p,dest/'lists'/p.name)
    for p in (bundle/'bin').glob('*.bin'):
        shutil.copy2(p,dest/'bin'/p.name)
    for name in ('list-general-user.txt','list-exclude-user.txt','ipset-exclude-user.txt'):
        (dest/'lists'/name).touch(exist_ok=True)
    available={str(p.relative_to(dest)) for p in dest.rglob('*') if p.is_file()}
    (dest/'profiles').mkdir(exist_ok=True)
    (dest/'original').mkdir(exist_ok=True)
    catalog=[]
    for i,p in enumerate(sorted(bundle.glob('general*.bat'),key=lambda p:(p.name!='general.bat',p.name))):
        ident=str(i)
        text=p.read_text(encoding='utf-8-sig',errors='strict')
        shutil.copy2(p,dest/'original'/p.name)
        row={'id':ident,'title':p.stem,'file':p.name,'compatible':False}
        try:
            a,t,u=convert(text,available)
            (dest/'profiles'/(ident+'.args')).write_text('\n'.join(a)+'\n',encoding='utf-8')
            (dest/'profiles'/(ident+'.tcp')).write_text('\n'.join(t)+'\n',encoding='utf-8')
            (dest/'profiles'/(ident+'.udp')).write_text('\n'.join(u)+'\n',encoding='utf-8')
            row.update(compatible=True,tcp=t,udp=u,argumentCount=len(a))
        except ValueError as exc:
            row['reason']=str(exc)
            print('Skipped',p.name,':',exc)
        catalog.append(row)
    if not any(x['compatible'] for x in catalog): raise SystemExit('No convertible original strategies')
    (dest/'catalog.json').write_text(json.dumps(catalog,ensure_ascii=False),encoding='utf-8')
    # Only original engine binaries, not another Android VPN project.
    candidates=[p for p in engine.rglob('nfqws') if 'android-arm64' in p.parts and p.is_file()]
    if not candidates: raise SystemExit('Official archive lacks Android ARM64 nfqws')
    shutil.copy2(candidates[0],dest/'nfqws')
    for name in ('COPYRIGHT','THIRD-PARTY-NOTICES.md','LICENSE'):
        p=source/name
        if p.is_file(): shutil.copy2(p,dest/'original'/name)
    # Use original Slipgate artwork, not recreated icons.
    art=source/'src/renderer/src/assets'
    for name in ('logo.png','logo_white.png','on_icon.svg','pause_icon.svg','map_darktheme.svg'):
        p=art/name
        if p.is_file(): shutil.copy2(p,dest.parent/name)
    print('Original strategies:',len(catalog),'convertible:',sum(x['compatible'] for x in catalog))
if __name__=='__main__':
    a=argparse.ArgumentParser()
    a.add_argument('--source',type=pathlib.Path,required=True)
    a.add_argument('--engine',type=pathlib.Path,required=True)
    a.add_argument('--dest',type=pathlib.Path,required=True)
    ns=a.parse_args()
    prepare(ns.source,ns.engine,ns.dest)
