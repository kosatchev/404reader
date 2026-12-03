#!/usr/bin/env python3
"""Compare isolated release builds; touches only app.reader404.benchold/benchnew."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from pathlib import Path
import argparse, datetime, hashlib, json, re, statistics, subprocess, time
from release_config import CHECKS
ROOT=Path(__file__).resolve().parents[2]
p=argparse.ArgumentParser();p.add_argument('--serial',required=True);p.add_argument('--adb',type=Path,required=True);p.add_argument('--resume',action='store_true');args=p.parse_args()
adb=[str(args.adb.resolve()),'-s',args.serial]
work=ROOT/'.cache/compose-migration/performance'
def run(*command,timeout=90):
    result=subprocess.run([*adb,*command],capture_output=True,text=True,check=True,timeout=timeout)
    return result.stdout+result.stderr

def call(package,method,arg=None):
    command=['shell','content','call','--uri','content://'+package+'.bench','--method',method]
    if arg is not None:command+=['--arg',str(arg)]
    output=run(*command)
    assert 'result={' in output,output
    return json.JSONDecoder().raw_decode(output.split('result=',1)[1])[0]

def until(operation,seconds=40):
    deadline=time.monotonic()+seconds
    while time.monotonic()<deadline:
        value=operation()
        if value:return value
        time.sleep(.15)
    raise AssertionError('Benchmark timed out')

checkpoint=work/'comparison-checkpoint.json'
previous=json.loads(checkpoint.read_text()) if args.resume else None
if previous: assert previous['serial']==args.serial
builds={}
def saveCheckpoint(stage):
    checkpoint.write_text(json.dumps({'serial':args.serial,'stage':stage,'builds':builds},indent=2)+'\n')
for label in ['old','new']:
    directory=work/label;metadata=json.loads((directory/'benchmark-provenance.json').read_text())
    apk=directory/'app/build/outputs/apk/release/app-release.apk'
    package='app.reader404.bench'+label
    assert metadata['package']==package
    # These two packages contain only our generated measurement fixtures.
    if run('shell','pm','path',package).strip():run('uninstall',package)
    run('install','-r',str(apk),timeout=180)
    setup=call(package,'prepare')
    builds[label]={'metadata':metadata,'apkSha256':hashlib.sha256(apk.read_bytes()).hexdigest(),'fixtures':setup['directory'],'cases':{}}
    if previous:
        assert previous['builds'][label]['apkSha256']==builds[label]['apkSha256'], 'Cannot resume measurements from a different APK'
        builds[label]['cases']=previous['builds'][label]['cases']
assert builds['old']['metadata']['fixtureSha256']==builds['new']['metadata']['fixtureSha256']
assert builds['old']['metadata']['measurementProviderSha256']==builds['new']['metadata']['measurementProviderSha256']
cases=[('pdf','reader.pdf','application/pdf'),('solid-cbr','solid5.cbr','application/vnd.comicbook-rar'),('large-raster','large/1.png','image/png'),('mixed-1002','media/1.jpg','image/jpeg'),('video','media/1001.mp4','video/mp4'),('animation','media/1002.gif','image/gif')]
# Alternate builds within each case to reduce ordering/temperature bias; no thermal settings change.
for name,relative,mime in cases:
    if all(len(builds[label]['cases'].get(name,{}).get('cold',[]))==3 and 'gestures' in builds[label]['cases'].get(name,{}) for label in ['old','new']):
        print('Resumed completed case',name,flush=True);continue
    for label in ['old','new']: builds[label]['cases'][name]={'cold':[]}
    for trial in range(3):
        for label in (['old','new'] if trial%2==0 else ['new','old']):
            package='app.reader404.bench'+label;build=builds[label]
            run('shell','am','force-stop',package)
            launch=run('shell','am','start','-W','-a','android.intent.action.VIEW','-d','file://'+build['fixtures']+'/'+relative,'-t',mime,'-n',package+'/app.reader404.MainActivity')
            metrics=until(lambda: (value if (value:=call(package,'metrics'))['readyMs']>=0 and value['foreground'] and value['documentReady'] else None))
            time.sleep(1)
            stable=call(package,'metrics')
            times={key:int(value) for key,value in re.findall(r'(ThisTime|TotalTime|WaitTime):\s*(\d+)',launch)}
            build['cases'][name]['cold'].append({'amStart':times,'providerToReadyMs':metrics['readyMs'],'stablePssKb':stable['pssKb'],'nativeHeapBytes':stable['nativeHeapBytes'],'javaHeapBytes':stable['javaHeapBytes']})
            if trial==2:
                call(package,'fit');time.sleep(.7)
                beforeGesture=call(package,'metrics')
                call(package,'reset');memory=[beforeGesture['pssKb']]
                zoomSamples=[beforeGesture['viewportZoom']]
                for index,action in enumerate(['scroll']*8+['pinch']*3+['scroll']*4):
                    saveCheckpoint({'case':name,'build':label,'action':action,'index':index})
                    call(package,action);time.sleep(.4)
                    sample=call(package,'metrics');memory.append(sample['pssKb']);zoomSamples.append(sample['viewportZoom'])
                gesture=call(package,'metrics')
                assert gesture['frames'] > 0, (label,name,'No rendered gesture frames')
                assert max(zoomSamples)>zoomSamples[0]+.05, (label,name,'Pinches did not change zoom',zoomSamples)
                orientation=gesture['orientation'];target=0 if orientation==1 else 1
                before=time.monotonic();call(package,'rotate',target)
                until(lambda:(m:=call(package,'metrics'))['orientation']!=orientation and m['foreground'] and m['documentReady'])
                time.sleep(.5)
                rotated=call(package,'metrics')
                call(package,'rotate',1 if orientation==1 else 0)
                until(lambda:(m:=call(package,'metrics'))['orientation']==orientation and m['foreground'] and m['documentReady'])
                build['cases'][name]['gestures']={'initialZoom':zoomSamples[0],'maxZoom':max(zoomSamples),'sequence':'Fit, then 8 scrolls, 3 pinches, 4 scrolls; 340 ms injected touch each','frameCount':gesture['frames'],'frameP50Ms':gesture['frameP50Ms'],'frameP95Ms':gesture['frameP95Ms'],'over16_67Ms':gesture['over16_67Ms'],'peakSampledPssKb':max(memory),'rotatedPssKb':rotated['pssKb'],'orientationRoundTripMs':round((time.monotonic()-before)*1000)}
            saveCheckpoint({'case':name,'build':label,'trial':trial+1})
            print(label,name,trial+1,build['cases'][name]['cold'][-1],flush=True)
            if trial==2:print('Gestures',label,name,build['cases'][name]['gestures'],flush=True)
for build in builds.values():
    for case in build['cases'].values():
        case['medianProviderToReadyMs']=statistics.median(t['providerToReadyMs'] for t in case['cold'])
        case['medianStablePssKb']=statistics.median(t['stablePssKb'] for t in case['cold'])
result={'status':'measured','date':datetime.datetime.now(datetime.timezone.utc).isoformat(),'serial':args.serial,'model':run('shell','getprop','ro.product.model').strip(),'android':run('shell','getprop','ro.build.version.release').strip(),'builds':builds,'method':{'variants':'release, minify disabled in both; separate benchmark packages, own fixture storage','cold':'force-stop each benchmark process, explicit document Intent, am start -W plus time from benchmark provider onCreate to ready flag; not first decoded pixel','memory':'PSS, native and Java heaps; sampled peak is a lower bound','frames':'Window FrameMetrics TOTAL_DURATION, fixed 16.67 ms reference; excludes frames not reported by platform','fixtures':'same PDF, solid RAR5 CBR, generated 6000x9000 PNG, 1000 JPEG+MP4+GIF mixed directory','gestureValidation':'Fit before each gesture sequence; require changed zoom and nonzero rendered frames', 'iterations':3,'ordering':'alternated baseline/candidate within each case','limits':'single physical phone, no controlled CPU/GPU frequency or thermal state; exploratory comparison, not a universal performance guarantee','userLibrary':'not accessed or cleared'}}
output=ROOT/CHECKS/'performance-comparison.json';output.parent.mkdir(parents=True,exist_ok=True);output.write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')
print(output)
