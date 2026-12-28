"""An invented HMFoto that follows the photo board, on the pinned mock's own board and photo rules (§4, §17).

The mock's library is its demo app's notes. Here the same functions answer for `hm://hmfoto/photograph/<id>`,
so the client is checked against the pinned rules and not against a second reading of them.
"""
import email.parser, email.policy, hashlib, json, re, struct, time, zlib
from urllib.parse import urlsplit, parse_qs

PHOTO='hm://hmfoto/photograph/';NOTE='hm://demo/note/'


def configure(mock, root, requests):
    fixture={'faults':{},'uploads':{},'deletes':[]}
    contract={'contract':'2.30','app':'hmfoto','name':'HMFoto','version':'0.01.0','health':'healthz','settings':[],'base_path':'/hmfoto',
        'photo_sync':mock.DEMO_CONTRACT['photo_sync']}
    def renamed(value, old, new):return json.loads(json.dumps(value).replace(old,new))
    def board(sub):return dict(mock.hmc_board(sub),app='hmfoto')
    def policy(**changes):
        status,value=mock.hmc_board_put('alice',str(mock.board_stored('alice')['revision']),changes)
        assert status==200,value
        return value
    def age(name, days):mock.DEMO_ITEMS[name.split('.')[0]]['stored']=time.time()-days*86400
    def delete_in_app(name):
        iid=name.split('.')[0];mock.photo_deleted(iid);del mock.DEMO_ITEMS[iid]
    fixture.update(policy=policy,age=age,delete_in_app=delete_in_app,board=board)
    # The mock's corrected file is one pixel. A device compares sizes, so here it has the shown size of its photograph.
    small=mock.tiny_png
    def sized(seed):
        size=fixture['uploads'].get(seed.split(':')[0],{}).get('shown')
        if not size:return small(seed) if not seed.split(':')[0].isdigit() else picture(seed,(160,120))
        return picture(seed,size)
    def picture(seed, size):
        def chunk(kind, value):return struct.pack('>I',len(value))+kind+value+struct.pack('>I',zlib.crc32(kind+value))
        rgb=hashlib.sha256(seed.encode()).digest()[:3]
        return b'\x89PNG\r\n\x1a\n'+chunk(b'IHDR',struct.pack('>IIBBBBB',*size,8,2,0,0,0))+chunk(b'IDAT',zlib.compress((b'\0'+rgb*size[0])*size[1]))+chunk(b'IEND',b'')
    mock.tiny_png=sized
    def plant(name, shown=None, **finding):
        iid=name.split('.')[0];fixture['uploads'][iid]['shown']=shown
        error=mock.photo_plant([{'uri':NOTE+iid,**finding}]);assert error is None,error
    fixture.update(plant=plant)
    apps={'apps':[{'app':'hmfoto','name':'HMFoto','base_path':'/hmfoto'}],'contract':'2.30','home':[]}
    get,post,put=mock.H.do_GET,mock.H.do_POST,mock.H.do_PUT

    def do_get(handler):
        url=urlsplit(handler.path);path=url.path;q={k:v[0] for k,v in parse_qs(url.query).items()}
        if path=='/hmfoto/.well-known/hm-app.json':return handler.send(200,contract)
        if path not in ('/_hmc/api/apps','/_hmc/api/sync-board','/_hmc/api/ingest/sources','/_hmc/sync') and not path.startswith('/hmfoto/'):return get(handler)
        who=handler.identity()
        if not who:return handler.send(401,{'error':'unauthenticated'})
        if path=='/_hmc/api/apps':return handler.send(200,apps)
        if path=='/_hmc/sync':return handler.send(200,'<!doctype html><meta name="viewport" content="width=device-width"><h1>Invented photo policy</h1>','text/html')
        if path=='/_hmc/api/sync-board':
            requests.append({'kind':'boardRead'})
            if fixture['faults'].get('board'):return handler.send(503,{'error':'Invented policy outage'})
            return handler.send(200,board(who['sub']))
        if path=='/_hmc/api/ingest/sources':return handler.send(200,{'sources':list(fixture['uploads'].values()),'next':None})
        if path=='/hmfoto/api/memes/device-delete-requests':return handler.send(200,{'requests':[],'next':int(q['after'])})
        if path=='/hmfoto/api/v1/photo-sync/deletes':
            status,value=mock.photo_deletes(who['sub'],q);requests.append({'kind':'boardDeletes','after':q.get('after')})
            return handler.send(status,renamed(value,NOTE,PHOTO))
        route=path.removeprefix('/hmfoto/api/v1/photo-sync/');sub=who['sub']
        preview=re.fullmatch(r'corrections/(\d+)/preview',route)
        if preview:return handler.send(*mock.photo_preview(sub,int(preview[1]),q))
        if route=='versions/file':
            answer=mock.photo_version_file(sub,{**q,'uri':q['uri'].replace(PHOTO,NOTE)})
            requests.append({'kind':'versionFile','item':q['uri'].rsplit('/',1)[1],'status':answer[0]});return handler.send(*answer[:3])
        if route in ('corrections','versions'):
            status,value=(mock.photo_corrections if route=='corrections' else mock.photo_versions)(sub,q)
            return handler.send(status,renamed(value,NOTE,PHOTO))
        return handler.send(404,{'error':'no such route'})

    def do_post(handler):
        path=urlsplit(handler.path).path
        if path not in ('/_hmc/api/ingest','/_hmc/api/ingest/claim') and not path.startswith('/hmfoto/'):return post(handler)
        raw=handler.raw_body();who=handler.identity()
        if not who:return handler.send(401,{'error':'unauthenticated'})
        if path=='/_hmc/api/ingest/claim':
            items=json.loads(raw)['items'];held={u['sha256'] for u in fixture['uploads'].values()};requests.append({'kind':'claim','items':items})
            return handler.send(200,{'claimed':[i['sha256'] for i in items if i['sha256'] in held],'unknown':[i['sha256'] for i in items if i['sha256'] not in held]})
        if path=='/_hmc/api/ingest':
            message=email.parser.BytesParser(policy=email.policy.default).parsebytes(('Content-Type: '+handler.headers['Content-Type']+'\r\nMIME-Version: 1.0\r\n\r\n').encode()+raw)
            parts={p.get_param('name',header='content-disposition'):p for p in message.iter_parts()}
            data=parts['file'].get_payload(decode=True);name=parts['file'].get_filename();source=parts['source'].get_payload(decode=True).decode()
            sha=hashlib.sha256(data).hexdigest();iid=name.split('.')[0]
            mock.DEMO_ITEMS[iid]={'id':iid,'owner':who['sub'],'sha256':sha,'stored':time.time(),'label':name,'text':''}
            fixture['uploads'][iid]={'sha256':sha,'source':source,'bytes':len(data),'result':'live'}
            requests.append({'kind':'boardUpload','name':name})
            return handler.send(200,{'receipts':[{'id':len(fixture['uploads']),'app':'hmfoto','uri':PHOTO+iid,'at':int(time.time()),'sha256':sha,'result':'delivered','filename':name,'source':source}]})
        body=renamed(json.loads(raw),PHOTO,NOTE)
        if path=='/hmfoto/api/v1/photo-sync/proof':
            requests.append({'kind':'proof','items':[i['uri'].rsplit('/',1)[1] for i in body['items']]})
            status,value=mock.photo_proof(who['sub'],body);return handler.send(status,renamed(value,NOTE,PHOTO))
        if path in ('/hmfoto/api/v1/photo-sync/corrections/decide','/hmfoto/api/v1/photo-sync/corrections/accept-above'):
            assert handler.headers.get('Idempotency-Key');requests.append({'kind':'decide','body':body})
            status,value=(mock.photo_decide if path.endswith('decide') else mock.photo_accept_above)(who['sub'],body)
            return handler.send(status,renamed(value,NOTE,PHOTO))
        if path=='/hmfoto/api/v1/photo-sync/bin':
            key=handler.headers.get('Idempotency-Key');known=fixture.setdefault('keys',{})
            requests.append({'kind':'bin','items':sorted(i['uri'].rsplit('/',1)[1] for i in body['items']),'key':key,'board':handler.headers.get('X-HM-Board'),'confirmed':body['confirmed']})
            if key not in known:known[key]=mock.photo_bin(who['sub'],handler.headers.get('X-HM-Board'),body)
            status,value=known[key]
            if fixture['faults'].pop('loseBin',False):return handler.send(503,{'error':'Invented lost answer'})
            return handler.send(status,renamed(value,NOTE,PHOTO))
        return handler.send(404,{'error':'no such route'})

    def do_put(handler):
        path=urlsplit(handler.path).path
        if path=='/_hmc/api/sync-board':
            raw=handler.raw_body();who=handler.identity();requests.append({'kind':'boardWrite','match':handler.headers.get('If-Match'),'body':json.loads(raw)})
            status,value=mock.hmc_board_put(who['sub'],handler.headers.get('If-Match'),json.loads(raw))
            return handler.send(status,dict(value,app='hmfoto') if status==200 else value)
        if path.startswith('/_hmc/api/sync-board/devices/'):
            raw=handler.raw_body();who=handler.identity();status,value=mock.hmc_board_device(who['sub'],path.rsplit('/',1)[1],json.loads(raw))
            requests.append({'kind':'deviceReport','status':status,'body':json.loads(raw)});return handler.send(status,value)
        return put(handler)
    mock.H.do_GET,mock.H.do_POST,mock.H.do_PUT=do_get,do_post,do_put
    return fixture
