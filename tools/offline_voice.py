"""Prepare the two local speech engines. Only public, pinned dependencies, no credentials."""
import hashlib, os, shutil, subprocess, tarfile, tempfile, zipfile
from pathlib import Path

output = Path('app/src/main/assets/voice20.zip')
output.parent.mkdir(parents=True,exist_ok=True)
staging = tempfile.TemporaryDirectory(prefix='wake-voice-')
assets = Path(staging.name)
lib = Path('app/libs')
lib.mkdir(exist_ok=True)
cache = Path(os.environ.get("RUNNER_TEMP", ".")) / "clarice-models"
cache.mkdir(exist_ok=True)
def fetch(url, digest, mirror=None):
    target = cache / url.split("/")[-1]
    for source in (url,mirror):
        if not source: break
        if not target.exists():
            result=subprocess.run(["curl","--fail","--location","--silent","--show-error","--retry","2","--max-time","280","-o",str(target),source])
            if result.returncode:
                target.unlink(missing_ok=True)
                continue
        if hashlib.sha256(target.read_bytes()).hexdigest()==digest:
            print("Verified",target.name)
            return target
        target.unlink()
    raise RuntimeError("Download or SHA-256 failure: "+target.name)

gh="https://github.com/k2-fsa/sherpa-onnx/releases/download/"
aar=fetch(gh+"v1.12.33/sherpa-onnx-1.12.33.aar","9b07a0a2faec52cd6e5ee2cf4759d4ad49f5a7d1e750f24e26e9e8074c5ae2c6")
shutil.copyfile(aar,lib/"sherpa-onnx.aar")
model=fetch(gh+"tts-models/kokoro-int8-multi-lang-v1_0.tar.bz2","986f8279096a8feeba7debbb229c9d878cb52caed46ad53279b2a0557bf121d7")
pt=fetch("https://alphacephei.com/vosk/models/vosk-model-small-pt-0.3.zip","6e1ce909032e1afa7a88e68a3d628ecafff302bdf195befab308826c395e93b7",
    "https://github.com/BartekReterski/VoskModels/releases/download/v1/vosk-model-small-pt-0.3.zip")
def write(rel,src):
    path=assets/rel
    if not path.resolve().is_relative_to(assets.resolve()) or ".." in Path(rel).parts:
        raise ValueError("Invalid archive path")
    path.parent.mkdir(exist_ok=True,parents=True)
    with path.open("wb") as out:shutil.copyfileobj(src,out)
with tarfile.open(model,"r:bz2") as archive:
    for f in archive:
        if not f.isfile():continue
        rel=f.name.removeprefix("./").partition("/")[2]
        if rel.startswith("espeak-ng-data/") or rel in ("tokens.txt","voices.bin"):
            write("dora/"+rel,archive.extractfile(f))
        elif rel.endswith(".onnx"):
            write("dora/model.onnx",archive.extractfile(f))
with zipfile.ZipFile(pt) as z:
    for f in z.infolist():
        if f.is_dir():continue
        rel=f.filename.partition("/")[2]
        if rel:write("pt/"+rel,z.open(f))
for file in ["dora/model.onnx","dora/tokens.txt","dora/voices.bin","dora/espeak-ng-data/phontab","dora/espeak-ng-data/pt_dict"]:
    assert (assets/file).is_file(),file
assert any((assets/'pt').rglob('final.mdl'))
assert (assets/'dora/voices.bin').stat().st_size >= 43*510*256*4
# One zip preserves eSpeak filenames otherwise filtered by aapt.
with zipfile.ZipFile(output, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=5) as z:
    for p in sorted(assets.rglob("*")):
        if p.is_file(): z.write(p, str(p.relative_to(assets)))
    print("Prepared", len(z.namelist()), "voice resources")
staging.cleanup()
