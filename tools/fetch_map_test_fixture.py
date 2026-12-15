#!/usr/bin/env python3
"""Acquire a tiny upstream test map, not user navigation data."""
from pathlib import Path
import hashlib
import json
import urllib.request

root=Path(__file__).resolve().parents[1]
api='https://api.github.com/repos/mapsforge/mapsforge/git/trees/master?recursive=1'
request=urllib.request.Request(api,headers={'User-Agent':'RideSync-development-fixture'})
tree=json.loads(urllib.request.urlopen(request,timeout=20).read())
path='mapsforge-map-reader/src/test/resources/with_data/output.map'
url=f'https://raw.githubusercontent.com/mapsforge/mapsforge/{tree["sha"]}/{path}'
data=urllib.request.urlopen(url,timeout=20).read()
assert len(data)<100_000 and data.startswith(b'mapsforge binary OSM')
folder=root/'android-app/app/src/testOffline/resources'
folder.mkdir(parents=True,exist_ok=True)
(folder/'fixture.map').write_bytes(data)
(folder/'fixture-origin.json').write_text(json.dumps({'repository':'https://github.com/mapsforge/mapsforge','commit':tree['sha'],'path':path,'sha256':hashlib.sha256(data).hexdigest(),'test_only':True},indent=2)+'\n')
print('test map acquired:',len(data),'bytes; SHA-256',hashlib.sha256(data).hexdigest())
