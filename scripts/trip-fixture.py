"""Published HMTrip declarations and the iOS invented journey, served only on loopback."""
import datetime, copy, hashlib, json, io, email.parser, email.policy, time
from urllib.parse import urlsplit, parse_qs


def pdf():
    objects = [b'<< /Type /Catalog /Pages 2 0 R >>', b'<< /Type /Pages /Kids [3 0 R 5 0 R] /Count 2 >>']
    for n in [1, 2]:
        text = f'BT /F1 20 Tf 50 700 Td (Invented trip kit page {n}) Tj ET'.encode()
        objects += [f'<< /Type /Page /Parent 2 0 R /MediaBox [0 0 600 800] /Resources << /Font << /F1 7 0 R >> >> /Contents {n*2+2} 0 R >>'.encode(), b'<< /Length '+str(len(text)).encode()+b' >>\nstream\n'+text+b'\nendstream']
    objects += [b'<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>']
    data=b'%PDF-1.4\n'; offsets=[0]
    for i, obj in enumerate(objects, 1): offsets.append(len(data)); data+=f'{i} 0 obj\n'.encode()+obj+b'\nendobj\n'
    start=len(data); data+=f'xref\n0 {len(offsets)}\n0000000000 65535 f \n'.encode()
    data+=b''.join(f'{offset:010d} 00000 n \n'.encode() for offset in offsets[1:])
    return data+f'trailer\n<< /Size {len(offsets)} /Root 1 0 R >>\nstartxref\n{start}\n%%EOF\n'.encode()


def configure(mock, root, requests):
    fixture=root/'docs/fixtures'
    views=json.loads((fixture/'hmtrip-tools-views.json').read_text())
    views['entities'][0]=json.loads((fixture/'hmtrip-trip-lifecycle.json').read_text())
    views['entities'].append(json.loads((fixture/'hmtrip-pass-cards.json').read_text())['entity'])
    booking=next(e for e in views['entities'] if e['kind']=='record')
    booking['actions']=[{'id':'edit-transport','label':{'en':'Edit'},'method':'PATCH','path':'api/hm/records/{id}','form':[
        {'key':'number','type':'string','label':'Number'},{'key':'provider','type':'string','label':'Operator'},{'key':'place','type':'string','label':'Place'}]},
        {'id':'note','label':{'en':'Add a note'},'method':'POST','path':'api/hm/records/{id}/notes','form':[{'key':'body','type':'string','label':'Note'}]}]
    mock.DEMO_VIEWS.clear(); mock.DEMO_VIEWS.update(views)
    mock.DEMO_CONTRACT.update(app='hmtrip', name='HMTrip', entities=[e['kind'] for e in views['entities']])
    # Keep staging declared while the trip actions in this fixture use live writes.
    mock.DEMO_CONTRACT['sync'] = {'url':'api/hm/sync', 'kinds':['photo'], 'stage':'api/v1/stage'}
    mock.DEMO_CONTRACT['ingest'].update(accepts=['application/pdf','image/*'], hints=['booking'], into=['trip'])
    mock.DEMO_PATHS={e['list']['path']:e for e in views['entities']}
    data=json.loads((fixture/'hmtrip-journey.json').read_text())
    files={
        'kit': (pdf(), 'application/pdf', 'Invented-trip-kit.pdf'),
        'calendar': (b'BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//HM//Invented//EN\r\nBEGIN:VEVENT\r\nUID:invented@example.test\r\nDTSTART:20270510T090000Z\r\nSUMMARY:Invented journey\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n','text/calendar','Invented-trip.ics'),
        'pass': (b'PK\x05\x06'+b'\0'*18, 'application/vnd.apple.pkpass', 'Invented-pass.pkpass')}
    files['pass2'] = (b'PK\x05\x06'+b'\0'*16+b'P2', 'application/vnd.apple.pkpass', 'Invented-pass-2.pkpass')
    for n in [1,2,3]:
        bars = "".join(f'<rect x="{x}" width="{1+n%2}" height="54"/>' for x in range(5,90,4))
        files['barcode'+str(n)] = (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 60"><rect width="100" height="60" fill="white"/>{bars}</svg>'.encode(),
                                  'image/svg+xml', f'barcode-{n}.svg')
    def descriptor(key):
        body,mime,name=files[key]
        return {'path':'fixtures/'+key, 'mime':mime,'name':name,'bytes':len(body)}
    t=data['trip'][0]; t.update(pass_cards=[f'hm://hmtrip/pass/p{n}' for n in [1,2,3]],archived=False, notes=['hm://hmtrip/note/n1'],kit=descriptor('kit'),calendar=descriptor('calendar'),passes=[descriptor('pass')],offline=[descriptor('kit')])
    for i,r in enumerate(data['record']):
        r.update(ref='I'+str(i+1),route='Bluehaven → Amberport' if r.get('day')=='2027-05-10' else 'Amberport → Cedarbay')
    data['record'][0].update(number='INV204',provider='Invented Air',travellers='Invented traveller, seat 4A',starts='2027-05-10T09:00:00Z',ends='2027-05-10T11:00:00Z')
    data['record'][3]['where']={'lat':50,'lon':10}; data['record'][5]['where']={'lat':48,'lon':11.5}; data['gap'][0]['records']=['hm://hmtrip/record/r5']
    for document in data['document']:
        document.update(page='fixtures/document.svg',file=descriptor('kit'),trip='hm://hmtrip/trip/t1',_ocr='invented kiwi phrase')
    data['document'].append({'id':'foreign','name':'Other-trip kiwi.pdf','trip':'hm://hmtrip/trip/t2','_ocr':'invented kiwi phrase'})
    data['pass']=[{'id':f'p{n}','title':f'Invented boarding pass {n}','who':f'Invented passenger {n}',
                   'symbol':f'fixtures/barcode{n}','format':'code128','trip':'hm://hmtrip/trip/t1',
                   'original':descriptor('pass2' if n==2 else 'pass')} for n in [1,2,3]]
    data['note']=[{'id':'n1','body':'Original invented note','trip':'hm://hmtrip/trip/t1','added':'2027-05-01T12:00:00Z'}]
    data['photo']=[{'id':'ph1','name':'Invented trip photo','thumb':'fixtures/photo.svg','picture':'fixtures/photo.svg','day':'2027-05-10','trip':'hm://hmtrip/trip/t1'}]
    names={'trips':'trip','records':'record','documents':'document','gaps':'gap','notes':'note','photos':'photo','passes':'pass'}
    writes=[]; imports=[]; stages=[]; faults={}
    original_put=mock.H.do_PUT
    def put(handler):
        if urlsplit(handler.path).path.startswith('/demo/api/v1/stage/'):
            raw=handler.rfile.read(int(handler.headers.get('Content-Length','0')));handler.rfile=io.BytesIO(raw)
            message=email.parser.BytesParser(policy=email.policy.default).parsebytes(('Content-Type: '+handler.headers['Content-Type']+'\r\nMIME-Version: 1.0\r\n\r\n').encode()+raw)
            parts={p.get_param('name',header='content-disposition'):p for p in message.iter_parts()}
            body=parts['file'].get_payload(decode=True)
            stage={'id':handler.path.rsplit('/',1)[1], 'sha256':hashlib.sha256(body).hexdigest(),'bytes':len(body),'mime':parts['file'].get_content_type()}
            stages.append(stage);requests.append({'kind':'tripStage',**stage})
        return original_put(handler)
    mock.H.do_PUT=put
    original_get=mock.H.do_GET
    def get(handler):
        url=urlsplit(handler.path); path=url.path; query={k:v[0] for k,v in parse_qs(url.query).items()}
        if path.startswith('/demo/api/hm/') or path.startswith('/demo/fixtures/'):
            if not handler.identity(): return handler.send(401,{'error':'unauthenticated'})
            requests.append({'kind':'tripRead','path':path,'query':query,'cookie':bool(handler.headers.get('Cookie'))})
            if path.startswith('/demo/fixtures/'):
                key=path.rsplit('/',1)[1]
                if key in ['photo.svg','document.svg']:return handler.send(200,'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100"><rect width="100" height="100" fill="#b0c7d0"/><path d="M0 100l50-70 50 70z" fill="#497e68"/></svg>','image/svg+xml')
                if key in files:
                    body,mime,name=files[key]
                    requests.append({'kind':'tripFile','key':key,'mime':mime,'sha256':hashlib.sha256(body).hexdigest(),'bytes':len(body)})
                    return handler.send(200,body,mime)
            if path=='/demo/api/hm/sync':
                return handler.send(200,{'as_of':1,'scope':'invented-photos','next':None,'changes':[]})
            if path=='/demo/api/hm/trips/t1' and faults.pop('tripRefresh',False):return handler.send(503,{'error':'Invented read failure after committed write'})
            parts=path.removeprefix('/demo/api/hm/').split('/'); kind=names.get(parts[0])
            if kind:
                rows=data.get(kind,[])
                if len(parts)==1:
                    rows=copy.deepcopy(rows)
                    if query.get('trip'): rows=[r for r in rows if r.get('trip')=='hm://hmtrip/trip/'+query['trip']]
                    if query.get('q'):rows=[r for r in rows if query['q'].lower() in json.dumps(r).lower()]
                    start=int(query.get('after','0')); paged=kind in ['note','document']; page=rows[start:start+1] if paged else rows
                    for row in page:row.pop('_ocr',None)
                    return handler.send(200,{'items':page,'next':str(start+1) if paged and start+1<len(rows) else None})
                item=next((r for r in rows if r['id']==parts[1]),None)
                return handler.send(200,{k:v for k,v in item.items() if k!='_ocr'}) if item else handler.send(404,{'error':'gone'})
        return original_get(handler)
    mock.H.do_GET=get
    def mutation(method):
        original=getattr(mock.H,'do_'+method)
        def call(handler):
            path=urlsplit(handler.path).path
            if path=='/_hmc/api/ingest' and method=='POST':
                if not handler.identity():return handler.send(401,{'error':'unauthenticated'})
                raw=handler.rfile.read(int(handler.headers.get('Content-Length','0')))
                message=email.parser.BytesParser(policy=email.policy.default).parsebytes(('Content-Type: '+handler.headers['Content-Type']+'\r\nMIME-Version: 1.0\r\n\r\n').encode()+raw)
                parts={p.get_param('name',header='content-disposition'):p for p in message.iter_parts()}
                body=parts['file'].get_payload(decode=True); targets=json.loads(parts['targets'].get_payload(decode=True))
                item={'targets':targets,'sha256':hashlib.sha256(body).hexdigest(),'bytes':len(body)};imports.append(item);requests.append({'kind':'tripImport',**item})
                if targets!=[{'app':'hmtrip','hint':'booking','into':'hm://hmtrip/trip/t1'}]:return handler.send(400,{'error':'wrong trip target'})
                receipt={'id':1,'parent':None,'at':int(time.time()),'sha256':item['sha256'],'filename':parts['file'].get_filename(),'app':'hmtrip','hint':'booking','uri':'hm://hmtrip/document/imported','label':'Invented imported booking','via':'upload','result':'delivered','detail':''}
                return handler.send(200,{'receipts':[receipt]})
            if not path.startswith('/demo/api/hm/'):return original(handler)
            if not handler.identity():return handler.send(401,{'error':'unauthenticated'})
            raw=handler.rfile.read(int(handler.headers.get('Content-Length','0'))); body=json.loads(raw or b'{}')
            write={'kind':'tripWrite','method':method,'path':path,'body':body}; writes.append(write); requests.append(write)
            if path=='/demo/api/hm/sync':
                return handler.send(200,{'as_of':1,'scope':'invented-photos','next':None,'changes':[]})
            if path=='/demo/api/hm/trips/t1' and faults.pop('tripRefresh',False):return handler.send(503,{'error':'Invented read failure after committed write'})
            parts=path.removeprefix('/demo/api/hm/').split('/'); kind=names.get(parts[0]); iid=parts[1] if len(parts)>1 else None
            item=next((r for r in data.get(kind,[]) if r['id']==iid),None)
            if kind=='trip' and len(parts)==1 and method=='POST':
                trip={'id':'created-trip','name':body.get('name') or 'Invented created trip','itinerary':[],'gaps':[],'archived':False};data['trip'].append(trip);return handler.send(201,trip)
            if item is not None and len(parts)==2 and method=='PATCH':item.update(body);return handler.send(200,item)
            if item is not None and len(parts)==2 and method=='DELETE':
                data[kind].remove(item)
                for trip in data['trip']:
                    for key in ['notes','itinerary']:trip[key]=[uri for uri in trip.get(key,[]) if uri!=f'hm://hmtrip/{kind}/{iid}']
                return handler.send(204)
            if kind=='record' and item is not None and method=='POST' and parts[2:]==['notes']:return handler.send(200,item)
            if kind=='trip' and item is not None and method=='POST':
                if parts[2] in ['notes','ai']:
                    note={'id':'n2' if parts[2]=='notes' else 'ai-note','body':body.get('body') or body.get('text'),'trip':'hm://hmtrip/trip/'+iid,'added':'2027-05-02T12:00:00Z'}
                    data['note'].insert(0,note);item.setdefault('notes',[]).insert(0,'hm://hmtrip/note/'+note['id'])
                    if faults.pop('afterNote',False):faults['tripRefresh']=True
                    return handler.send(200,item)
                if parts[2:] == ['records','wish']:
                    record={'id':'created-booking','title':'Invented manual wish','type':'wish','place':body.get('place'),'day':None,'trip':'hm://hmtrip/trip/'+iid,'documents':[]}
                    data['record'].append(record);item['itinerary'].append('hm://hmtrip/record/created-booking');return handler.send(201,item)
            return handler.send(404,{'error':'Unknown invented action'})
        return call
    for method in ['POST','PATCH','DELETE']:setattr(mock.H,'do_'+method,mutation(method))
    def underway():
        """A trip that is on today: days before it, nothing planned today, a flight with its pass tomorrow."""
        today=datetime.date.today(); day=lambda n:(today+datetime.timedelta(days=n)).isoformat(); trip='hm://hmtrip/trip/t3'
        rows=[{'id':f'u{n}','title':f'Invented sight {n}','day':day(-1 if n<5 else 2),'type':'activity','clock':f'{9+n}:00','documents':[],'trip':trip} for n in range(1,12)]
        rows[4:4]=[{'id':'fly','title':'Invented flight home','day':day(1),'type':'transport','mode':'flight','clock':'09:00','confirmation':'INV-HOME','starts':day(1)+'T09:00:00Z','ends':day(1)+'T11:00:00Z','documents':['hm://hmtrip/document/p1'],'trip':trip}]
        data['record']+=rows; data['document'].append({'id':'p1','name':'Invented home pass.pdf','kind':'pdf','page':'fixtures/document.svg','file':descriptor('kit'),'trip':trip})
        data['trip'].append({'id':'t3','name':'Invented trip today','start':day(-1),'end':day(2),'itinerary':['hm://hmtrip/record/'+r['id'] for r in rows],'gaps':[],'notes':[],'archived':False,'pass_cards':['hm://hmtrip/pass/p1']})
    return {'underway':underway,'data':data,'writes':writes,'imports':imports,'files':files,'stages':stages,'faults':faults}
