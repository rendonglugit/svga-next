#!/usr/bin/env python3
"""Regenerate shared release/capability/demo sections; --check is read-only."""
import argparse
import html
import json
import re
from pathlib import Path
import xml.etree.ElementTree as ET
ROOT = Path(__file__).resolve().parents[1]
data = json.loads((ROOT / "docs/project-status.json").read_text())
source = re.search(r'^\s*version = "([^"]+)"', (ROOT / "build.gradle.kts").read_text(), re.M).group(1)
published = data["publishedVersion"]
physical = data.get("physicalEvidence")
physical_en = physical["en"] if physical else f"Historical {data['historicalDeviceBenchmarkVersion']}; no new device comparison."
physical_zh = physical["zh"] if physical else f"历史 {data['historicalDeviceBenchmarkVersion']}；无新增真机对比数据。"
physical_path = physical["path"] if physical else "docs/benchmarks/RESULTS.md"
sample_build=(ROOT/"sample/build.gradle.kts").read_text()
min_sdk=re.search(r"minSdk\s*=\s*(\d+)",sample_build).group(1)
compile_sdk=re.search(r"compileSdk\s*=\s*(\d+)",sample_build).group(1)
kotlin=re.search(r'kotlin\("android"\) version "([^"]+)"',(ROOT/"build.gradle.kts").read_text()).group(1)
base = ROOT / "sample/src/main/java/dev/svganext/sample"
manifest = ET.parse(ROOT / "sample/src/main/AndroidManifest.xml").getroot()
key = "{http://schemas.android.com/apk/res/android}name"
activities = {a.attrib[key].rsplit(".", 1)[-1] for a in manifest.findall("application/activity")}
listed = {a["activity"] for a in data["demos"]}
if listed != activities or any(not (base / f"{a}.kt").is_file() for a in listed):
    raise SystemExit(f"Demo manifest/registry mismatch: extra={sorted(listed-activities)}, missing={sorted(activities-listed)}")
def esc(value):
    return html.escape(str(value), quote=True)
def bi(en, zh):
    return f'<span class="en">{esc(en)}</span><span class="zh">{esc(zh)}</span>'
def version_md(zh):
    if zh:
        return f'''[![Maven Central {published}](https://img.shields.io/badge/Maven%20Central-{published}-blue.svg)](https://central.sonatype.com/artifact/io.github.rendonglugit/svga-compat/{published}) ![main {source}](https://img.shields.io/badge/main-{source.replace("-", "--")}-teal.svg) ![Apache 2.0](https://img.shields.io/badge/license-Apache--2.0-green.svg) ![Android API {min_sdk}+](https://img.shields.io/badge/Android-API%20{min_sdk}%2B-green.svg) ![Kotlin {kotlin}](https://img.shields.io/badge/Kotlin-{kotlin}-purple.svg)

| 状态 | 版本与边界 |
|---|---|
| Maven Central | `{published}`，已发布能力见下表；[发布 Workflow](https://github.com/rendonglugit/svga-next/actions/runs/{data['publishedRun']}) |
| 本工程 main / Demo | `{source}`，P1/P2、稳定性修复与双语 Demo；{("已发布" if source == published else "发布候选，尚未发布到 Central")} |
| 已验收源码基线 | `{data['validatedSourceCommit'][:7]}`，{data['validatedTests']} 项测试全绿、{data['validatedSourceFiles']} 个源码文件审计；[Android CI / APK](https://github.com/rendonglugit/svga-next/actions/runs/{data['validatedSourceRun']}) |
| 真实设备数据 | {physical_zh} [证据]({physical_path}) |'''
    return f'''[![Maven Central {published}](https://img.shields.io/badge/Maven%20Central-{published}-blue.svg)](https://central.sonatype.com/artifact/io.github.rendonglugit/svga-compat/{published}) ![main {source}](https://img.shields.io/badge/main-{source.replace("-", "--")}-teal.svg) ![Apache 2.0](https://img.shields.io/badge/license-Apache--2.0-green.svg) ![Android API {min_sdk}+](https://img.shields.io/badge/Android-API%20{min_sdk}%2B-green.svg) ![Kotlin {kotlin}](https://img.shields.io/badge/Kotlin-{kotlin}-purple.svg)

| Status | Version and scope |
|---|---|
| Maven Central | `{published}`, published capabilities shown below; [release workflow](https://github.com/rendonglugit/svga-next/actions/runs/{data['publishedRun']}) |
| Main / Demo | `{source}`, P1/P2, stability fixes and bilingual sample; {("published" if source == published else "release candidate, not published on Central")} |
| Validated source baseline | `{data['validatedSourceCommit'][:7]}`: {data['validatedTests']} passing tests / {data['validatedSourceFiles']} audited source files; [Android CI / APK](https://github.com/rendonglugit/svga-next/actions/runs/{data['validatedSourceRun']}) |
| Real-device evidence | {physical_en} [Evidence]({physical_path}) |'''
def features_md(zh):
    lines = ["| 能力 | 版本 | 说明 |","|---|---|---|"] if zh else ["| Capability | Availability | Evidence / boundary |","|---|---|---|"]
    for f in data["features"]:
        stage = f"Maven {published}" if f["stage"]=="released" else ("main 源码" if zh else "main source")
        k = "zh" if zh else "en"
        lines.append(f"| {f[k]} | {stage} | {f[k+'Detail']} |")
    return "\n".join(lines)
def demos_md(zh):
    lines = ["| Demo（main） | 验证内容 |","|---|---|"] if zh else ["| Demo (main) | What it exercises |","|---|---|"]
    k = "zh" if zh else "en"
    for d in data["demos"]:
        name = d["activity"]
        lines.append(f"| {d[k]} ([`{name}`](https://github.com/rendonglugit/svga-next/blob/main/sample/src/main/java/dev/svganext/sample/{name}.kt)) | {d[k+'Detail']} |")
    return "\n".join(lines)
def features_html():
    cards = []
    for f in data["features"]:
        stage = f"Maven {published}" if f["stage"]=="released" else "main source / 源码"
        cards.append(f'        <div class="card"><span class="status-tag">{esc(stage)}</span><h3>{bi(f["en"], f["zh"])}</h3><p>{bi(f["enDetail"],f["zhDetail"])}</p></div>')
    return '      <div class="grid-3">\n'+"\n".join(cards)+"\n      </div>"
def demos_html():
    cards = []
    for d in data["demos"]:
        path=f'https://github.com/rendonglugit/svga-next/blob/main/sample/src/main/java/dev/svganext/sample/{d["activity"]}.kt'
        cards.append(f'        <a class="card" href="{path}"><h3>{bi(d["en"],d["zh"])}</h3><p>{bi(d["enDetail"],d["zhDetail"])}</p><small>{esc(d["activity"])}</small></a>')
    return '      <div class="grid-3">\n'+"\n".join(cards)+"\n      </div>"
def version_html():
    return f'''    <div class="release-strip">
      <div><span class="status-tag">Maven Central</span> <strong>{esc(published)}</strong><p>{bi("Published runtime and compatibility modules.","正式发布运行时与兼容模块。")}</p></div>
      <div><span class="status-tag">main / Demo</span> <strong>{esc(source)}</strong><p>{bi("Published source." if source == published else "Release candidate; not published on Central.", "已发布源码。" if source == published else "发布候选，尚未发布至 Central。")}</p></div>
      <div><span class="status-tag">{bi("Verified baseline","验收基线")}</span> <strong>{esc(data["validatedSourceCommit"][:7])}</strong><p>{bi(str(data["validatedTests"])+" tests passed; "+str(data["validatedSourceFiles"])+" audited files.",str(data["validatedTests"])+" 项测试通过；"+str(data["validatedSourceFiles"])+" 个文件审计。")} <a href="https://github.com/rendonglugit/svga-next/actions/runs/{data['validatedSourceRun']}">{bi("Build artifacts","构建产物")}</a></p></div>
    </div>
    <p class="section-sub">{bi(physical_en,physical_zh)} <a href="https://github.com/rendonglugit/svga-next/blob/main/{esc(physical_path)}">{bi("Device evidence","真机证据")}</a></p>
    <p class="section-sub">{bi(f"Android API {min_sdk}+ · compileSdk {compile_sdk} · Kotlin {kotlin}", f"Android API {min_sdk}+ · compileSdk {compile_sdk} · Kotlin {kotlin}")}</p>'''
def replace_block(text, name, body):
    start = f"<!-- SYNC:{name}:BEGIN -->"
    end = f"<!-- SYNC:{name}:END -->"
    if text.count(start)!=1 or text.count(end)!=1:
        raise SystemExit(f"Missing/duplicate marker {name}")
    a,b=text.index(start)+len(start),text.index(end)
    return text[:a]+"\n"+body+"\n"+text[b:]
p=argparse.ArgumentParser(description=__doc__)
p.add_argument("--check",action="store_true",help="Fail if generated sections are stale")
args=p.parse_args()
updates={}
for filename,zh in [("README.md",False),("README.zh-CN.md",True)]:
    file=ROOT/filename
    t=file.read_text()
    for name,body in [("STATUS",version_md(zh)),("FEATURES",features_md(zh)),("DEMOS",demos_md(zh))]: t=replace_block(t,name,body)
    updates[file]=t
f=ROOT/"docs/DEMO.md";updates[f]=replace_block(f.read_text(),"DEMOS",demos_md(False))
f=ROOT/"docs/index.html";t=f.read_text()
for name,body in [("STATUS",version_html()),("FEATURES",features_html()),("DEMOS",demos_html())]: t=replace_block(t,name,body)
source_tab = f"""      <div class="tab-panel" id="tab-source">
        <p>{bi("Optional local source build; prefer Maven Central for normal integration." if source == published else "Build current source locally; not a Maven Central artifact.", "可选本地源码构建，正常接入优先 Maven Central。" if source == published else "本地构建 main；不是 Maven Central 发布版本。")}</p>
        <div class="code-wrap">
          <button class="copy-btn" type="button" data-copy="code-source">Copy</button>
          <pre id="code-source">{esc(f'''# Build and install local Maven coordinates
./gradlew :svga-core:publishToMavenLocal :svga-player:publishToMavenLocal :svga-runtime:publishToMavenLocal :svga-compat:publishToMavenLocal

// Consuming app: add mavenLocal() before mavenCentral()
implementation("io.github.rendonglugit:svga-runtime:{source}")

// {"Optional APIs available in Maven Central "+published if source == published else "Source-only APIs: opt-in preparation and visibility; do not use with "+published}
val pending = loader.prefetch(request)
view.viewportVisible = isRowVisible
val snapshot = loader.diagnostics()
view.onFirstFrameDrawn = {{ request, cpuMillis -> /* CPU draw, not presentation */ }}
''' )}</pre>
        </div>
      </div>"""
t=replace_block(t,"SOURCE_TAB",source_tab)
updates[f]=t
# Dependency examples must be one of the two recorded versions. Historical
# benchmark numbers are intentionally outside this rule.
for path,t in updates.items():
    for match in re.findall(r'io\.github\.rendonglugit:svga-(?:core|player|runtime|compat):([0-9][A-Za-z0-9.-]*)', t):
        if match not in {published, source}:
            raise SystemExit(f"Stale dependency coordinate in {path.relative_to(ROOT)}: {match}")
bad=[]
for path,t in updates.items():
    if path.read_text()!=t:
        if args.check: bad.append(str(path.relative_to(ROOT)))
        else: path.write_text(t)
if bad:
    raise SystemExit("Generated documentation is stale. Run python3 tools/sync_docs.py: "+", ".join(bad))
print(f"Documentation synchronized: Maven={published}, main={source}, features={len(data['features'])}, Demo pages={len(listed)}")
