#!/usr/bin/env python3
"""Prepare two isolated release source copies with the same measurement-only provider."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from pathlib import Path
from android_environment import sdk_home
from local_signing import secret_directory
import build_info as bi
import argparse, hashlib, json, shutil, zipfile
ROOT=Path(__file__).resolve().parents[2]
p=argparse.ArgumentParser();p.add_argument('--label',choices=['old','new'],required=True);p.add_argument('--baseline-dir',type=Path,default=ROOT/'artifacts/0.18.0');a=p.parse_args()
out=ROOT/'.cache/compose-migration/performance'/a.label
assert not out.exists(), 'Use the existing prepared copy, or a new reviewed experiment directory.'
if not all((a.baseline_dir/name).is_file() for name in ['404reader-0.18.0.apk','404reader-0.18.0-sources.zip']):
    raise SystemExit('Provide the verified 0.18.0 baseline bundle with --baseline-dir before preparing a measurement copy.')
out.mkdir(parents=True)
if a.label=='old':
    archive=a.baseline_dir/'404reader-0.18.0-sources.zip'
    with zipfile.ZipFile(archive) as z:
        for item in z.infolist():
            parts=Path(item.filename).parts
            if parts and parts[0]=='404reader-0.18.0': parts=parts[1:]
            if not parts or '..' in parts or parts[0] not in ['app','third_party','gradle','gradlew','gradlew.bat','build.gradle','settings.gradle','build.gradle.kts','settings.gradle.kts','gradle.properties','tools']: continue
            if item.is_dir():continue
            dest=out.joinpath(*parts);dest.parent.mkdir(parents=True,exist_ok=True);dest.write_bytes(z.read(item))
    baseline={'archiveSha256':hashlib.sha256(archive.read_bytes()).hexdigest(),'version':'0.18.0','versionCode':25}
else:
    for name in ['app/src','third_party','gradle','tools']:
        shutil.copytree(ROOT/name,out/name)
    for name in ['gradlew','gradlew.bat','build.gradle.kts','settings.gradle.kts','gradle.properties','app/build.gradle.kts']:
        dest=out/name;dest.parent.mkdir(parents=True,exist_ok=True);shutil.copy2(ROOT/name,dest)
    public=bi.bootstrap(ROOT)
    baseline={'version':public['versionName'],'versionCode':int(public['versionCode'])}
    entries=[{'path':str(p.relative_to(ROOT)),'sha256':hashlib.sha256(p.read_bytes()).hexdigest()} for p in sorted((ROOT/'app/src/main').rglob('*')) if p.is_file()]
    baseline['productionSourceSha256']=hashlib.sha256(json.dumps(entries,sort_keys=True,separators=(',',':')).encode()).hexdigest()
    baseline['productionSourceHashAlgorithm']='SHA256 of sorted app/src/main path+sha256 entries, JSON sort_keys=True separators=(comma,colon)'
(out/'gradlew').chmod(0o755)
(out/'local.properties').write_text('sdk.dir='+str(sdk_home(ROOT))+'\n')
(out/'.signing').symlink_to(secret_directory(),target_is_directory=True)
source=out/'app/src/benchmark/java/app/reader404/BenchProvider.java';source.parent.mkdir(parents=True);shutil.copy2(ROOT/'tools/probes/performance/BenchProvider.java',source)
manifest=out/'app/src/benchmark/AndroidManifest.xml'
manifest.write_text('<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application><provider android:name=".BenchProvider" android:authorities="${applicationId}.bench" android:exported="true"/></application></manifest>')
assets=out/'app/src/benchmark/assets/benchmark';assets.mkdir(parents=True)
for origin,dest in [('pdf/reader.pdf','reader.pdf'),('comics/solid5.cbr','solid5.cbr'),('images/2.jpg','2.jpg'),('images/15.gif','15.gif'),('video/2.mp4','2.mp4')]:
    source=ROOT/'testdata'/origin
    if not source.is_file(): raise SystemExit('Missing benchmark fixture: '+str(source))
    shutil.copy2(source,assets/dest)
# Deterministic 54-megapixel raster stresses windowed decoding without a large archive.
import zlib, struct
encoder=zlib.compressobj(6);parts=[]
for y in range(9000):
    color=bytes((32+(y//64)%192,64+(y//97)%128,96+(y//151)%128))
    row=(color*64+bytes((240,232,216))*64)*47
    parts.append(encoder.compress(b'\x00'+row[:18000]))
parts.append(encoder.flush());pixels=b''.join(parts)
def chunk(kind,data):return struct.pack('>I',len(data))+kind+data+struct.pack('>I',zlib.crc32(kind+data)&0xffffffff)
(assets/'large.png').write_bytes(b'\x89PNG\r\n\x1a\n'+chunk(b'IHDR',struct.pack('>IIBBBBB',6000,9000,8,2,0,0,0))+chunk(b'IDAT',pixels)+chunk(b'IEND',b''))
benchmark_configuration='''\nandroid {
    buildTypes { release { applicationIdSuffix '.benchLABEL' } }
    sourceSets { release {
        java.srcDirs += ['src/benchmark/java']
        assets.srcDirs += ['src/benchmark/assets']
        manifest.srcFile 'src/benchmark/AndroidManifest.xml'
    } }
}
'''
if bi.build_file(out).suffix == '.kts':
    benchmark_configuration='''\nandroid {
    buildTypes.getByName("release") { applicationIdSuffix = ".benchLABEL" }
    sourceSets.getByName("release") {
        java.srcDir("src/benchmark/java")
        assets.srcDir("src/benchmark/assets")
        manifest.srcFile("src/benchmark/AndroidManifest.xml")
    }
}
'''
with bi.build_file(out).open('a') as f:f.write(benchmark_configuration.replace('LABEL',a.label))
# Reuse the unchanged baseline native binaries, with their public APK provenance.
apk=a.baseline_dir/'404reader-0.18.0.apk';natives={}
with zipfile.ZipFile(apk) as z:
    for name in z.namelist():
        if not name.startswith('lib/') or not name.endswith('.so'):continue
        library=name.split('/')[-1]
        group='mobi' if library in ['libmobi.so','libreader_mobi.so'] else 'djvu' if library=='libreader_djvu.so' else 'images' if library=='libreader_tiff.so' else None
        if not group:continue
        dest=out/'app/build/generated'/group/'jniLibs'/Path(name).relative_to('lib');dest.parent.mkdir(parents=True,exist_ok=True);dest.write_bytes(z.read(name));natives[name]=hashlib.sha256(z.read(name)).hexdigest()
baseline['fixtureSha256']={p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in assets.iterdir()}
baseline.update({'package':'app.reader404.bench'+a.label,'baselineNativeApkSha256':hashlib.sha256(apk.read_bytes()).hexdigest(),'reusedNativeBinaries':natives,'measurementProviderSha256':hashlib.sha256((ROOT/'tools/probes/performance/BenchProvider.java').read_bytes()).hexdigest()})
(out/'benchmark-provenance.json').write_text(json.dumps(baseline,indent=2)+'\n')
print(out)
