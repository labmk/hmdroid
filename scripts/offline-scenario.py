"""Cold offline reads and durable writes through the ordinary Android UI. Invented data only."""
import contextlib, datetime, hashlib, json, re, subprocess, threading, time, zoneinfo
from pathlib import Path
from xml.etree import ElementTree as ET


def run(env):
    adb,find,tap,write,scroll,tree,passed=[env[k] for k in ['adb','find','tap','write','scroll_to','tree','passed']]
    launch=env['launch'];out=env['out'];fixture=env['offline_fixture'];package='com.arzumani.hmdroid'
    server=env['server'];fixture['server']=server
    address=server.server_address
    wifi=adb('shell','settings','get','global','wifi_on').strip()==b'1'
    data=adb('shell','settings','get','global','mobile_data').strip()==b'1'
    original_zone=adb('shell','getprop','persist.sys.timezone').decode().strip()
    assert original_zone, 'Device must report its current time zone for restoration'
    def back():adb('shell','input','keyevent','4')
    def hide_keyboard():
        # Without a keyboard Back leaves the app from the sign-in page.
        if b'mInputShown=true' in adb('shell','dumpsys','input_method'):back()
    def wait(predicate, seconds=90):
        deadline=time.monotonic()+seconds
        while time.monotonic()<deadline:
            if predicate():return
            time.sleep(.3)
        raise AssertionError('Offline fixture condition timed out')
    def settled(quiet=4, seconds=90):
        # A running sync may have read its authorization already, and Sync now is off while the page reloads.
        deadline=time.monotonic()+seconds;seen=len(env["requests"]);since=time.monotonic()
        while time.monotonic()-since<quiet:
            if time.monotonic()>deadline:raise AssertionError('Offline sync never settled')
            time.sleep(.3)
            if len(env["requests"])!=seen:seen=len(env["requests"]);since=time.monotonic()
    def home():tap('HMC home');find('Refresh apps')
    def capture(name):
        # Accessibility can publish a new label before its frame has finished drawing.
        time.sleep(.5)
        (out/(name+'.png')).write_bytes(adb('exec-out','screencap','-p'))
    owner=hashlib.sha256((env['origin']+'/\0alice').encode()).hexdigest()
    # HmcClient normalizes the trailing slash; verify files in the account namespace, never inject state.
    root='no_backup/carried/'+owner
    def read(path):return json.loads(adb('shell','run-as',package,'cat',root+'/'+path))
    def complete(app):
        try:return read(app+'/complete.json')
        except (ValueError,Exception):return None
    def operations(app):
        try:return read(app+'/outbox.json')['operations']
        except (ValueError,Exception):return []
    def state(app):
        try:return read(app+'/state.json')
        except (ValueError,subprocess.CalledProcessError):return {}
    def receive_file(key):
        deadline=time.monotonic()+30
        while time.monotonic()<deadline:
            raw=adb('shell','run-as','com.arzumani.hmdroid.probe','cat','cache/viewed.json',check=False)
            if raw:
                viewed=json.loads(raw);body,mime,_=fixture['trip']['files'][key]
                assert viewed=={'mime':mime,'sha256':hashlib.sha256(body).hexdigest(),'bytes':len(body)}
                return
            try:tap('HMdroid file probe',stable=False,timeout=1)
            except AssertionError:pass
        raise AssertionError('Export did not reach the granted-URI receiver: '+key)
    def offline():
        fixture['server'].shutdown();fixture['server'].server_close()
        adb('shell','svc','wifi','disable');adb('shell','svc','data','disable')
    def online():
        if fixture['server'].socket.fileno()<0:
            current=env['FixtureServer'](address,env['Handler']);current.aud=env['origin'];current.direct_host=env['origin'].split('://')[1];current.test_control=False
            fixture['server']=current;threading.Thread(target=current.serve_forever,daemon=True).start()
        adb('reverse','tcp:'+str(address[1]),'tcp:'+str(address[1]))
        adb('shell','svc','wifi','enable');adb('shell','svc','data','enable')
    def cold():adb('shell','am','force-stop',package);launch()
    def sync(app='HMTree'):
        # HMTrip's stands in the account menu, which tap opens.
        home();tap(app);find('Documents' if app=='HMTrip' else 'Timeline');tap('Sync now')
    try:
        adb('logcat','-c')
        adb('shell','cmd','alarm','set-timezone','Europe/Berlin')
        device_zone=adb('shell','getprop','persist.sys.timezone').decode().strip()
        assert device_zone=='Europe/Berlin'
        adb('shell','cmd','uimode','night','no');adb('shell','settings','put','system','font_scale','1.0')
        fixture['faults']['initial']='hmtrip'
        launch();find('Username');write('Username','alice');write('Passphrase','alice-pass');hide_keyboard();tap('Sign in');find('Uploads off')
        wait(lambda:state('hmtrip').get('message','').startswith('Sync interrupted'))
        assert complete('hmtrip') is None
        offline();cold();find('HMTrip',timeout=70)
        tap('HMTrip');find('Retry page');assert not any(n.get('text')=='No trips yet' for n in tree().iter('node')),'A failed read is not an empty app'
        tap('Account menu');find('Offline copy unavailable. Sync when connected.')
        capture('offline-missing-copy');back()
        fixture['faults'].pop('initial');online();home();tap('Refresh apps')
        wait(lambda: complete('hmtrip') is not None and complete('hmtree') is not None)
        passed('unavailable-carried-copy-shows-failure-and-recovers')
        for app in ['hmtrip','hmtree']:
            manifest=complete(app)
            for row in manifest['rows'].values():
                for resource in row['resources']:
                    payload=adb('shell','run-as',package,'cat',root+'/'+app+'/blobs/'+resource['sha256'])
                    assert hashlib.sha256(payload).hexdigest()==resource['sha256']
        reads=env['requests']
        assert all(any(r.get('app')==a and r.get('query',{}).get('after') for r in reads) for a in ['hmtrip','hmtree'])
        passed('unopened-apps-multipage-complete-and-required-resource-hashes')
        offline()
        completed=complete('hmtrip')['completed']
        instant=datetime.datetime.fromisoformat(completed.replace('Z','+00:00'))
        expected_time=instant.astimezone(zoneinfo.ZoneInfo(device_zone)).strftime('%d.%m.%Y %H:%M')
        utc_time=instant.astimezone(datetime.timezone.utc).strftime('%d.%m.%Y %H:%M')
        messages=ET.parse(Path(__file__).resolve().parents[1]/'app/src/main/res/values/strings.xml').getroot()
        expected_label=messages.find("string[@name='carried_completed']").text.replace('%1$s',expected_time)
        assert expected_time!=utc_time, 'Fixture must distinguish the local and UTC wall time'
        def completion_label():
            wait(lambda:any(expected_label in n.get('text','') for n in tree().iter('node')))
            return next(n.get('text') for n in tree().iter('node') if expected_label in n.get('text',''))
        cold();find('HMTrip',timeout=70)
        observed_home='Offline copy '+expected_time;find(observed_home);capture('offline-completion-home')
        tap('HMTrip');find('Invented first trip')
        # Under the shared bars what keeps an app fresh is in the account menu.
        tap('Account menu');observed_native=completion_label();capture('offline-completion-native');back()
        assert observed_native.splitlines()[0]=='Available offline'
        passed('readable-carried-copy-stays-quiet-on-home-and-native-after-disconnect')
        assert complete('hmtrip')['completed']==completed, 'Offline restart rewrote the completion instant'
        (out/'completion-time-evidence.json').write_text(json.dumps({'deviceZone':device_zone,'storedInstant':completed,
            'expectedLocalTime':expected_time,'utcWallTime':utc_time,'expectedLabel':expected_label,
            'observedHome':observed_home,'observedNative':observed_native,'storedAfterRestart':complete('hmtrip')['completed']},indent=2)+'\n')
        passed('completion-status-uses-device-zone-on-home-and-native-after-offline-restart')
        capture('offline-trip-cold')
        first='Invented flight Bluehaven → Amberport';scroll(first);tap(first);scroll('INV-FLIGHT')
        passed('cold-offline-trip-itinerary-booking-and-disclosure')
        # Native typed document fields and originals are read from the complete manifest.
        home();tap('HMTree');find('Tree');find('Map');find('Timeline')
        top = find('Tree').get('bounds')
        tap('Invented family');find('Invented Ada')
        assert find('Tree').get('bounds')==top
        tap('Map');find('Where they lived')
        tap('Timeline');find('1980')
        tap('Tree');find('Invented Ada')
        assert find('Tree').get('bounds')==top
        capture('offline-selected-tree-tabs')
        # However far it is dragged, a person stays in sight.
        names={p['name'] for p in fixture['data']['hmtree']['person']}
        def people():return [n for n in tree().iter('node') if n.get('content-desc','') in names and n.get('visible')=='true']
        for start,end in [((540,1800),(540,700)),((540,700),(540,1800)),((900,1200),(150,1200)),((150,1200),(900,1200))]:
            for _ in range(24 if start==(540,1800) else 8):adb('shell','input','swipe',*map(str,start+end),'120')
            time.sleep(.5);assert people(),(start,end)
            if start==(540,1800):capture('tree-dragged-up')
        home();tap('HMTree');find('Invented Ada')
        passed('a-dragged-tree-keeps-a-person-in-sight')
        tap('Search');env['type_text']('Ben');time.sleep(2);back();scroll('Invented Ben');tap('Invented Ben');scroll('Never visited before disconnect')
        scroll('Invented Ada')
        assert not any(n.get('text')=='hm://hmtree/person/1' for n in tree().iter('node'))
        tap('Invented Ada');find('Invented Ada');scroll('Invented Ben');capture('offline-tree-reference')
        home();tap('HMTree');tap('Tools');tap('Families');scroll('Ada and Ben');tap('Ada and Ben');scroll('2005')
        passed('cold-unvisited-tree-detail-reference-and-family')
        home();tap('HMTrip');find('Invented first trip');tap('Search');env['type_text']('kiwi');find('Invented boarding pass.pdf')
        tap('Invented boarding pass.pdf');scroll('Preview',attribute='content-desc');scroll('Additional preview',attribute='content-desc');capture('offline-document-previews')
        passed('offline-full-document-text-search')
        home();tap('HMTrip');tap('Documents');find('PDF kit')
        for label,key in [('PDF kit','kit'),('Calendar file','calendar'),('Boarding passes','pass'),('Original files','kit')]:
            adb('shell','run-as','com.arzumani.hmdroid.probe','rm','-f','cache/viewed.json');tap(label)
            if key=='pass':find('Invented passenger 1');find('1 of 3');find('Boarding pass barcode',attribute='content-desc');scroll('Open original pass');tap('Open original pass')
            receive_file(key)
            if key=='pass':tap('Back')
            find('Invented first trip')
        home();tap('HMTrip');tap('Map');find('The whole trip');capture('offline-bundled-map')
        passed('offline-original-export-pass-and-bundled-map')
        home();tap('HMTree');find('Invented Ada',timeout=70);scroll('Invented Ada');tap('Invented Ada');tap('Person actions');tap('Edit')
        scroll('Note input');write('Note input','Offline durable note');back();scroll('Save');tap('Save');find('Pending on this device')
        wait(lambda: any(o['state']=='queued' for o in operations('hmtree')))
        cold();find('HMTree',timeout=70);tap('HMTree');find('Invented Ada');scroll('Invented Ada');tap('Invented Ada');scroll('Offline durable note')
        passed('offline-edit-and-pending-projection-survive-restart')
        online();sync();wait(lambda: operations('hmtree') and all(o['state']=='sent' for o in operations('hmtree')))
        writes=fixture['writes'];assert len(writes)==1 and writes[0]['key'] and writes[0]['match']=='"1"'
        assert fixture['data']['hmtree']['person'][0]['note']=='Offline durable note'
        passed('reconnect-sends-one-idempotent-conditional-write')
        offline();home();tap('HMTree');find('Invented Ada',timeout=70);scroll('Invented Ada');tap('Invented Ada');tap('Person actions');tap('Edit')
        scroll('Note input');write('Note input','Lost answer note');back();scroll('Save');tap('Save');find('Pending on this device')
        before_lost=fixture['rev']['hmtree'];before_writes=len(fixture['writes']);fixture['faults']['lost']=True
        online();wait(lambda:len(fixture['writes'])>before_writes)
        cold();find('HMTree',timeout=70);tap('HMTree');find('Timeline');tap('Sync now')
        wait(lambda:all(o['state']=='sent' for o in operations('hmtree')))
        replay=fixture['writes'][before_writes:]
        assert len(replay)==2 and all(replay[0][key]==replay[1][key] for key in ['key','path','method','sha256','match'])
        assert fixture['rev']['hmtree']==before_lost+1
        passed('lost-answer-restart-replays-frozen-request-with-one-server-change')
        def edit(note):
            home();tap('HMTree');find('Invented Ada',timeout=70);scroll('Invented Ada');tap('Invented Ada');tap('Person actions');tap('Edit')
            scroll('Note input');write('Note input',note);back();scroll('Save');tap('Save')
        # Another author changes the same field meanwhile: the latest change to arrive wins, without a question.
        offline();edit('My later note');find('Pending on this device')
        fixture['data']['hmtree']['person'][0]['note']='Independent remote note';remote=fixture['touch']('hmtree','person','1')['rev']
        mark=len(fixture['writes'])
        online();sync();wait(lambda:all(o['state']=='sent' for o in operations('hmtree')))
        resent=fixture['writes'][mark:]
        assert len(resent)==2 and resent[0]['key']!=resent[1]['key'] and resent[1]['match']=='"'+str(remote)+'"',resent
        assert fixture['data']['hmtree']['person'][0]['note']=='My later note'
        passed('latest-change-wins-over-a-changed-revision-without-asking')
        # Online the change goes straight to its app while another app's sync hangs.
        wait(lambda:state('hmtrip').get('message','').startswith('Complete') and state('hmtree').get('message','').startswith('Complete'))
        fixture['release']=threading.Event();fixture['faults']['hold']='hmtrip'
        home();tap('Refresh apps');wait(lambda:fixture['faults'].get('held'))
        # The sync still waits for HMTrip: opening another app does not wait with it.
        opened=time.monotonic();tap('HMTree',stable=False);find('Timeline',timeout=3);opened=time.monotonic()-opened
        assert not fixture['release'].is_set() and opened<8,opened
        passed('an-app-opens-beside-a-hanging-one')
        mark=len(fixture['writes'])
        edit('Sent while another app hangs')
        wait(lambda:len(fixture['writes'])==mark+1,10);scroll('Sent while another app hangs')
        assert not fixture['release'].is_set() and all(n.get('text')!='Pending on this device' for n in tree().iter('node'))
        assert operations('hmtree')[-1]['state']=='sent'
        capture('direct-send-light')
        fixture['faults'].pop('hold');fixture['faults'].pop('held');fixture['release'].set()
        passed('online-edit-is-sent-at-once-beside-a-hanging-app')
        # A refused change stays in its form and nowhere else.
        fixture['faults']['refuse']=True
        edit('Refused note');find('The server refused this change. It was not saved.');capture('refused-change-light')
        assert find('Note input').get('text')=='Refused note'
        assert all(o['state'] in ['sent','discarded'] for o in operations('hmtree'))
        fixture['faults'].pop('refuse');scroll('Save');tap('Save');scroll('Refused note')
        wait(lambda:fixture['data']['hmtree']['person'][0]['note']=='Refused note')
        passed('refused-change-stays-in-the-form-and-can-be-saved-again')
        # Every resend meets a newer revision. After three the draft waits for the person.
        fixture['faults']['equivalentConflict']=4;mark=len(fixture['writes'])
        edit('Never accepted')
        wait(lambda:any(o['state']=='failed' for o in operations('hmtree')))
        assert len(fixture['writes'])==mark+4
        for _ in range(5):
            tap('Pending changes (1)')
            try:find('Edit: failed',timeout=3);break
            except AssertionError:pass
        else:raise AssertionError('Failed change panel did not open')
        scroll('Never accepted');capture('failed-change-light')
        scroll('Discard draft');tap('Discard draft');wait(lambda:all(o['state'] in ['sent','discarded'] for o in operations('hmtree')))
        fixture['data']['hmtree']['person']=[p for p in fixture['data']['hmtree']['person'] if p['id']!='2'];fixture['touch']('hmtree','person','2',True)
        sync();wait(lambda:'hm://hmtree/person/2' not in complete('hmtree')['rows'])
        passed('exhausted-resends-keep-the-draft-and-tombstone-removes-item')
        previous=complete('hmtrip')['generation'];fixture['scope']['hmtrip']='changed';fixture['faults']['interrupt']='hmtrip'
        sync('HMTrip');wait(lambda:state('hmtrip').get('message','').startswith('Sync interrupted'))
        assert complete('hmtrip')['generation']==previous
        sync('HMTrip');wait(lambda:complete('hmtrip')['scope']=='changed')
        before_stale=complete('hmtrip');fixture['faults']['stale']=True;sync('HMTrip');wait(lambda:complete('hmtrip')['completed']!=before_stale['completed']);assert complete('hmtrip')['rows']==before_stale['rows'] and complete('hmtrip')['generation']==before_stale['generation']
        passed('scope-and-stale-cursor-snapshot-recovery-keeps-previous')
        home();tap('HMTree');find('Invented Ada',timeout=70);scroll('Invented Ada');tap('Invented Ada')
        fixture['data']['hmtree']['person'][0]['note']='Remote update in the open detail';fixture['touch']('hmtree','person','1')
        tap('Sync now');scroll('Remote update in the open detail');capture('offline-open-detail-publication')
        offline();cold();find('HMTree',timeout=70);tap('HMTree');find('Invented Ada');scroll('Invented Ada');tap('Invented Ada');scroll('Remote update in the open detail')
        online()
        passed('same-identity-publication-refreshes-open-detail-and-cold-copy')
        # Required-resource corruption keeps the previous complete generation, then resumes its finished journal.
        old_generation=complete('hmtrip')['generation']
        payload,mime=fixture['resources']['fixtures/document.svg']
        fixture['resources']['fixtures/document.svg']=(payload.replace(b'#8caea2',b'#354c89'),mime)
        for document in fixture['data']['hmtrip']['document']:
            if document.get('page')=='fixtures/document.svg':fixture['touch']('hmtrip','document',document['id'])
        fixture['faults']['corrupt']=True
        sync('HMTrip');wait(lambda:state('hmtrip').get('message','').startswith('Sync interrupted'))
        assert complete('hmtrip')['generation']==old_generation
        fixture['faults'].pop('corrupt');sync('HMTrip');wait(lambda:complete('hmtrip')['generation']!=old_generation)
        passed('corrupt-required-resource-retains-previous-and-resumes')
        # App A remains locked through successful app B work; complete authorization is needed to uncover it.
        settled()
        tree_completed=complete('hmtree')['completed'];fixture['faults']['metadata']='hmtrip'
        fixture['data']['hmtrip']['trip'][0]['name']='Authorized replacement after refusal';fixture['touch']('hmtrip','trip','t1')
        fixture['scope']['hmtrip']='reauthorized-scope'
        tap('Sync now');wait(lambda:state('hmtrip').get('locked') and complete('hmtree')['completed']!=tree_completed)
        find('Sign in or restore access to sync')
        assert all(n.get('text')!='Invented first trip' for n in tree().iter('node'))
        capture('offline-app-refusal')
        fixture['faults'].pop('metadata');tap('Sync now');wait(lambda:not state('hmtrip').get('locked'))
        find('Authorized replacement after refusal')
        passed('metadata-refusal-locks-rendered-content-until-complete-snapshot')
        # Private copies die with the session, and leftovers of an older version with the next start.
        def private():return adb('shell','run-as',package,'find','cache/private','cache/downloads','cache/trip-staging','-type','f',check=False).decode().split()
        home();tap('HMTrip');tap('Documents');find('PDF kit');adb('shell','run-as','com.arzumani.hmdroid.probe','rm','-f','cache/viewed.json');tap('PDF kit');receive_file('kit')
        assert len(private())==1,private()
        adb('shell','run-as',package,'mkdir','-p','cache/downloads');adb('shell','run-as',package,'cp',private()[0],'cache/downloads/left-over.pdf')
        cold();find('HMTrip',timeout=70);wait(lambda:not private(),10)
        tap('HMTrip');tap('Documents');find('PDF kit');adb('shell','run-as','com.arzumani.hmdroid.probe','rm','-f','cache/viewed.json');tap('PDF kit');receive_file('kit')
        assert len(private())==1,private()
        home();tap('Sign out');find('Username');assert not private(),private()
        passed('private-copies-end-with-the-session-and-at-restart')
        log=adb('logcat','-d','-s','hmc-main-io:E').decode()
        assert 'hmc-main-io' not in log.replace('beginning of','') ,log[-2000:]
        parses=adb('logcat','-d','-s','hmc-parse:D').decode().count('complete.json')
        (out/'read-evidence.json').write_text(json.dumps({'manifestParses':parses,'mainThreadReads':0,
            'frames':adb('shell','dumpsys','gfxinfo',package).decode()[:1800]},indent=2)+'\n')
        passed('no-carried-file-is-read-or-parsed-on-the-ui-thread')
        assert not adb('shell','run-as',package,'ls',root,check=False).strip()
        write('Username','bob');write('Passphrase','bob-pass');hide_keyboard();tap('Sign in');find('Uploads off')
        assert all(n.get('text') not in ['HMTrip','HMTree','Invented Ada'] for n in tree().iter('node'))
        passed('signout-wipes-copy-and-second-account-cannot-see-it')
    finally:
        try:
            if 'release' in fixture:fixture['release'].set()
            online()
            adb('shell','svc','wifi','enable' if wifi else 'disable');adb('shell','svc','data','enable' if data else 'disable')
        finally:
            adb('shell','cmd','alarm','set-timezone',original_zone)
    return fixture['server']
