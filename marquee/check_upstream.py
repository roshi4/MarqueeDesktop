"""Select an official desktop release and validate the exact source for both builds."""
import json, os, re, subprocess, sys, urllib.request
from pathlib import Path

repo = os.environ['GITHUB_REPOSITORY']
source = 'NuvioMedia/NuvioDesktop'
base = '1d282e566d35438e20906bf5e71ac8cabef03797'
head = os.environ['GITHUB_SHA']
approval = os.getenv('APPROVE_RUN', '')
patch = Path('marquee/v0.7.0.patch').resolve()

def api(project, path):
    headers = {'Accept':'application/vnd.github+json','User-Agent':'Marquee-upstream'}
    if project == repo:
        headers['Authorization'] = 'Bearer ' + os.environ['GH_TOKEN']
    req = urllib.request.Request(f'https://api.github.com/repos/{project}/{path}', headers=headers)
    with urllib.request.urlopen(req, timeout=45) as response:
        return json.load(response)

def report(message):
    print(message, flush=True)
    with open(os.environ['GITHUB_STEP_SUMMARY'],'a') as out:
        print(message, file=out)

def stop(message):
    report(message)
    sys.exit(1 if approval else 0)

def git(*args):
    return subprocess.check_output(['git','-C','upstream',*args],text=True).strip()

def select(rows):
    valid = [r for r in rows if not r['draft'] and r.get('published_at') and
             re.fullmatch(r'v?\d+\.\d+\.\d+(?:[-.][A-Za-z0-9.-]+)?',r['tag_name'])]
    return max(valid,key=lambda r:r['published_at'],default=None)

def next_version(rows):
    releases = [(tuple(map(int,r['tag_name'][1:].split('.'))),r) for r in rows if
                not r['draft'] and not r['prerelease'] and re.fullmatch(r'v\d+\.\d+\.\d+',r['tag_name'])]
    version,last = max(releases, key=lambda item:item[0],default=((0,7,0),{}))
    match = re.search(r'^Nuvio commit: ([a-f0-9]{40})$',last.get('body') or '',re.M)
    a,b,c = max(version,(0,7,0))
    return f'{a}.{b}.{c+1}',match[1] if match else base

def main():
    if approval:
        if not re.fullmatch('[1-9][0-9]{0,18}', approval): sys.exit('Enter a numeric candidate run ID.')
        run = api(repo, 'actions/runs/'+approval)
        if not (run['path']=='.github/workflows/Marquee-upstream.yml' and run['head_branch']=='main'
                and run['head_sha']==head and run['event'] in ('schedule','workflow_dispatch','push')
                and run['conclusion']=='success' and run['head_repository']['full_name']==repo):
            sys.exit('Approval requires a successful candidate from this workflow on current main.')
    latest = select(api(source,'releases?per_page=100'))
    if not latest: sys.exit('No published Nuvio Desktop version found.')
    tag = latest['tag_name']
    version,previous = next_version(api(repo,'releases?per_page=100'))
    Path('upstream').mkdir()
    git('init','-q')
    git('remote','add','origin','https://github.com/'+source+'.git')
    git('fetch','--no-tags','--filter=blob:none','origin','refs/tags/'+tag)
    revision = git('rev-parse','FETCH_HEAD^{commit}')
    report(f'Latest [Nuvio {tag}](https://github.com/{source}/releases/tag/{tag}) at `{revision}`.')
    if revision == previous: stop('Already covered by Marquee.')
    # Never downgrade from a newer development snapshot or silently switch histories.
    if subprocess.run(['git','-C','upstream','merge-base','--is-ancestor',previous,revision]).returncode:
        comparison = api(source,'compare/'+previous+'...'+revision)['status']
        if comparison in ('behind','identical'): stop('Marquee already includes this upstream release.')
        if comparison!='ahead': sys.exit('Upstream history diverged. Review before building.')
    key = f'candidate-{version}-{revision}-{head}'
    if approval:
        markers = api(repo,f'actions/runs/{approval}/artifacts?per_page=100')['artifacts']
        if not any(a['name']==key and not a['expired'] for a in markers):
            sys.exit('Run is stale, expired, or has no matching tested candidate.')
        if not any(r['tag_name']=='v0.7.0' and not r['draft'] for r in api(repo,'releases?per_page=100')):
            sys.exit('Publish the initial 0.7.0 updater release first.')
    else:
        if os.environ['GITHUB_EVENT_NAME']=='schedule':
            markers = api(repo,'actions/artifacts?name='+key)['artifacts']
            for marker in markers:
                if not marker['expired'] and marker['name']==key:
                    link = marker['workflow_run']['id']
                    stop(f'Already staged. [Review run {link}](https://github.com/{repo}/actions/runs/{link}).')
        git('checkout','--detach',revision)
        report(f'[Review upstream changes](https://github.com/{source}/compare/{previous}...{revision}) for Marquee {version}.')
        git('apply','--check','--ignore-space-change',str(patch))
        git('apply','--ignore-space-change',str(patch))
        if not Path('upstream/composeApp/src/desktopMain/kotlin/com/nuvio/app/features/updater/MarqueeRelease.kt').exists():
            sys.exit('Missing Marquee updater after patch.')
    with open(os.environ['GITHUB_OUTPUT'],'a') as out:
        print(f'version={version}\nrevision={revision}\ntag={tag}\nkey={key}',file=out)
if __name__ == '__main__': main()
