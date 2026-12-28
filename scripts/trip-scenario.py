"""Native HMTrip acceptance through the shared Android UiAutomation driver."""
import hashlib, json, pathlib, time, re


def run(env):
    adb,find,tap,write,scroll,tree,passed=[env[k] for k in ['adb','find','tap','write','scroll_to','tree','passed']]
    launch=env['launch'];out=env['out'];requests=env['requests'];fixture=env['trip_fixture'];package=env['PACKAGE'] if 'PACKAGE' in env else 'com.arzumani.hmdroid'
    def back():adb('shell','input','keyevent','4')
    def top():
        for _ in range(12):
            def size(n):l,t,r,b=map(int,re.findall(r'-?\d+',n.get('bounds')));return (r-l)*(b-t)
            node=max((n for n in tree().iter('node') if n.get('scrollable')=='true' and n.get('visible')=='true'),key=size,default=None)
            if node is None or node.get('backward')=='false':return
            left,upper,right,lower=map(int,re.findall(r'-?\d+',node.get('bounds')))
            x=(left+right)//2
            adb('shell','input','swipe',str(x),str(upper+(lower-upper)//4),str(x),str(upper+(lower-upper)*9//10),'160')
        raise AssertionError('Trip did not return to its header')
    def capture(name):
        (out/(name+'.png')).write_bytes(adb('exec-out','screencap','-p'))
        root=tree();(out/(name+'.xml')).write_bytes(__import__('xml.etree.ElementTree',fromlist=['tostring']).tostring(root))
        assert not any((n.get(k) or '').startswith('hm://') for n in root.iter('node') for k in ['text','content-desc']),'An address is shown instead of a name'
    def wait(predicate, seconds=30):
        deadline=time.monotonic()+seconds
        while time.monotonic()<deadline:
            if predicate():return
            time.sleep(.2)
        raise AssertionError('Invented trip condition timed out')
    def writes():return fixture['writes']
    def note_form(text):
        scroll('Add a note');tap('Add a note');write('Note input',text);back()
    if env['args'].trip_only in [None,'import']:
        # Exercise migration of the pre-destination ledger before the app process starts.
        import sqlite3
        legacy=out/'legacy-queue.db'
        with sqlite3.connect(legacy) as db:
            db.execute('CREATE TABLE queue(id TEXT PRIMARY KEY, owner TEXT NOT NULL, source TEXT NOT NULL, name TEXT NOT NULL, mime TEXT NOT NULL, sha TEXT NOT NULL, bytes INTEGER NOT NULL, state TEXT NOT NULL, progress INTEGER NOT NULL DEFAULT 0)')
            owner=hashlib.sha256((env['origin']+'\0alice').encode()).hexdigest()
            db.execute('INSERT INTO queue VALUES(?,?,?,?,?,?,?,?,?)',('legacy',owner,'android-share:legacy','Legacy-file.txt','text/plain','0'*64,0,'known',0))
        adb('shell','am','force-stop',package)
        adb('shell','run-as',package,'mkdir','-p','no_backup/uploads')
        adb('shell','run-as',package,'tee','no_backup/uploads/queue.db',input=legacy.read_bytes())
    adb('shell','cmd','uimode','night','no');adb('shell','settings','put','system','font_scale','1.0')
    launch();find('Username');write('Username','alice');write('Passphrase','alice-pass');back();tap('Sign in');find('Uploads off')
    def labels():return [n.get(k,'') for n in tree().iter('node') for k in ['text','content-desc'] if n.get('visible')=='true']
    def section(name):tap(name);time.sleep(.5)
    def tool(name):
        if 'Tools' not in labels():top() # The bars step aside while the page scrolls down.
        tap('Tools');tap(name)
    def option(name):tap('View options');tap(name);time.sleep(.4)
    def place(name):return next(n.get('bounds') for n in tree().iter('node') if n.get('content-desc')==name and n.get('visible')=='true')
    tap('HMTrip');find('Invented first trip');find('Invented other trip');find('1 to check')
    bars={name:place(name) for name in ['HMC home','View options','Timeline','Map','Documents','Search']};capture('trip-light')
    section('Map');find('The whole trip');assert {name:place(name) for name in bars}==bars;capture('trip-map-light')
    section('Documents');find('PDF kit');find('Calendar file');find('Boarding passes');find('Original files');find('Add a document');assert {name:place(name) for name in bars}==bars;capture('trip-documents-light')
    section('Timeline');tap('Tools');find('Open on the web');found=labels();assert {'Add a document','Tell the AI','Start a trip','Rename','Archive trip','Add by hand','Open on the web'}<=set(found) and found.count('Add a document')==1,found;capture('trip-tools-light');back()
    passed('trip-sections-tools-and-options-on-their-places')

    first='Invented flight Bluehaven → Amberport'
    only=env['args'].trip_only
    def choose_fixture_document():
        visible=lambda node:node.get('visible')=='true'
        tap('Show roots',predicate=visible)
        capture('document-picker-roots')
        # The Recent page exposes the same provider label behind the open drawer.
        # Android marks both visible; select only the drawer's actual root list.
        deadline=time.monotonic()+10
        previous=None;stable_since=time.monotonic()
        while time.monotonic()<deadline:
            candidates=[child for container in tree().iter('node') if container.get('class')=='android.widget.ListView'
                for child in container.iter('node') if child.get('text')=='HMdroid fixture documents' and visible(child)]
            if candidates:
                bounds=candidates[0].get('bounds')
                if bounds!=previous:previous=bounds;stable_since=time.monotonic()
                if time.monotonic()-stable_since>=.5:
                    left,upper,right,lower=map(int,re.findall(r'-?\d+',bounds))
                    adb('shell','input','tap',str((left+right)//2),str((upper+lower)//2))
                    break
            time.sleep(.1)
        else:raise AssertionError('Fixture document root is absent or moving in the open drawer')
        find('Invented-booking.pdf',predicate=visible)
        tap('Invented-booking.pdf',predicate=visible)
    def receive_file(key):
        # Android may either show a chooser or directly open its sole matching app.
        deadline=time.monotonic()+30
        while time.monotonic()<deadline:
            raw=adb('shell','run-as','com.arzumani.hmdroid.probe','cat','cache/viewed.json',check=False)
            if raw:
                try:viewed=json.loads(raw)
                except ValueError:continue
                body,mime,_=fixture['files'][key]
                assert viewed=={'mime':mime,'sha256':hashlib.sha256(body).hexdigest(),'bytes':len(body)}
                return viewed
            try:
                node=find('HMdroid file probe',timeout=1)
                left,upper,right,lower=map(int,re.findall(r'-?\d+',node.get('bounds')))
                adb('shell','input','tap',str((left+right)//2),str((upper+lower)//2))
            except AssertionError:pass
        raise AssertionError('Original file did not reach the granted-URI receiver: '+key)
    if only in [None, 'tools']:
        section('Documents')
        for label,key in [('PDF kit','kit'),('Calendar file','calendar'),('Boarding passes','pass'),('Original files','kit')]:
            adb('shell','run-as','com.arzumani.hmdroid.probe','rm','-f','cache/viewed.json')
            tap(label)
            if key=='pass':
                find('1 of 3');find('Invented passenger 1');find('Boarding pass barcode',attribute='content-desc')
                size=adb('shell','wm','size').decode().splitlines()[-1].split(':')[-1].strip()
                width,height=map(int,size.split('x'))
                adb('shell','input','swipe',str(width*8//10),str(height//2),str(width*2//10),str(height//2),'300')
                find('2 of 3');find('Invented passenger 2')
                capture('boarding-pass-second-page')
                scroll('Open original pass');tap('Open original pass')
                key='pass2'
            wait(lambda:any(r.get('kind')=='tripFile' and r['key']==key for r in requests));viewed=receive_file(key)
            find('Invented passenger 2' if key=='pass2' else 'PDF kit')
            listing=adb('shell','run-as',package,'find','cache/private','-type','f').decode().split()
            name=fixture['files'][key][2];filename=next(n for n in listing if n.endswith(name))
            body=adb('shell','run-as',package,'cat',filename)
            assert body==fixture['files'][key][0]
            if key=='kit':assert body.startswith(b'%PDF-') and b'/Count 2' in body
            if key=='calendar':assert body.startswith(b'BEGIN:VCALENDAR') and b'BEGIN:VEVENT' in body
            assert viewed['mime']==fixture['files'][key][1] and viewed['sha256']==hashlib.sha256(body).hexdigest()
            if key=='pass2':
                find('2 of 3')
                tap('Previous');find('1 of 3')
                tap('Next');find('2 of 3')
                reads = [r for r in requests if r.get('kind')=='tripRead' and r['path'].startswith('/demo/fixtures/barcode')]
                assert all(sum(r['path']==f'/demo/fixtures/barcode{n}' for r in reads)==1 for n in [1,2])
                tap('Back');find('PDF kit')
        section('Timeline');passed('trip-original-pdf-calendar-and-pass-bytes')

        scroll(first);tap(first);find('INV-FLIGHT');capture('trip-expanded-light')
        scroll('Booking details');tap('Booking details');scroll('INV204');tap('Back');find('Booking details');top();scroll('INV-FLIGHT')
        tap('Search');env['type_text']('kiwi');find('Invented boarding pass.pdf');assert not any('Other-trip kiwi.pdf' in n.get('text','') for n in tree().iter('node'));capture('trip-search-light')
        search_reads=[r for r in requests if r.get('kind')=='tripRead' and r.get('query',{}).get('q')=='kiwi']
        assert {'/demo/api/hm/records','/demo/api/hm/documents','/demo/api/hm/notes'} <= {r['path'] for r in search_reads}
        assert all(r['query'].get('trip')=='t1' for r in search_reads)
        assert any(r['query'].get('after')=='1' for r in search_reads);back() if any(n.get('class')=='android.widget.EditText' and n.get('focused')=='true' for n in tree().iter('node')) else None
        find('Invented boarding pass.pdf');tap('Invented boarding pass.pdf');scroll('Invented-trip-kit.pdf');tap('Back');find('Invented boarding pass.pdf');tap('Close search')
        scroll('INV-FLIGHT');passed('trip-search-as-typed-and-back-keeps-the-words-and-the-open-card');top();scroll(first);tap(first)

    if only in [None, 'gaps']:
        top();tap('1 to check');find('Check the invented onward transfer');assert 'Invented reminder put aside' not in labels();capture('trip-warning-light');count=len(writes())
        tap('Ignore');wait(lambda:len(writes())>count);assert writes()[-1]['path']=='/demo/api/hm/gaps/g1' and writes()[-1]['body']=={'ignored':True},writes()[-1]
        wait(lambda:'Check the invented onward transfer' not in labels());option('Ignored warnings');scroll('Check the invented onward transfer');tap('Unignore');wait(lambda:len(writes())==count+2);option('Ignored warnings');top();find('1 to check')
        passed('a-warning-stands-by-its-booking-is-ignored-and-comes-back')
        option('Stays');find('Lantern House');assert first not in labels() and '1 to check' not in labels();option('All bookings');find(first)
        section('Map');pins=[x for x in labels() if re.match(r'\d+\. ',x)];assert len(pins)==2 and pins[0].startswith('1. '),pins
        tap(pins[1]);find('Back');tap('Back');find('The whole trip');tap('View options');tap('Day: All days');tap(next(x for x in labels() if x.endswith('May 2027')));time.sleep(.6)
        assert len([x for x in labels() if re.match(r'\d+\. ',x)])<=2
        section('Documents');option('By name');find('Files');names=[x for x in labels() if x.endswith('.pdf') and x!='Invented-trip-kit.pdf'];assert names==sorted(names,key=str.lower) and len(names)>=2,names;option('By day');section('Timeline')
        passed('the-options-choose-bookings-days-and-the-order-of-files')

    if only in [None, 'notes']:
        section('Documents')
        count=len(writes());note_form('Cancelled invented note');tap('Cancel');scroll('Add a note');assert len(writes())==count
        passed('trip-note-cancel-writes-nothing')
        fixture['faults']['afterNote']=True
        note_form('Invented new note');scroll('Save');tap('Save');find('Retry page');tap('Retry page');scroll('Invented new note')
        tap('Invented new note');scroll('Edit');tap('Edit');write('Note input','Edited invented note');back();scroll('Save');tap('Save');find('Edited invented note')
        scroll('Delete');tap('Delete');find('Cancel');tap('Delete',predicate=lambda n:n.get('class')=='android.widget.Button');scroll('Add a note')
        note_writes=[w for w in writes() if w['path'].endswith('/notes') or '/notes/' in w['path']]
        assert [(w['method'],w['path'],w['body']) for w in note_writes]==[
            ('POST','/demo/api/hm/trips/t1/notes',{'body':'Invented new note'}),
            ('PATCH','/demo/api/hm/notes/n2',{'body':'Edited invented note'}),('DELETE','/demo/api/hm/notes/n2',{})]
        section('Timeline');passed('trip-notes-create-edit-delete-exactly-once')

    if only in [None, 'booking']:
        top();scroll(first);tap(first);scroll('Booking details');tap('Booking details');scroll('INV204')
        shown=[n.get('text') for n in tree().iter('node')];assert not {'Edit','09:00 – 11:00'}&set(shown),shown
        capture('booking-fields-light');count=len(writes())
        for kind,row in [('trip',fixture['data']['trip'][0]),('document',fixture['data']['document'][0])]:
            scroll(row.get('title') or row.get('name'))
        capture('booking-links-light');scroll('INV204')
        tap('INV204');find('Number input');assert not any(n.get('text')=='Operator' for n in tree().iter('node'));write('Number input','INV305');back();scroll('Save');tap('Save');scroll('INV305')
        scroll('Not filled in');scroll('Place');tap('Place');write('Place input','Invented hall');back();scroll('Save');tap('Save');scroll('Invented hall')
        scroll('Add a note');tap('Add a note');write('Note input','Invented booking note');back();scroll('Save');tap('Save');wait(lambda:len(writes())==count+3)
        assert [(w['method'],w['path'],w['body']) for w in writes()[count:]]==[('PATCH','/demo/api/hm/records/r1',{'number':'INV305'}),
            ('PATCH','/demo/api/hm/records/r1',{'place':'Invented hall'}),('POST','/demo/api/hm/records/r1/notes',{'body':'Invented booking note'})],writes()[count:]
        tap('Back');find('Booking details');passed('a-tapped-booking-field-is-edited-alone');top();scroll(first);tap(first)

    if only in [None, 'rest']:
        tool('Add by hand');tap('Add a wish');write('Place input','Cancelled garden');back();tap('Cancel');assert not any('/records/wish' in w['path'] for w in writes())
        tool('Add by hand');tap('Add a wish');write('Place input','Invented garden');back();scroll('Save');tap('Save');scroll('Invented manual wish')
        assert len([w for w in writes() if '/records/wish' in w['path']])==1
        passed('trip-manual-booking-and-cancel')

    if only in [None, 'ai']:
        tool('Tell the AI');write('What and when input','Invented museum tomorrow');back();scroll('Save');tap('Save');section('Documents');scroll('Invented museum tomorrow')
        assert [w['body'] for w in writes() if w['path'].endswith('/ai')]==[{'text':'Invented museum tomorrow'}]
        path=out/'Invented-booking.pdf';path.write_bytes(fixture['files']['kit'][0]);remote='/sdcard/Download/Invented-booking.pdf'
        adb('shell','content','write','--uri','content://com.arzumani.hmdroid.probe.fixtures/Invented-booking.pdf',input=path.read_bytes())
        section('Timeline');tool('Tell the AI');write('What and when input','Invented attached booking');back();tap('Choose files ')
        choose_fixture_document()
        scroll('Save');tap('Save')
        # The typed words are on the open form too, so only the request says it was sent.
        wait(lambda:len([w for w in writes() if w['path'].endswith('/ai')])==2);section('Documents');scroll('Invented attached booking');section('Timeline')
        stage=fixture['stages'][-1]
        assert stage['sha256']==hashlib.sha256(path.read_bytes()).hexdigest() and stage['bytes']==path.stat().st_size and stage['mime']=='application/pdf'
        ai=[w for w in writes() if w['path'].endswith('/ai')]
        assert ai[-1]['body']=={'text':'Invented attached booking','file':stage['id']}
        passed('trip-ai-submits-declared-action')

    if only in [None, 'rest']:
        tool('Archive trip');find('Invented first trip, archived');capture('trip-archived');tool('Unarchive trip');wait(lambda:'Invented first trip, archived' not in labels())
        assert [w['body'] for w in writes() if w['method']=='PATCH' and w['path'].endswith('/trips/t1')]==[{'archived':True},{'archived':False}]
        passed('trip-archive-toggle-submits-only-archived')
        time.sleep(1);tap('Invented other trip');wait(lambda:first not in labels());section('Documents');find('Add a document')
        assert not {'Boarding passes','Wallet passes','PDF kit'}&set(labels());capture('trip-missing-capabilities');section('Timeline');tap('Invented first trip');find(first)
        passed('trip-tabs-switch-and-hide-what-is-missing')

    if only in [None, 'import']:
        # A real DocumentsUI selection imports an invented file through the existing review ledger.
        path=out/'Invented-booking.pdf';path.write_bytes(fixture['files']['kit'][0]);remote='/sdcard/Download/Invented-booking.pdf'
        adb('shell','content','write','--uri','content://com.arzumani.hmdroid.probe.fixtures/Invented-booking.pdf',input=path.read_bytes())
        section('Documents');tap('Add a document');time.sleep(1);back();find('PDF kit');assert not fixture['imports']
        tap('Add a document');choose_fixture_document()
        find('Send reviewed files');assert not fixture['imports']
        import sqlite3
        migrated=out/'migrated-queue.db'
        migrated.write_bytes(adb('shell','run-as',package,'cat','no_backup/uploads/queue.db'))
        with sqlite3.connect(migrated) as db:
            assert db.execute("SELECT targets,destination FROM queue WHERE id='legacy'").fetchone()==(None,None)
            targets,destination=db.execute("SELECT targets,destination FROM queue WHERE state='review'").fetchone()
            assert json.loads(targets)==[{'app':'hmtrip','hint':'booking','into':'hm://hmtrip/trip/t1'}] and destination=='Invented first trip'
        # Process restart preserves both the original and the chosen trip target for review.
        adb('shell','am','force-stop',package);launch();find('Uploads off');tap('Uploads off');find('Send reviewed files');tap('Send reviewed files')
        scroll('Sent to HMC');wait(lambda:len(fixture['imports'])==1)
        assert fixture['imports'][0]=={'targets':[{'app':'hmtrip','hint':'booking','into':'hm://hmtrip/trip/t1'}], 'sha256':hashlib.sha256(path.read_bytes()).hexdigest(),'bytes':path.stat().st_size}
        tap('Home');find('HMTrip');tap('HMTrip');find('Invented first trip')
        passed('trip-import-reviewed-once-with-durable-into-and-original-bytes')

    if only in [None, 'rest']:
        # Review both themes and the platform's largest text on the same invented journey.
        for name,night,scale in [('trip-dark','yes','1.0'),('trip-light-largest-text','no','2.0'),('trip-dark-largest-text','yes','2.0')]:
            adb('shell','cmd','uimode','night',night);adb('shell','settings','put','system','font_scale',scale);time.sleep(1)
            find('Invented first trip');capture(name);scroll(first);tap(first);scroll('INV-FLIGHT');capture(name+'-expanded');top();scroll(first);tap(first);top()
        passed('trip-light-dark-largest-text-and-expanded-cards')
        adb('shell','settings','put','system','font_scale','1.0');time.sleep(.6)
        tool('Start a trip');write('Name input','Invented created trip');back();scroll('Save');tap('Save');find('Invented created trip');find('Nothing planned');capture('trip-new')
        assert len([w for w in writes() if w['path']=='/demo/api/hm/trips' and w['method']=='POST'])==1
        assert not any(r.get('cookie') for r in requests if r.get('kind')=='tripRead')
        passed('trip-start-and-authenticated-native-reads')
        fixture['underway']();tap('Reload') # It opens the account menu itself.
        # The strip keeps the open trip in view; the trip of today stands first, so slide back to it.
        for _ in range(6):
            chip=next((n for n in tree().iter('node') if 'Invented trip today' in [n.get('text'),n.get('content-desc')] and n.get('visible')=='true'),None)
            if chip is not None and int(re.findall(r'-?\d+',chip.get('bounds'))[0])>=0:break
            strip=max((list(map(int,re.findall(r'-?\d+',n.get('bounds')))) for n in tree().iter('node') if n.get('text')=='Invented created trip' and n.get('visible')=='true'),key=lambda b:b[1]);y=str((strip[1]+strip[3])//2)
            adb('shell','input','swipe','200',y,'900',y,'300');time.sleep(.8)
        tap('Invented trip today',predicate=lambda n:n.get('visible')=='true');wait(lambda:'INV-HOME' in labels());find('Nothing planned');now=labels()
        assert 'Today' not in now and 'Invented sight 1' not in now and 'INV-HOME' in now,now;capture('trip-under-way')
        tap('Boarding pass');find('Invented passenger 1');tap('Back');find('Nothing planned')
        scroll('Invented sight 11');find('Today');capture('trip-under-way-later');tap('Today');find('Nothing planned');wait(lambda:'Today' not in labels())
        passed('a-trip-under-way-opens-at-today-with-the-next-pass-at-hand')
