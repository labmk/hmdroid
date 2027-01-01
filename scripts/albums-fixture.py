"""Invented albums using hmedia's public collection declaration and pinned §16.

Source: hmedia 1959cc7ac59cb9bf925ca154471daea5e51d6ed7,
backend/app/api/{routing,collections,views}.py. Photos use its `photograph` kind;
collection fields/resource alignment and newest-id-first list order are unchanged.
Only data, localized fixture labels and unrelated photo actions are synthetic.
"""
import copy, hashlib, json, struct, threading, zlib
from urllib.parse import urlsplit, parse_qs


def image(number):
    width, height = 192, 128
    colors = [(48, 116, 104), (188, 103, 67), (69, 100, 165), (187, 147, 49), (139, 86, 137)]
    color = colors[number-1]
    raw = b''.join(b'\0'+b''.join(bytes(color if (x//32+y//32)%2 else tuple(min(255,c+35) for c in color)) for x in range(width)) for y in range(height))
    def chunk(kind, value):return struct.pack('>I', len(value))+kind+value+struct.pack('>I',zlib.crc32(kind+value)&0xffffffff)
    return b'\x89PNG\r\n\x1a\n'+chunk(b'IHDR',struct.pack('>IIBBBBB',width,height,8,2,0,0,0))+chunk(b'IDAT',zlib.compress(raw))+chunk(b'IEND',b'')


def configure(mock, root, requests):
    photo = {'kind':'photograph','title':{'en':'Photographs'},'icon':'photo','layouts':['gallery'],
        'list':{'path':'api/hm/items','page':'cursor','preview':'preview'}, 'detail':{'path':'api/hm/items/{id}'},
        'gallery':{'columns':[2,3],'tile':'square'},'fields':[
            {'key':'description','type':'text','role':'title'}, {'key':'thumb','type':'image','role':'thumb'},
            {'key':'preview','type':'image'}, {'key':'file','type':'image'}], 'actions':[
            {'id':'album-new','label':{'en':'New album'},'method':'POST','path':'api/hm/collections/new','many':True,
             'form':[{'key':'title','type':'string','label':'Title','labels':{'en':'Title'}}]}]}
    collection = {'kind':'collection','title':{'en':'Albums'},'icon':'collection',
        'list':{'path':'api/hm/collections','page':'cursor'},'detail':{'path':'api/hm/collections/{id}'},
        'fields':[{'key':'title','type':'text','role':'title','label':{'en':'Title'}},
            {'key':'count','type':'number','role':'subtitle','label':{'en':'Photos'}},
            {'key':'cover','type':'image','role':'thumb','label':{'en':'Cover'}},
            {'key':'items','type':'ref','of':'photograph','many':True,'label':{'en':'Photos'}},
            {'key':'chapters','type':'text','many':True,'label':{'en':'Chapters'}}], 'layouts':['list'],'actions':[]}
    contract={'contract':'2.30','app':'hmfoto','name':'HMFoto','version':'0.01.0','health':'healthz','settings':[],'base_path':'/demo',
        'entities':['photograph','collection'],'views':'api/hm/views','sync':{'url':'api/hm/sync','kinds':['collection']}}
    views={'schema':'hm-views/1','entities':[photo,collection]}
    fixture={'contract':contract,'views':views,'files':{str(i):image(i) for i in range(1,6)},'rev':2,'changes':{},'mutex':threading.RLock(),'offline':False}
    def change(id, rev, members, title):
        uri='hm://hmfoto/collection/'+id
        return {'uri':uri,'rev':rev,'item':{'id':id,'title':title,'count':len(members),
                'cover':f'api/memes/{members[0]}/thumbnail?o=1' if members else None,
                'items':['hm://hmfoto/photograph/'+i for i in members],'chapters':[]},
            'resources':[{'path':f'api/memes/{i}/file','sha256':hashlib.sha256(fixture['files'][i]).hexdigest(),
                'bytes':len(fixture['files'][i]),'mime':'image/png','optional':True} for i in members]}
    fixture['changes']={'20':change('20',1,['3','1','2','4'],'Invented summer'), '10':change('10',2,['1','2'],'Invented shared')}
    def republish():
        with fixture['mutex']:
            fixture['rev']=3;fixture['changes']['20']=change('20',3,['4','1','5','3'],'Invented summer')
    def tombstone():
        with fixture['mutex']:
            fixture['rev']=4;fixture['changes']['20']={'uri':'hm://hmfoto/collection/20','rev':4,'deleted':True}
    fixture.update(republish=republish,tombstone=tombstone)
    original=mock.H.do_GET
    original_post=mock.H.do_POST
    def get(handler):
        url=urlsplit(handler.path);path=url.path;q={k:v[0] for k,v in parse_qs(url.query).items()}
        if path=='/_hmc/api/apps':
            if not handler.identity():return handler.send(401,{'error':'unauthenticated'})
            return handler.send(200,{'apps':[{'app':'hmfoto','name':'HMFoto','base_path':'/demo'}],'contract':'2.30','home':[]})
        if not path.startswith('/demo/'):return original(handler)
        if path.endswith('/.well-known/hm-app.json'):return handler.send(200,contract)
        if not handler.identity():return handler.send(401,{'error':'unauthenticated'})
        requests.append({'kind':'albumsRead','path':path,'query':q,'cookie':bool(handler.headers.get('Cookie'))})
        if fixture['offline']:return handler.send(503,{'error':'Invented offline boundary'})
        if path=='/demo/api/hm/views':return handler.send(200,views)
        if path=='/demo/api/hm/sync':
            with fixture['mutex']:
                since=int(q['since']) if 'since' in q else None
                changes=[copy.deepcopy(c) for c in fixture['changes'].values() if (since is None and not c.get('deleted')) or since is not None and c['rev']>since]
                return handler.send(200,{'as_of':fixture['rev'],'scope':'invented-albums','next':None,'changes':changes})
        if path.startswith('/demo/api/memes/'):
            id=path.split('/')[4]
            return handler.send(200,fixture['files'][id],'image/png')
        if path=='/demo/api/hm/items':
            return handler.send(200,{'items':[{'id':str(i),'description':'Invented photograph '+str(i),
                'thumb':f'api/memes/{i}/thumbnail','preview':f'api/memes/{i}/preview','file':f'api/memes/{i}/file'} for i in range(1,6)],'next':None})
        if path=='/demo/api/hm/collections':
            return handler.send(200,{'items':[c['item'] for id,c in sorted(fixture['changes'].items(),reverse=True) if not c.get('deleted')],'next':None})
        return handler.send(404,{'error':'No invented album route'})
    mock.H.do_GET=get
    def post(handler):
        if handler.path != '/demo/api/hm/collections/new':
            return original_post(handler)
        if not handler.identity():
            return handler.send(401, {'error':'unauthenticated'})
        body = handler.body()
        requests.append({'kind':'newAlbum','path':handler.path,'body':body})
        ids, title = body.get('ids'), body.get('title')
        if not ids or any(item not in fixture['files'] for item in ids) or not title:
            return handler.send(400, {'error':'Choose at least one photo and enter a title.'})
        with fixture['mutex']:
            fixture['rev'] += 1
            fixture['changes']['30'] = change('30', fixture['rev'], ids, title)
        return handler.send(204, b'')
    mock.H.do_POST=post
    return fixture
