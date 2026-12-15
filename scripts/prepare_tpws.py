#!/usr/bin/env python3
"""Android no-root adaptation of original Slipgate lists and artwork.
Original Slipgate GPL-3.0; original Zapret tpws engine v72.13.
"""
import argparse,json,pathlib,re,shutil,struct

def prepare(source,engine,dest,jni):
    bundle=source/'resources/zapret'
    if not (bundle/'general.bat').is_file(): raise SystemExit('Missing original Slipgate bundle')
    dest.mkdir(parents=True,exist_ok=True)
    (dest/'lists').mkdir(exist_ok=True)
    (dest/'original').mkdir(exist_ok=True)
    for name in ('list-general.txt','list-google.txt','list-exclude.txt'):
        shutil.copy2(bundle/'lists'/name,dest/'lists'/name)
    # Original strategy catalog is retained for comparison, not represented as runnable tpws strategies.
    originals=[]
    for p in sorted(bundle.glob('general*.bat')):
        shutil.copy2(p,dest/'original'/p.name)
        originals.append(p.name)
    # tpws profiles are explicitly stream-only adaptations, not nfqws equivalents.
    rows=[
      {'id':'split1','title':'TCP split 1','args':['--split-pos=1']},
      {'id':'split2','title':'TCP split 2','args':['--split-pos=2']},
      {'id':'splitHost','title':'TCP split SNI / Host','args':['--split-pos=1,midsld']},
      {'id':'tlsRec','title':'TLS records + TCP split','args':['--tlsrec=midsld','--split-pos=1']},
      {'id':'disorder','title':'TCP disorder','args':['--split-pos=1,midsld','--disorder']},
      {'id':'oob','title':'TCP out-of-band','args':['--split-pos=1','--oob']},
    ]
    (dest/'catalog.json').write_text(json.dumps(rows,ensure_ascii=False),encoding='utf-8')
    (dest/'original'/'catalog.json').write_text(json.dumps(originals),encoding='utf-8')
    candidates=[p for p in engine.rglob('tpws') if 'android-arm64' in p.parts and p.is_file()]
    if not candidates: raise SystemExit('Official archive lacks Android ARM64 tpws')
    data=candidates[0].read_bytes()
    if data[:4]!=b'\x7fELF' or data[4]!=2 or struct.unpack_from('<H',data,18)[0]!=183:
        raise SystemExit('tpws is not ARM64 ELF')
    jni.mkdir(parents=True,exist_ok=True)
    # Executable must live in package-manager nativeLibraryDir, not writable app files.
    shutil.copy2(candidates[0],jni/'libtpws.so')
    for name in ('COPYRIGHT','THIRD-PARTY-NOTICES.md','LICENSE'):
        p=source/name
        if p.is_file(): shutil.copy2(p,dest/'original'/name)
    for p in engine.rglob('LICENSE.txt'):
        if p.is_file():
            shutil.copy2(p,dest/'original'/'zapret-LICENSE.txt');break
    art=source/'src/renderer/src/assets'
    for name in ('logo.png','logo_white.png','on_icon.svg','pause_icon.svg','map_darktheme.svg'):
        p=art/name
        if p.is_file(): shutil.copy2(p,dest.parent/name)
    print('Original strategies archived:',len(originals),'rootless tpws profiles:',len(rows),'ELF bytes:',len(data))

if __name__=='__main__':
    a=argparse.ArgumentParser()
    for x in ('source','engine','dest','jni'): a.add_argument('--'+x,type=pathlib.Path,required=True)
    n=a.parse_args();prepare(n.source,n.engine,n.dest,n.jni)
