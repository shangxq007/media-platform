#!/usr/bin/env python3
"""Build and verify the real API/worker/PG18/Temporal/FFmpeg path using owned synthetic resources.

Linux only: rootless Podman, bubblewrap, nsenter, OpenSSL, JDK25 and FFmpeg are prerequisites.
No personal Gradle/container credentials are inherited. All generated state is outside this repo.
"""
from pathlib import Path
import argparse,json,os,subprocess,sys,time,secrets,shutil,hashlib
W=Path(__file__).resolve().parents[3];HELP=W/'scripts/dev/_local_validation'

def storage_config(private, image_source):
    """Use a private writable VFS store backed by the verified read-only supply."""
    return '\n'.join([
        '[storage]',
        'driver = "vfs"',
        'graphroot = ' + json.dumps(str(private / 'storage'), ensure_ascii=False),
        'runroot = ' + json.dumps(str(private / 'runroot'), ensure_ascii=False),
        '[storage.options]',
        'additionalimagestores = ' + json.dumps([str(image_source)], ensure_ascii=False),
        '',
    ])


def arguments(p):
    p.add_argument('--output',type=Path,required=True)
    p.add_argument('--gradle',type=Path,help='Optional existing Gradle9.1 executable; default uses committed wrapper')
    p.add_argument('--cache',type=Path,help='Read-only modules-2 dependency supply')
    p.add_argument('--offline',action='store_true')
    p.add_argument('--postgres-archive',type=Path,help='Local OCI archive containing postgres:18 for offline validation')
    p.add_argument('--temporal-archive',type=Path,help='Local OCI archive containing temporal:latest for offline validation')
    p.add_argument('--source-ffmpeg',type=Path,default=Path('/usr/bin/ffmpeg'),help='FFmpeg with libopenh264 for synthetic source media')
    p.add_argument('--provider',choices=['ffmpeg','bmf'],default='ffmpeg',help='Internal media provider selected for formal render binding (default stays ffmpeg)')
    p.add_argument('--scenario',choices=['default','single-video-no-audio','multi-clip-no-audio'],help='Product scenario; bmf requires single-video-no-audio or multi-clip-no-audio')
    p.add_argument('--bmf-runtime-root',type=Path,help='Verified BMF 0.2.0 runtime root; required by --provider bmf')
    p.add_argument('--build-only',action='store_true',help='Build and export the runtime without creating services or executing media')
    p.add_argument('--services-only',action='store_true',help='Verify API, Worker, database and Temporal without submitting media or render jobs')
    p.add_argument('--combined-smoke',action='store_true',help='Optional single-process COMBINED regression; default validates independent API and WORKER')
    p.add_argument('--timeline-operation-editing',action='store_true',help='Exercise authenticated source uploads and an Operation-produced revision')
    p.add_argument('--n19-inline-fonts',action='store_true',help='Verify inline subtitle font selection in Chrome and BMF')
    p.add_argument('--n18-font-profiles',action='store_true',help='Verify whole-cue font profiles in Chrome and formal BMF export')
    p.add_argument('--n17-raster-quality',action='store_true',help='Verify native subtitle raster quality and maximum-sized blocks')
    p.add_argument('--n16-motion',action='store_true',help='Verify per-frame diagonal motion in Chrome and formal BMF output')
    p.add_argument('--n15-subtitle',action='store_true',help='Run editable subtitle browser and formal export verification')
    p.add_argument('--n14-position',action='store_true',help='Run position, opacity and shared-cut browser/export verification')
    p.add_argument('--n13-dissolve',action='store_true',help='Run N12 opacity and shared-cut dissolve browser/export verification')
    p.add_argument('--n12-opacity', action='store_true', help='Exercise opacity keys with the formal multitrack provider')
    p.add_argument('--n02-branches',action='store_true',help='Run N01 plus the real editor editing-branch scenario')
    p.add_argument('--n01-history',action='store_true',help='Verify N01 read-only history and restore in the real editor on the Operation batch fixture')
    p.add_argument('--operation-batch',action='store_true',help='Exercise the ordered Timeline Operation batch (preview/apply -> one revision -> formal render)')
    p.add_argument('--timeline-split',action='store_true',help='Exercise Timeline Split (single Operation, Generic Batch and browser UI) plus a formal render')
    p.add_argument('--nle-workflow',action='store_true',help='Exercise the browser NLE workflow (Add/Move/Trim/Split/Delete, conflict, render)')
    p.add_argument('--nle-browser',action='store_true',help='Run real Chrome NLE flow in owned runtime')
    p.add_argument('--nle-multitrack',action='store_true',help='Exercise four canonical audio/video tracks and browser/worker output parity')
    p.add_argument('--pg18-target', action='append', default=None, help='Run only the named exact target from the existing PG18 manifest (repeatable)')
    p.add_argument('--replace-worker', action='store_true', help='Interrupt an admitted FFmpeg render and verify recovery on a replacement Worker')
    p.add_argument('--partial-render-streams', action='store_true', help='Exercise partial rendering with an ambiguous clip beyond the selected interval')
    p.add_argument('--image-store', type=Path, help='Optional sealed read-only VFS image supply')
    p.add_argument('--image-index-sha256', help='Approved digest of the sealed image and layer indexes')
    p.add_argument('--pg18-only', action='store_true', help='Run only the selected isolated PG18 tests and their required services, without an application scenario')
    p.add_argument('--pg18-mode', choices=('full','targeted','not_applicable'))
    p.add_argument('--pg18-impact', choices=('services-readiness','ui-rehearsal'))

def require_idle_test_namespace(base, env, service, command, stage):
    """The test namespace is separate from the application's per-run namespace."""
    args = base + ['exec', service, 'temporal', '--address', '127.0.0.1:7233',
                   '--namespace', 'default', 'workflow', 'list', '--query',
                   "ExecutionStatus = 'Running'", '--output', 'json']
    for attempt in range(40):
        try:
            data = command(f'workflow-{stage}-{attempt}', args, environment=env, timeout=5)
        except RuntimeError:
            if stage != 'before':
                raise
        else:
            if json.loads(data) in ([], {'executions': []}):
                return
            if stage == 'before':
                raise RuntimeError('nonempty Temporal test namespace')
        time.sleep(.5)
    raise RuntimeError('Temporal test namespace readiness or closure uncertain')


def bmf_runtime(root: Path | None) -> tuple[Path | None, dict]:
    """Read the pinned BMF distribution afresh at each preflight and launch."""
    source = '8fb3ec03b06ba56e5276a6844614879cdc0ae3886b42a4bf783782708130e327'
    allowed_bundles = {
        '0d4c2e9220a582f9ce286f7185f513ca71a0272910d0e79da8a226d734a03be1',
        '7b6de78d235e77e14c3de47ed84268b17a071298465d72fb321af0565a0aff4c',
    }
    report = {'configured': bool(root), 'path': str(root) if root else '', 'certificate': 'NOT_RUN',
              'digest': None, 'blockers': []}

    def reject(message):
        report['blockers'].append(message)
        return None, report

    if root is None:
        return reject('--bmf-runtime-root is required by the bmf provider')
    candidate = root.absolute()
    if '..' in candidate.parts or candidate.is_symlink() or not candidate.is_dir():
        return reject('--bmf-runtime-root must be an existing real directory')
    resolved = candidate.resolve()
    manifest = resolved / 'runtime-manifest.properties'
    if manifest.is_symlink() or not manifest.is_file():
        return reject('BMF runtime manifest missing')
    metadata = {}
    for line in manifest.read_text().splitlines():
        if '=' in line:
            key, _, value = line.partition('=')
            metadata[key.strip()] = value.strip()
    versions = {'bmf.version': '0.2.0', 'ffmpeg.version': '4.3.7',
                'python.version': '3.9.2', 'numpy.version': '1.19.5'}
    if any(metadata.get(key) != value for key, value in versions.items()):
        return reject('BMF runtime manifest does not declare the pinned versions')
    bundle = metadata.get('bundle.sha256')
    if bundle not in allowed_bundles or metadata.get('source.sha256') != source:
        return reject('BMF runtime manifest does not declare the pinned distribution')
    python = resolved / 'host-bundle/usr/bin/python3.9'
    if python.is_symlink() or not python.is_file() or not os.access(python, os.X_OK):
        return reject('BMF runtime Python is unavailable')
    for required in ('output/bmf/lib/libbuiltin_modules.so', 'host-bundle/usr/lib/python3.9',
                     'host-bundle/usr/lib/python3/dist-packages/numpy'):
        if not (resolved / required).exists():
            return reject('BMF runtime is incomplete: ' + required)
    digest = hashlib.sha256()
    for subtree in ('output/bmf', 'host-bundle'):
        for path in sorted((resolved / subtree).rglob('*'),
                           key=lambda item: item.relative_to(resolved).as_posix()):
            if path.is_symlink():
                value = 'link:' + os.readlink(path)
            elif path.is_file():
                with path.open('rb') as data:
                    value = 'file:' + hashlib.file_digest(data, 'sha256').hexdigest()
            else:
                continue
            digest.update((path.relative_to(resolved).as_posix() + '\0' + value + '\n').encode())
    report['digest'] = digest.hexdigest()
    report['certificate'] = 'PASS' if report['digest'] == bundle else 'FAIL'
    if report['digest'] != bundle:
        return reject('BMF runtime bundle digest does not match the pinned distribution')
    return resolved, report


def validate(p, a):
    exclusive = (a.build_only, a.services_only, a.pg18_only)
    scenario = any((a.combined_smoke, a.operation_batch, a.timeline_split, a.nle_workflow,
                    a.replace_worker, a.partial_render_streams, a.nle_browser,
                    a.timeline_operation_editing, a.nle_multitrack, a.scenario,
                    any(value for name, value in vars(a).items() if name[0] == 'n' and name[1:3].isdigit())))
    if a.scenario and any(value for name, value in vars(a).items() if name in (
            'operation_batch', 'timeline_split', 'nle_workflow', 'nle_multitrack', 'timeline_operation_editing',
            'nle_browser', 'combined_smoke') or (name.startswith('n') and name[1:3].isdigit())):
        p.error('explicit scenario conflicts with the requested product flow')
    if sum(exclusive) > 1 or (any(exclusive) and scenario):
        p.error('build, services and database modes cannot consume a product scenario')
    sys.path.insert(0,str(HELP))
    from postgres_suite import needs_temporal, plan
    try:
     if a.build_only and any(x is not None for x in (a.pg18_mode,a.pg18_target,a.pg18_impact)):
      p.error('build-only cannot provide a PG18 result')
     if a.pg18_impact and a.pg18_impact != ('services-readiness' if a.services_only else 'ui-rehearsal' if a.nle_browser else None):
      p.error('incompatible PG18 impact decision')
     _, selected = plan(W, a.pg18_target, a.pg18_mode, a.pg18_impact)
     a.pg_temporal = not a.build_only and needs_temporal(target for _, target in selected)
     a.use_temporal = not a.pg18_only or a.pg_temporal
    except (ValueError, OSError) as error:
     p.error(str(error))
    if bool(a.image_store)!=bool(a.image_index_sha256) or (a.image_store and not a.offline):
     p.error('image reuse requires offline mode and both sealed supply arguments')
    if a.partial_render_streams and not a.replace_worker:
     p.error('--partial-render-streams requires the independent FFmpeg Worker recovery fixture')
    if a.replace_worker and (a.n01_history or a.n02_branches or a.nle_browser or a.combined_smoke or a.services_only or a.build_only or a.provider != 'ffmpeg' or a.scenario or a.nle_multitrack or a.operation_batch or a.nle_workflow or a.timeline_split or a.timeline_operation_editing):
     p.error('Worker replacement uses the independent default FFmpeg render scenario')
    a.scenario=a.scenario or ('single-video-no-audio' if a.provider=='bmf' else 'default')
    if a.nle_browser:a.timeline_operation_editing=True
    if a.n02_branches:a.n01_history=True
    if a.n01_history:
     if a.combined_smoke or a.services_only or a.build_only:p.error('n01-history requires independent API and Worker with the browser exercised')
     a.operation_batch=True
    if a.operation_batch and a.provider=='bmf':p.error('operation-batch requires the ffmpeg provider')
    if a.operation_batch and (a.timeline_operation_editing or a.nle_browser):p.error('operation-batch is exclusive of the other operation-editing flows')
    if a.operation_batch:a.scenario='operation-batch'
    if a.timeline_split and a.provider=='bmf':p.error('timeline-split requires the ffmpeg provider')
    if a.timeline_split and (a.operation_batch or a.timeline_operation_editing or a.nle_browser):p.error('timeline-split is exclusive of the other operation flows')
    if a.timeline_split:a.scenario='timeline-split'
    if a.nle_workflow and a.provider=='bmf':p.error('nle-workflow requires the ffmpeg provider')
    if a.nle_workflow and (a.operation_batch or a.timeline_operation_editing or a.nle_browser or a.timeline_split):p.error('nle-workflow is exclusive of the other operation flows')
    if a.nle_workflow:a.scenario='nle-editing-workflow'
    if a.n19_inline_fonts:a.n18_font_profiles=True
    if a.n18_font_profiles:a.n17_raster_quality=True
    if a.n17_raster_quality:a.n16_motion=True
    if a.n16_motion:a.n15_subtitle=True
    if a.n15_subtitle:a.n14_position=True
    if a.n14_position:a.n13_dissolve=True
    if a.n13_dissolve:a.n12_opacity=True
    if a.n12_opacity:a.nle_multitrack=True
    if a.nle_multitrack:
     if a.provider!='bmf' or any([a.nle_workflow,a.nle_browser,a.timeline_split,a.timeline_operation_editing,a.operation_batch,a.combined_smoke,a.services_only,a.build_only]):p.error('multitrack requires independent API/Worker and its own BMF scenario')
     a.scenario='nle-multitrack'

    if a.provider=='bmf' and a.scenario not in ('single-video-no-audio','multi-clip-no-audio','nle-multitrack'):p.error('provider bmf requires a bmf scenario')
    if a.provider=='bmf' and not a.bmf_runtime_root:p.error('provider bmf requires --bmf-runtime-root')
    if a.provider=='bmf' and (a.timeline_operation_editing or a.nle_browser):p.error('the bmf scenario does not exercise the operation-editing or browser NLE flow')
    if a.provider!='bmf' and a.bmf_runtime_root:p.error('--bmf-runtime-root requires --provider bmf')
    if a.services_only and (a.build_only or a.combined_smoke or a.timeline_operation_editing):p.error('services-only requires independent API/Worker and no media exercise')
    if a.pg18_only:
     if a.pg_temporal and not a.temporal_archive:
      p.error('selected PG18 targets require the offline --temporal-archive')
     if a.temporal_archive and not a.pg_temporal:
      p.error('no selected PG18 test requires an external Temporal service')
     if (not a.offline or not a.postgres_archive or a.pg18_impact
         or a.scenario!='default' or a.provider!='ffmpeg' or a.build_only or a.services_only or a.replace_worker
         or a.timeline_operation_editing or a.nle_browser or a.combined_smoke):
      p.error('PG18-only requires isolated offline database inputs and no application scenario')
    elif bool(a.postgres_archive)!=bool(a.temporal_archive) or (a.offline and not a.postgres_archive):p.error('offline validation requires both explicit PostgreSQL and Temporal image archives')
    if not (a.pg18_only or a.build_only or a.services_only) and (not a.source_ffmpeg.is_absolute() or not a.source_ffmpeg.is_file() or a.source_ffmpeg.is_symlink() or not os.access(a.source_ffmpeg,os.X_OK)):p.error('source FFmpeg must be an executable absolute nonsymlink file')
    if not a.build_only and a.offline:
     for image in (a.postgres_archive, a.temporal_archive):
      if image and (not image.is_file() or image.is_symlink()):
       p.error('image archive must be an existing nonsymlink file')
    if a.gradle:
        executable = a.gradle.absolute()
        if (executable != executable.resolve() or executable.parts[-2:] != ('bin','gradle')
                or not executable.is_file() or not os.access(executable, os.X_OK)):
            p.error('invalid Gradle distribution')
        wrapper = (W/'gradle/wrapper/gradle-wrapper.properties').read_text()
        version = next(line for line in wrapper.splitlines() if line.startswith('distributionUrl='))
        version = version.split('/gradle-')[-1].rsplit('-',1)[0]
        if not (executable.parents[1]/'lib'/('gradle-launcher-'+version+'.jar')).is_file():
            p.error('distribution does not match pinned Gradle')
    elif a.offline:
        p.error('offline isolation requires --gradle from the approved distribution')
    raw=a.output.absolute()
    if '..' in raw.parts or any(x.is_symlink() for x in [raw,*raw.parents]):p.error('output traversal or symlink refused')
    R=raw.resolve()
    if R==W or W in R.parents or R.exists():p.error('new external nonsymlink output directory required')
    tools = ['bwrap','javac']
    if not a.build_only:
     tools += ['podman','nsenter','openssl']
    if not a.pg18_only and not a.build_only:
     tools += ['curl'] if a.services_only else ['ffmpeg','curl']
    for tool in tools:
     if not shutil.which(tool):p.error('required tool missing: '+tool)
    bmf_root = None
    if a.provider == 'bmf':
        bmf_root, report = bmf_runtime(a.bmf_runtime_root)
        if bmf_root is None:
            p.error(report['blockers'][0])
    return R, bmf_root


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    arguments(p)
    a = p.parse_args()
    R, bmf_root = validate(p, a)
    import runpy
    storage = runpy.run_path(str(W/"scripts/dev/storage_guard.py"))
    storage["check"]([R])
    image_source=storage["immutable_images"](a.image_store,a.image_index_sha256) if a.image_store else None
    cache_owner = runpy.run_path(str(W / "scripts/dev/_local_validation/render_cache.py"))["RenderCache"](storage, R)
    R.mkdir(mode=0o700,parents=True)
    for name in ['03-build','04-tests','07-runtime','07-runtime/private-correction','07-runtime/private','03-build/home','03-build/outputs','03-build/gradle-home/caches','03-build/podman/home','03-build/podman/runtime','03-build/podman/runroot']:(R/name).mkdir(mode=0o700,parents=True,exist_ok=True)
    run=time.strftime('%Y%m%dt%H%M%Sz',time.gmtime())+'-'+secrets.token_hex(3);(R/'07-runtime/run.json').write_text(json.dumps({'id':run,'source':str(W),'media_provider':a.provider,'scenario':a.scenario}));env={'PATH':'/usr/bin:/bin','HOME':str(R/'03-build/home'),'LANG':'C.UTF-8','PYTHONDONTWRITEBYTECODE':'1','MEDIA_PLATFORM_VALIDATION_OUTPUT':str(R),'MEDIA_PLATFORM_SOURCE_FFMPEG':str(a.source_ffmpeg),'MEDIA_PLATFORM_MEDIA_PROVIDER':a.provider,'MEDIA_PLATFORM_SCENARIO':a.scenario,**({'MEDIA_PLATFORM_BMF_RUNTIME_ROOT':str(bmf_root)} if bmf_root else {})};records=[];clients=None;B=None;E=None;cid=None;tid=None;volume='f8-pg18-'+run+'-data'
    if a.partial_render_streams:env['MEDIA_PLATFORM_PARTIAL_STREAMS']='1'
    def command(name,cmd,input=None,environment=None,timeout=240):
     with (R/(name+'.stdout')).open('w') as o,(R/(name+'.stderr')).open('w') as e:x=subprocess.run(list(map(str,cmd)),env=environment or env,input=input,text=True,stdout=o,stderr=e,timeout=timeout)
     records.append({'name':name,'argv':list(map(str,cmd)),'cwd':str(W),'exit_code':x.returncode,'stdin':'withheld synthetic initialization' if input else None});(R/'commands.json').write_text(json.dumps(records,indent=2));
     if x.returncode:raise RuntimeError(name+' failed; see external stdout/stderr')
     return (R/(name+'.stdout')).read_text().strip()
    def inspect(ident):
     d=json.loads(command('inspect-'+ident[:12],B+['container','inspect',ident],environment=E))[0]
     if d['Id']!=ident or d['Config']['Labels'].get('media-platform.f8-run')!=run:raise RuntimeError('resource ownership uncertain; retain')
     return d
    try:
     if a.cache:
      if not a.cache.is_dir() or a.cache.is_symlink():raise RuntimeError('explicit cache seed must be a real modules-2 directory')
      if a.cache.name != 'modules-2':raise RuntimeError('expected a modules-2 dependency supply')
     source_copy=R/'03-build/source-work';shutil.copytree(W,source_copy,symlinks=True,
         ignore=shutil.ignore_patterns('.git','node_modules','build','.gradle','dist'))
     HELP=source_copy/'scripts/dev/_local_validation'
     source_hashes={}
     for root,dirs,files in os.walk(W):
      dirs[:]=[d for d in dirs if d not in {'.git','node_modules','build','.gradle','dist'}]
      for name in files:
       if name in {'.git','.gradle'}:continue
       source_path=Path(root)/name
       if source_path.is_symlink():raise RuntimeError('source symlink refused')
       relative=source_path.relative_to(W);target=source_copy/relative
       with source_path.open('rb') as f:expected=hashlib.file_digest(f,'sha256').hexdigest()
       with target.open('rb') as f:actual=hashlib.file_digest(f,'sha256').hexdigest()
       if expected!=actual:raise RuntimeError('source copy differs from candidate')
       source_hashes[relative]=expected
     java=Path(shutil.which('java')).resolve().parents[1]
     args=['/usr/bin/bwrap','--unshare-all',*([] if a.offline else ['--share-net']),'--uid',str(os.getuid()),'--gid',str(os.getgid()),'--cap-drop','ALL','--die-with-parent','--new-session','--clearenv','--ro-bind','/usr','/usr','--symlink','usr/bin','/bin','--symlink','usr/sbin','/sbin','--symlink','usr/lib64','/lib64','--symlink','usr/lib','/lib','--proc','/proc','--dev','/dev','--tmpfs','/tmp','--dir','/etc','--bind',str(source_copy),'/work','--bind',str(R/'03-build'),'/build','--setenv','PATH','/usr/bin:/bin','--setenv','HOME','/build/home','--setenv','LANG','C.UTF-8','--setenv','GRADLE_USER_HOME','/build/gradle-home','--setenv','JAVA_HOME',str(java),'--chdir','/work']
     if a.cache:
      args += ['--dir','/dependency-supply','--ro-bind',str(a.cache.resolve()),'/dependency-supply/modules-2',
               '--setenv','GRADLE_RO_DEP_CACHE','/dependency-supply']
     for f in ['/etc/ld.so.cache','/etc/hosts','/etc/resolv.conf','/etc/nsswitch.conf','/etc/crypto-policies/back-ends/java.config','/etc/alternatives','/etc/java-25-openjdk','/etc/ssl/certs/java','/var/lib/ca-certificates/java-cacerts']:
      if Path(f).exists():args+=['--ro-bind',f,f]
     if not java.is_relative_to('/usr'):args+=['--ro-bind',str(java),str(java)]
     gradle='/work/gradlew'
     if a.gradle:
      root=a.gradle.resolve().parents[1];args+=['--ro-bind',str(root),'/gradle'];gradle='/gradle/bin/gradle'
     init=R/'03-build/external-build.gradle';init.write_text('''gradle.projectsEvaluated { rootProject.tasks.register("exportValidationClasspath") { doLast {
     def modules=[":platform-app",":render-module",":user-analytics-module",":artifact-module",":media-module",":worker-fabric-module",":billing-module",":entitlement-module",":workflow-module",":outbox-event-module",":audit-compliance-module",":composition-module",":identity-access-module",":delivery-module",":prompt-module",":timeline-module"]
     def testFiles=modules.collectMany { name -> rootProject.project(name).extensions.getByType(org.gradle.api.tasks.SourceSetContainer).test.runtimeClasspath.files.toList() }
     // Export only the resolved test dependencies needed inside the restricted runtime.
     testFiles = testFiles.collect { jar ->
       if (!jar.absolutePath.startsWith("/dependency-supply/modules-2/")) return jar
       def dest = new File("/build/gradle-home/caches/modules-2", jar.absolutePath.substring("/dependency-supply/modules-2/".length()))
       dest.parentFile.mkdirs()
       if (!dest.exists()) java.nio.file.Files.copy(jar.toPath(), dest.toPath())
       return dest
     }
     new File("/build/platform-app-test-classpath.txt").text=testFiles.collect { it.absolutePath.replaceFirst('^/work(?=/|$)',"'''+str(W)+'''").replaceFirst('^/build(?=/|$)',"'''+str(R/'03-build')+'''") }.unique().join(":")
    } } }
    ''')
     storage["check"]([R])
     with cache_owner.build():
         command('build',args+['--',gradle,*(['--offline'] if a.offline else []),'--no-daemon','--max-workers=2','--project-cache-dir','/build/project-cache','--init-script','/build/external-build.gradle','-PbuildRoot=/build/outputs','-Dorg.gradle.java.installations.auto-download=false','-Dorg.gradle.jvmargs=-Xmx2g -XX:MaxMetaspaceSize=768m','compileJava','testClasses','assemble',':shared-kernel:testFixturesJar',':ffmpeg-provider-module:stageFfmpegLinuxRuntime',':exportValidationClasspath'],timeout=1200)
     for relative,expected in source_hashes.items():
      target=source_copy/relative
      if target.is_symlink() or not target.is_file():raise RuntimeError('candidate source removed or replaced during build')
      with target.open('rb') as f:actual=hashlib.file_digest(f,'sha256').hexdigest()
      if actual!=expected:raise RuntimeError('candidate source modified during build')
     if a.build_only:
      (R/'build-only.json').write_text(json.dumps({'result':'PASS','source':str(W),'real_services_created':False}))
      raise SystemExit(0)
     conf=R/'03-build/podman/containers.conf';conf.write_text('[engine]\ncgroup_manager="cgroupfs"\nevents_logger="file"\n');E={'PATH':'/usr/bin:/bin','HOME':str(R/'03-build/podman/home'),'XDG_RUNTIME_DIR':str(R/'03-build/podman/runtime'),'CONTAINERS_CONF':str(conf),'LANG':'C.UTF-8'};B=['/usr/bin/podman','--root',str(R/'03-build/podman/storage'),'--runroot',str(R/'03-build/podman/runroot'),'--storage-driver','vfs','--cgroup-manager','cgroupfs']
     if image_source:
      private=R/'03-build/podman'
      settings=private/'storage.conf'
      settings.write_text(storage_config(private, image_source), encoding="utf-8")
      E['CONTAINERS_STORAGE_CONF']=str(settings)
      B=['/usr/bin/podman','--remote=false','--cgroup-manager','cgroupfs']
      info=json.loads(command('private-store',B+['info','--format','json'],environment=E))['store']
      if (info['graphRoot']!=str(private/'storage') or info['runRoot']!=str(private/'runroot')
          or info['graphDriverName']!='vfs'):
       raise RuntimeError('unexpected service store')
     (R/'07-runtime/podman-base.json').write_text(json.dumps(B));(R/'03-build/podman/environment.json').write_text(json.dumps(E))
     if a.postgres_archive:
      # Approved offline pairs: original local validation and the two images exercised together at G2.2 closeout.
      accepted_images={('a1be1c8380f5c8ca80b4ad72f6be191f8a283e0ecb2e9496b1ee67dc0022d0f1',
                        'e1534f2d0aa0ce2d79375ce20ac15a3405fc51c3e7bd374f4ac204bc94e1252c'),
                       ('71351f08f4be0e8675d0c8c35c7613b37a8e247e1a346e87ae06592cfa6e2b63',
                        '4771093922cbbbea0e5b43afcc4fc080c0eeb652c4e79654198845e80109827e')}
      loaded_images=[]
      for label,archive,image in [('pg',a.postgres_archive,'docker.io/library/postgres:18'),
                                  ('temporal',a.temporal_archive,'docker.io/temporalio/temporal:latest')]:
       if not a.use_temporal and label=='temporal':continue
       if not archive.is_file() or archive.is_symlink():raise RuntimeError('image archive must be an existing nonsymlink file')
       if image_source:
        storage["immutable_images"](image_source,a.image_index_sha256)
       else:
        storage["check"]([R], growth_mib=max(1, (archive.stat().st_size + 1048575)//1048576))
        command('load-'+label,B+['load','--input',archive],environment=E,timeout=600)
       command('verify-image-'+label,B+['image','exists',image],environment=E)
       image_id=command('verify-image-id-'+label,B+['image','inspect','--format','{{.Id}}',image],environment=E)
       loaded_images.append(image_id)
      if not a.use_temporal:
       if tuple(loaded_images) not in {(pg,) for pg,_ in accepted_images}:raise RuntimeError('unapproved PG18 image')
      elif tuple(loaded_images) not in accepted_images:raise RuntimeError('offline validation image pair mismatch')
     else:
      for image in ['docker.io/library/postgres:18','docker.io/temporalio/temporal:latest']:command('pull-'+('pg' if 'postgres' in image else 'temporal'),B+['pull',image],environment=E)
     priv=R/'07-runtime/private-correction';pf=priv/'postgres-password';pf.write_text(secrets.token_urlsafe(32));pf.chmod(0o600);command('create-volume',B+['volume','create','--label','media-platform.f8-run='+run,volume],environment=E)
     affinity=','.join(map(str,sorted(os.sched_getaffinity(0))[:2]));prefix=['/usr/bin/taskset','--cpu-list',affinity]
     cid=command('create-pg',prefix+B+['run','-d','--pull=never','--name','f8-pg18-'+run,'--label','media-platform.f8-run='+run,'--network=none','--shm-size=256m','--pids-limit=128','--ulimit=nofile=1024:1024','--ulimit=fsize=1073741824:1073741824','--ulimit=core=0:0','--volume',volume+':/var/lib/postgresql','--volume',str(pf)+':/run/secrets/password:ro,Z','--env','POSTGRES_PASSWORD_FILE=/run/secrets/password','--env','POSTGRES_USER=mp_owner','--env','POSTGRES_DB=mp_f8','--entrypoint','/bin/sh','docker.io/library/postgres:18','-c','ulimit -v 2097152; exec /usr/local/bin/docker-entrypoint.sh postgres "$@"','mp-pg','-c','shared_buffers=64MB','-c','work_mem=4MB','-c','max_connections=100','-c','temp_file_limit=256MB','-c','statement_timeout=180s'],environment=E)
     for _ in range(80):
      if subprocess.run(B+['exec','--user','postgres',cid,'pg_isready','-h','127.0.0.1','-U','mp_owner','-d','mp_f8'],env=E,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL).returncode==0:break
      time.sleep(.2)
     else:raise RuntimeError('PostgreSQL readiness timeout')
     inspect(cid);(priv/'server.ext').write_text('subjectAltName=IP:127.0.0.1,DNS:localhost\nextendedKeyUsage=serverAuth\n')
     for name,cmd in [('ca',['openssl','req','-x509','-newkey','rsa:2048','-nodes','-days','2','-subj','/CN=Synthetic Local Validation CA','-keyout',str(priv/'ca.key'),'-out',str(priv/'ca.crt')]),('csr',['openssl','req','-newkey','rsa:2048','-nodes','-subj','/CN=localhost','-keyout',str(priv/'server.key'),'-out',str(priv/'server.csr')]),('sign',['openssl','x509','-req','-in',str(priv/'server.csr'),'-CA',str(priv/'ca.crt'),'-CAkey',str(priv/'ca.key'),'-CAcreateserial','-days','2','-extfile',str(priv/'server.ext'),'-out',str(priv/'server.crt')])]:command(name,cmd)
     for name in ['ca.key','server.key']:(priv/name).chmod(0o600)
     for name in ['server.key','server.crt']:command('copy-'+name,B+['cp',str(priv/name),cid+':/var/lib/postgresql/'+name],environment=E)
     command('cert-owner',B+['exec','--user','root',cid,'chown','postgres:postgres','/var/lib/postgresql/server.key','/var/lib/postgresql/server.crt'],environment=E)
     admin=B+['exec','-i','--user','postgres',cid,'psql','-X','-v','ON_ERROR_STOP=1','-U','mp_owner','-d','mp_f8'];pw=secrets.token_urlsafe(32);pwf=priv/'test-password-a2';pwf.write_text(pw);pwf.chmod(0o600)
     statements=["ALTER SYSTEM SET ssl='on'","ALTER SYSTEM SET ssl_cert_file='/var/lib/postgresql/server.crt'","ALTER SYSTEM SET ssl_key_file='/var/lib/postgresql/server.key'","CREATE ROLE mp_test_canon_a2 LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD '"+pw+"'","CREATE DATABASE mp_f8_canon_a2 OWNER mp_test_canon_a2 TEMPLATE template0","REVOKE ALL ON DATABASE mp_f8_canon_a2 FROM PUBLIC","GRANT CONNECT,CREATE,TEMP ON DATABASE mp_f8_canon_a2 TO mp_test_canon_a2"]
     for role in ('mp_api', 'mp_worker', 'mp_combined', 'mp_readonly'):
      password=secrets.token_urlsafe(32)
      secret=priv/(role+'-password')
      secret.touch(mode=0o600)
      secret.write_text(password)
      statements.extend(["CREATE ROLE "+role+" LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD '"+password+"'",
                         "ALTER ROLE "+role+" IN DATABASE mp_f8_canon_a2 SET search_path = pg_catalog",
                         "GRANT CONNECT ON DATABASE mp_f8_canon_a2 TO "+role])
     statements.append('GRANT mp_api, mp_worker TO mp_combined WITH INHERIT TRUE, SET FALSE')
     for i,sql in enumerate(statements):command('db-init-'+str(i),admin,input=sql+';',environment=E)
     command('schema-grant',admin[:-1]+['mp_f8_canon_a2'],input='GRANT USAGE,CREATE ON SCHEMA public TO mp_test_canon_a2;',environment=E);command('restart-pg',B+['restart',cid],environment=E)
     # The image's initialization-only server has a Unix socket but no TCP listener. Require the
     # final server, and repeat the same readiness condition after the explicit TLS restart.
     for _ in range(80):
      if subprocess.run(B+['exec','--user','postgres',cid,'pg_isready','-h','127.0.0.1','-U','mp_owner','-d','mp_f8'],env=E,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL).returncode==0:break
      time.sleep(.2)
     else:raise RuntimeError('PostgreSQL TLS restart readiness timeout')
     d=inspect(cid);pid=d['State']['Pid'];sys.path.insert(0,str(W/'scripts/testinfra'));from controlled_launch import birth
     c={'container_id':cid,'run':'canon','attempt':'a2','database':'mp_f8_canon_a2','role':'mp_test_canon_a2','pid':pid,'network_namespace':os.readlink('/proc/'+str(pid)+'/ns/net'),'user_namespace':os.readlink('/proc/'+str(pid)+'/ns/user'),'ca':str(priv/'ca.crt'),'password_file':str(pwf),'volume':volume};(R/'07-runtime/local-context.json').write_text(json.dumps(c));binding={k:c[k] for k in ['container_id','network_namespace','user_namespace','ca','run','attempt']};binding.update(identity=birth(pid),source=str(source_copy),runtime_dirs=[str(R/'03-build/outputs'),str(R/'03-build/gradle-home/caches/modules-2/files-2.1'),str(source_copy)],scratch=str(R/'04-tests'),launch='local-validation');bf=R/'07-runtime/binding.json';bf.write_text(json.dumps(binding));bf.chmod(0o600)
     if a.use_temporal:
      tid=command('create-temporal',prefix+B+['run','-d','--pull=never','--name','f8-temporal-'+run,'--label','media-platform.f8-run='+run,'--network=container:'+cid,'--pids-limit=128','--ulimit=core=0:0','--env','GOMEMLIMIT=512MiB','--env','GOMAXPROCS=2','docker.io/temporalio/temporal:latest','server','start-dev','--ip','127.0.0.1','--namespace','f8-pg18-'+run,'--db-filename','/tmp/temporal.sqlite'],environment=E);(R/'07-runtime/temporal-id').write_text(tid)
     sys.path.insert(0,str(HELP))
     from postgres_suite import run_postgres_suite
     if a.pg_temporal:
      server = inspect(tid)
      if not server['State']['Running'] or server['HostConfig']['NetworkMode'] != 'container:'+cid:
       raise RuntimeError('isolated test Temporal identity unavailable')
      require_idle_test_namespace(B, E, tid, command, 'before')
     pg18_suite_ok=run_postgres_suite(R, source_copy, binding, admin, E, command, a.pg18_target, a.pg18_mode, a.pg18_impact)
     (R/'07-runtime/final-db-job.txt').write_text(str(R/'04-tests/pg18'))
     if a.pg_temporal:
      require_idle_test_namespace(B, E, tid, command, 'after')
     if pg18_suite_ok is False:
      (R/'pg18-failure.json').write_text(json.dumps({'executor_closed':True,'clients_started':False}))
      raise RuntimeError('PG18 failed before application startup')
     if a.pg18_only:
      if pg18_suite_ok is not True:raise RuntimeError('missing mandatory PG18 results')
      from close_multitrack_runtime import close
      close(B,E,R,run,volume,None,command)
      raise SystemExit(0)
     command('migrate-application',['python3','-B',str(HELP/'migrate_database.py')])
     if not a.services_only:
      command('enroll-owned-worker',['python3','-B',str(HELP/'enroll_local_worker.py'),'COMBINED' if a.combined_smoke else 'WORKER'])
     clients=subprocess.Popen(['python3','-B',str(HELP/'run_apps.py'),'--fresh','--bootstrap',*(['--combined'] if a.combined_smoke else []),*(['--replace-worker'] if a.replace_worker else [])],env=env,stdout=(R/'apps-driver.stdout').open('w'),stderr=(R/'apps-driver.stderr').open('w'))
     for _ in range(120):
      current=R/'07-runtime/current-apps.txt'
      if current.exists():
       app=Path(current.read_text().strip());f=app/'api.log'
       if f.exists() and 'Started PlatformApplication' in f.read_text():break
      if clients.poll() is not None:raise RuntimeError('application startup failed')
      time.sleep(1)
     else:raise RuntimeError('application startup deadline')
     if a.services_only:
      command('services-health',['python3','-B',str(HELP/'check_services.py')],timeout=240)
     else:
      if a.nle_multitrack:
       command('exercise_nle_multitrack',['python3','-B',str(HELP/'exercise_nle_workflow.py')],timeout=300)
       if a.n12_opacity:
        command('n12-opacity-browser',['python3','-B',str(HELP/'n01_history_browser.py'),'--opacity'],timeout=700)
        if a.n13_dissolve:command('n13-dissolve-browser',['python3','-B',str(HELP/'n01_history_browser.py'),'--dissolve'],timeout=700)
        if a.n14_position:command('n14-position-browser',['python3','-B',str(HELP/'n01_history_browser.py'),'--position'],timeout=700)
        if a.n15_subtitle:
         command('n15-subtitle-browser',['python3','-B',str(HELP/'n01_history_browser.py'),'--subtitle'],timeout=700)
         command('n15-subtitle-correction-browser',['python3','-B',str(HELP/'n01_history_browser.py'),'--subtitle-correction'],timeout=700)
        if a.n16_motion:
         for kind in ('clip','subtitle','hd'):
          command('n16-'+kind,['python3','-B',str(HELP/'n01_history_browser.py'),'--n16-'+kind],timeout=900)
        if a.n17_raster_quality:
         for kind in ('raster','dense'):
          command('n17-'+kind,['python3','-B',str(HELP/'n01_history_browser.py'),'--n17-'+kind],timeout=900)
        if a.n18_font_profiles:
         command('n18-font-profiles',['python3','-B',str(HELP/'n01_history_browser.py'),'--n18-fonts'],timeout=900)
        if a.n19_inline_fonts:
         command('n19-inline-fonts',['python3','-B',str(HELP/'n01_history_browser.py'),'--n19-inline'],timeout=900)
       else:
        command('nle-multitrack-browser',['python3','-B',str(HELP/'nle_workflow_browser.py')],timeout=1500)
        command('verify-multitrack-bmf',['python3','-B',str(HELP/'check_nle_multitrack.py')],timeout=120)
      elif a.nle_workflow:
       command('exercise_nle_workflow',['python3','-B',str(HELP/'exercise_nle_workflow.py')],timeout=300)
       command('nle-workflow-browser',['python3','-B',str(HELP/'nle_workflow_browser.py')],timeout=1500)
       command('check_nle_workflow',['python3','-B',str(HELP/'check_nle_workflow.py')],timeout=300)
      else:
       primary='replace_worker' if a.replace_worker else 'exercise_timeline_split' if a.timeline_split else 'exercise_operation_batch' if a.operation_batch else ('exercise_single_video_no_audio' if a.scenario=='single-video-no-audio' else ('exercise_multi_clip_no_audio' if a.scenario=='multi-clip-no-audio' else ('exercise_timeline_operation_editing' if a.timeline_operation_editing else 'exercise_render_submission')))
       exercises=[primary,
                 *(['check_operation_confirmation'] if a.operation_batch and not a.combined_smoke else []),
                 'check_product','runtime_proof',*(['bmf_render_evidence'] if a.provider=='bmf' and a.scenario=='single-video-no-audio' else []),
                 *([] if primary not in ('exercise_render_submission','replace_worker') else ['check_media_capabilities']),
                 *([] if a.combined_smoke else ['check_cancel'])]
       for name in exercises:command(name,['python3','-B',str(HELP/(name+'.py'))],timeout=1020 if name=='replace_worker' else 300)
       if a.partial_render_streams:
        command('required-ambiguous-source',['python3','-B',str(HELP/'exercise_render_submission.py'),'--required-ambiguous-source'])
       if a.timeline_split:command('split-browser',['python3','-B',str(HELP/'nle_split_browser.py')],timeout=900)
       if a.n01_history:command('n01-history-browser',['python3','-B',str(HELP/'n01_history_browser.py')],timeout=700)
       if a.n02_branches:command('n02-branches-browser',['python3','-B',str(HELP/'n01_history_browser.py'),'--branches'],timeout=700)
       if a.nle_browser:command('nle-browser',['python3','-B',str(HELP/'nle_browser.py')],timeout=900)
      (R/'product-result.json').write_text(json.dumps({'result':'PASS','source':str(W),'real_pg18':True,'media_provider':a.provider,'scenario':a.scenario,'runtime_mode':'COMBINED' if a.combined_smoke else 'API_WORKER','independent_api_worker':not a.combined_smoke,'real_api_worker_temporal_ffmpeg_http_download':True,'deployment':'DEPLOYMENT_ISOLATION_NOT_VERIFIED'}))
     # Report the actual authenticated PostgreSQL sessions while the processes are still alive.
     runtime_sessions=command('runtime-db-sessions',admin+['-A','-t'],environment=E,input=
         "select usename from pg_stat_activity where datname='mp_f8_canon_a2' and backend_type='client backend' group by usename order by usename;")
     expected_sessions={'mp_combined'} if a.combined_smoke else {'mp_api','mp_worker'}
     if set(runtime_sessions.splitlines())!=expected_sessions:raise RuntimeError('Unexpected authenticated runtime database sessions')
    finally:
     if clients:
      current=R/'07-runtime/current-apps.txt'
      if current.exists():(Path(current.read_text().strip())/'STOP').touch()
      clients.wait(timeout=60)
     # Fail closed on client uncertainty. On a failed run, retain owned resources and evidence.
     if (a.nle_multitrack or (R/'pg18-failure.json').exists()) and B is not None:
      sys.path.insert(0,str(HELP))
      from close_multitrack_runtime import close
      close(B,E,R,run,volume,clients,command)
     elif cid and tid and ((R/'product-result.json').exists() or (R/'services-health.json').exists()):
      proof=json.loads((Path((R/'07-runtime/current-apps.txt').read_text().strip())/'complete.json').read_text());dbproof=json.loads((R/'04-tests/pg18/result.json').read_text());assert proof['all_children_reaped'] and dbproof['executor_closed']
      active=json.loads(command('active-workflows',B+['exec',tid,'temporal','--address','127.0.0.1:7233','--namespace','f8-pg18-'+run,'workflow','list','--query',"ExecutionStatus = 'Running'",'--output','json'],environment=E));assert active==[] or active=={'executions':[]}
      inspect(cid);inspect(tid);sql="ALTER ROLE mp_test_canon_a2 NOLOGIN; ALTER DATABASE mp_f8_canon_a2 ALLOW_CONNECTIONS false; SELECT count(*) FROM pg_stat_activity WHERE datname='mp_f8_canon_a2';";command('fence-zero-sessions',admin,input=sql,environment=E)
      # Clients have ended; require zero exact database sessions rather than terminating unrelated sessions.
      for observation in range(60):
       n=command('confirm-zero-sessions-'+str(observation),admin+['-A','-t'],input="select count(*) from pg_stat_activity where datname='mp_f8_canon_a2';",environment=E)
       if n=='0':break
       time.sleep(.25)
      else:raise RuntimeError('owned database sessions remain; resources retained')
      for ident in [tid,cid]:
       inspect(ident);command('stop-'+ident[:12],B+['stop','--time','30',ident],environment=E);d=inspect(ident);assert not d['State']['Running'] and d['State']['Pid']==0;command('remove-'+ident[:12],B+['rm',ident],environment=E)
      d=json.loads(command('inspect-volume',B+['volume','inspect',volume],environment=E))[0];assert d['Name']==volume and d['Labels']['media-platform.f8-run']==run;command('remove-volume',B+['volume','rm',volume],environment=E);(R/'cleanup.json').write_text(json.dumps({'result':'PASS','exact_containers':[tid,cid],'exact_volume':volume,'clients_complete':True,'zero_sessions':True}))

    # Overall success is published only after all owned resources have been closed and cleaned.
    if clients is not None and clients.returncode != 0:
     raise RuntimeError('Application supervisor failed; see apps-driver.stderr')
    if pg18_suite_ok is False:
     raise RuntimeError("PostgreSQL class suite failed; see 04-tests/pg18/result.json")
    if a.services_only:
     service=json.loads((R/'services-health.json').read_text());cleanup=json.loads((R/'cleanup.json').read_text());assert service['result']=='PASS' and cleanup['result']=='PASS'
     (R/'services-result.json').write_text(json.dumps({**service,'cleanup':'PASS','nle_isolation':'NOT_VERIFIED'}))
     raise SystemExit(0)
    product=json.loads((R/'product-result.json').read_text());cleanup=json.loads((R/'cleanup.json').read_text());assert cleanup['result']=='PASS'
    (R/'result.json').write_text(json.dumps({**product,'cleanup':'PASS'}))
    print('RENDER_LOCAL_VALIDATION_PASS '+str(R),flush=True)
