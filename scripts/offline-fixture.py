"""Invented trip/tree data on the pinned mock's session boundary, using public declarations only."""
import copy, hashlib, importlib.machinery, json, threading, uuid
from urllib.parse import urlsplit, parse_qs


def configure(mock, root, requests):
    trip = importlib.machinery.SourceFileLoader('offline_trip', str(root/'scripts/trip-fixture.py')).load_module().configure(mock, root, requests)
    trip_views = copy.deepcopy(mock.DEMO_VIEWS)
    document = next(e for e in trip_views['entities'] if e['kind']=='document')
    document['fields'].append({'key':'text','type':'text','label':{'en':'Text','ru':'Текст'}})
    for row in trip['data']['document']: row['text']=row.pop('_ocr', '')
    tree_views = json.loads((root/'docs/fixtures/hmtree-offline-views.json').read_text())
    tree_data = {
        'person': [
            {'id':'1','name':'Invented Ada','given':'Ada','surname':'Invented','sex':'F','born':'1980','note':'First carried person',
             'tree':['hm://hmtree/tree/1'],'partners':['hm://hmtree/person/2'],'at':{'lat':52.5,'lon':13.4}},
            {'id':'2','name':'Invented Ben','given':'Ben','surname':'Invented','sex':'M','born':'1981','note':'Never visited before disconnect',
             'tree':['hm://hmtree/tree/1'],'partners':['hm://hmtree/person/1']},
            {'id':'3','name':'Invented Cora','given':'Cora','surname':'Invented','sex':'F','tree':['hm://hmtree/tree/2']}],
        'tree':[{'id':'1','name':'Invented family','people':2,'role':'owner','archived':False,'open_to_linking':False},
                {'id':'2','name':'Another invented tree','people':1,'role':'owner','archived':False,'open_to_linking':False}],
        'union':[{'id':'1','name':'Ada and Ben','date':'2005','kind':'marriage','divorced':False,
                  'partners':['hm://hmtree/person/1','hm://hmtree/person/2'],'tree':['hm://hmtree/tree/1']}]
    }
    contracts = {}
    for app, mount, views, data in [('hmtrip','demo',trip_views,trip['data']),('hmtree','tree',tree_views,tree_data)]:
        contracts[app]={'contract':'2.30','app':app,'name':'HMTrip' if app=='hmtrip' else 'HMTree','version':'0.01.0','settings':[],
            'health':'healthz','base_path':'/'+mount,'entities':[e['kind'] for e in views['entities']],
            'views':'api/hm/views','sync':{'url':'api/hm/sync','kinds':[k for k in data if k not in ['photo','place']], 'stage':'api/v1/stage'}}
    fixture={'trip':trip,'views':{'hmtrip':trip_views,'hmtree':tree_views},'data':{'hmtrip':trip['data'],'hmtree':tree_data},
             'contracts':contracts,'rev':{'hmtrip':10,'hmtree':10},'scope':{'hmtrip':'initial','hmtree':'initial'},
             'changes':{'hmtrip':{},'hmtree':{}},'faults':{},'writes':[],'walks':{},'accepted':{},'mutex':threading.RLock()}
    def item_uri(app,kind,id):return f'hm://{app}/{kind}/{id}'
    def touch(app,kind,id,deleted=False):
        with fixture['mutex']:
            fixture['rev'][app]+=1
            uri=item_uri(app,kind,id)
            row=next((r for r in fixture['data'][app].get(kind,[]) if r['id']==id),None)
            c={'uri':uri,'rev':fixture['rev'][app]}
            if deleted:c['deleted']=True
            elif row is not None:c.update(item=copy.deepcopy(row),resources=[])
            fixture['changes'][app][uri]=c
            return c
    fixture['touch']=touch
    for app in ['hmtrip','hmtree']:
        for kind in contracts[app]['sync']['kinds']:
            for row in fixture['data'][app].get(kind,[]):
                fixture['changes'][app][item_uri(app,kind,row['id'])]={'uri':item_uri(app,kind,row['id']),'rev':1,'item':copy.deepcopy(row),'resources':[]}
    svg=b'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100"><rect width="100" height="100" fill="#8caea2"/></svg>'
    resources={ 'fixtures/'+key:(value[0],value[1]) for key,value in trip['files'].items() }
    resources['fixtures/document.svg']=(svg,'image/svg+xml')
    resources['fixtures/document-2.svg']=(svg.replace(b'#8caea2',b'#be967e'),'image/svg+xml')
    fixture['resources']=resources
    def add_resources(app,c):
        c=copy.deepcopy(c)
        if 'item' not in c:return c
        descriptors={}
        def visit(value):
            if isinstance(value,dict):
                if value.get('path') in resources:descriptors[value['path']]=resources[value['path']]
                for v in value.values():visit(v)
            elif isinstance(value,list):
                for v in value:visit(v)
            elif isinstance(value,str) and value in resources:descriptors[value]=resources[value]
        visit(c['item'])
        if app=='hmtrip' and c['uri'].startswith('hm://hmtrip/document/') and 'file' in c['item']:
            descriptors['fixtures/document-2.svg']=resources['fixtures/document-2.svg']
        c['resources']=[{'path':p,'sha256':hashlib.sha256(b).hexdigest(),'bytes':len(b),'mime':mime,'optional':False} for p,(b,mime) in descriptors.items()]
        return c
    def get(handler):
        url=urlsplit(handler.path);path=url.path;q={k:v[0] for k,v in parse_qs(url.query).items()}
        app='hmtrip' if path.startswith('/demo/') else 'hmtree' if path.startswith('/tree/') else None
        if path=='/_hmc/api/apps':
            who=handler.identity()
            if not who:return handler.send(401,{'error':'unauthenticated'})
            apps=[] if who['sub']=='bob' else [{'app':a,'name':c['name'],'base_path':c['base_path']} for a,c in contracts.items()]
            return handler.send(200,{'apps':apps,'contract':'2.30','home':[]})
        if fixture.get('webPage') and path=='/':return handler.send(200,b'<!doctype html><title>Invented page</title><p>Invented page</p><img src="/invented-picture.svg">','text/html')
        if fixture.get('webPage') and path=='/invented-picture.svg':
            picture=svg.replace(b'</svg>',b'<!--'+b'invented '*40000+b'--></svg>')
            # The mock marks every answer no-store; HMC lets a browser keep its pictures.
            handler.send_response(200);handler.send_header('Content-Type','image/svg+xml');handler.send_header('Content-Length',str(len(picture)))
            handler.send_header('Cache-Control','max-age=3600');handler.end_headers();handler.wfile.write(picture);return
        if app is None:return original_get(handler)
        if path.endswith('/.well-known/hm-app.json'):return handler.send(200,contracts[app])
        if not handler.identity():return handler.send(401,{'error':'unauthenticated'})
        route=path.split('/',2)[2]
        requests.append({'kind':'offlineRead','app':app,'path':route,'query':q})
        if route=='api/hm/views':
            if fixture['faults'].get('hold')==app:
                fixture['faults']['held']=True;fixture['release'].wait(60)
                # The app may have given up on this one request, which is what the hold is for.
                try:return handler.send(200,fixture['views'][app])
                except (BrokenPipeError,ConnectionResetError):handler.close_connection=True;return
            if fixture['faults'].get('metadata')==app:return handler.send(403,{'error':'Invented metadata refusal'})
            return handler.send(200,fixture['views'][app])
        if route=='api/hm/sync':
            with fixture['mutex']:
                if fixture['faults'].get('initial')==app:return handler.send(503,{'error':'Invented initial interruption'})
                if fixture['faults'].pop('stale',False):return handler.send(410,{'error':'Invented stale cursor'})
                if fixture['faults'].get('interrupt')==app and q.get('after'):
                    fixture['faults'].pop('interrupt');return handler.send(503,{'error':'Invented interrupted page'})
                if q.get('after'):
                    walk=fixture['walks'][q['after']];offset=walk['offset']
                else:
                    since=int(q['since']) if 'since' in q else None
                    changes=[add_resources(app,c) for c in fixture['changes'][app].values() if (since is None and not c.get('deleted')) or since is not None and c['rev']>since]
                    walk={'as_of':fixture['rev'][app],'scope':fixture['scope'][app],'changes':changes};offset=0
                subset=walk['changes'][offset:offset+2];next_=None
                if offset+2<len(walk['changes']):
                    next_=str(uuid.uuid4());fixture['walks'][next_]={**walk,'offset':offset+2}
                return handler.send(200,{'as_of':walk['as_of'],'scope':walk['scope'],'next':next_,'changes':subset})
        if route in resources:
            data,mime=resources[route]
            if fixture['faults'].get('corrupt'):data=b'corrupt invented bytes'
            return handler.send(200,data,mime)
        # The tree tabs' choices, asked only while no copy is kept; the entity's own list is another path.
        if app=='hmtree' and route=='api/hm/trees':
            return handler.send(200,{'items':[{'id':r['id'],'title':r['name']} for r in fixture['data'][app]['tree']]})
        views=fixture['views'][app]
        for e in views['entities']:
            if route==e['list']['path']:
                rows=fixture['data'][app].get(e['kind'],[])
                if q.get('q'):rows=[r for r in rows if q['q'].lower() in json.dumps(r).lower()]
                return handler.send(200,{'items':rows,'next':None})
            if '{id}' in e['detail']['path'] and route.startswith(e['detail']['path'].split('{id}')[0]):
                id=route.rsplit('/',1)[1];row=next((r for r in fixture['data'][app].get(e['kind'],[]) if r['id']==id),None)
                return handler.send(200,row) if row else handler.send(404,{'error':'gone'})
        return handler.send(404,{'error':'Offline fixture refuses undeclared reads'})
    original_get=mock.H.do_GET;mock.H.do_GET=get
    def mutation(method):
        original=getattr(mock.H,'do_'+method)
        def call(handler):
            url=urlsplit(handler.path);app='hmtrip' if url.path.startswith('/demo/api/hm/') else 'hmtree' if url.path.startswith('/tree/api/hm/') else None
            if app is None:return original(handler)
            who=handler.identity()
            if not who:return handler.send(401,{'error':'unauthenticated'})
            raw=handler.rfile.read(int(handler.headers.get('Content-Length','0')));body=json.loads(raw or b'{}');route=url.path.split('/',2)[2]
            key=handler.headers.get('Idempotency-Key');match=handler.headers.get('If-Match')
            fact={'kind':'offlineWrite','app':app,'method':method,'path':route,'body':body,'key':key,'match':match,'sha256':hashlib.sha256(raw).hexdigest()}
            fixture['writes'].append(fact);requests.append(fact)
            if fixture['faults'].get('busy'):return handler.send(503,{'error':'Invented pause'})
            if fixture['faults'].get('refuse'):return handler.send(400,{'error':'Invented refusal'})
            with fixture['mutex']:
                if key in fixture['accepted']:
                    old,answer=fixture['accepted'][key]
                    assert (old['method'],old['path'],old['sha256'],old['match'])==(method,route,fact['sha256'],match),'Frozen replay changed'
                    return handler.send(*answer)
                for e in fixture['views'][app]['entities']:
                    prefix=e['detail']['path'].split('{id}')[0]
                    if route.startswith(prefix) and '/' not in route[len(prefix):]:
                        id=route[len(prefix):];kind=e['kind'];uri=item_uri(app,kind,id);current=fixture['changes'][app].get(uri)
                        row=next((r for r in fixture['data'][app].get(kind,[]) if r['id']==id),None)
                        # Advance only the revision, preserving field values, to qualify retained equivalent drafts.
                        if row is not None and method=='PATCH' and fixture['faults'].get('equivalentConflict',0)>0:
                            fixture['faults']['equivalentConflict']-=1;current=touch(app,kind,id)
                        if current and current.get('deleted'):answer=(410,{'tombstone':current})
                        elif current and match is not None and match!='"'+str(current['rev'])+'"':answer=(412,{'rev':current['rev'],'current':copy.deepcopy(row)})
                        elif row is None:answer=(404,{'error':'gone'})
                        else:
                            if method=='DELETE':fixture['data'][app][kind].remove(row)
                            else:row.update(body)
                            c=touch(app,kind,id,deleted=method=='DELETE')
                            answer=(204 if method=='DELETE' else 200,b'' if method=='DELETE' else copy.deepcopy(row),'application/json',[('ETag','"'+str(c['rev'])+'"')])
                        fixture['accepted'][key]=(fact,answer)
                        if fixture['faults'].pop('lost',False):return handler.send(503,{'error':'Invented lost response after commit'})
                        return handler.send(*answer)
                return handler.send(400,{'error':'Unsupported fixture write'})
        return call
    for method in ['POST','PATCH','DELETE']:setattr(mock.H,'do_'+method,mutation(method))
    return fixture
