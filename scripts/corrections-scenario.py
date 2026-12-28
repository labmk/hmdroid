"""Corrected photographs reach this device's copy and leave it again, byte for byte. Invented pictures only."""
import hashlib, re, sqlite3, struct, subprocess, time, zlib


def run(env):
    adb,find,tap,tree,passed,launch,write,scroll=[env[k] for k in ['adb','find','tap','tree','passed','launch','write','scroll_to']]
    fixture=env['board_fixture'];requests=env['requests'];mock=env['mock'];out=env['out'];package='com.arzumani.hmdroid';provider='content://'+package+'.probe.fixtures'
    def wait(predicate, what, seconds=60):
        deadline=time.monotonic()+seconds
        while time.monotonic()<deadline:
            if predicate():return
            time.sleep(.3)
        raise AssertionError('Not reached: '+what)
    def capture(name):time.sleep(.7);(out/(name+'.png')).write_bytes(adb('exec-out','screencap','-p'))
    def png(number, width=24, height=24):
        def chunk(kind, value):return struct.pack('!I',len(value))+kind+value+struct.pack('!I',zlib.crc32(kind+value))
        return b'\x89PNG\r\n\x1a\n'+chunk(b'IHDR',struct.pack('!IIBBBBB',width,height,8,2,0,0,0))+chunk(b'IDAT',zlib.compress((b'\0'+bytes([number*9,45,205])*width)*height))+chunk(b'IEND',b'')
    def jpeg():
        """Taken sideways, with a description that has to survive the correction."""
        (out/'sideways.png').write_bytes(png(1,48,24));subprocess.run(['sips','-s','format','jpeg',str(out/'sideways.png'),'--out',str(out/'sideways.jpg')],check=True,capture_output=True)
        body=(out/'sideways.jpg').read_bytes();assert body[:2]==b'\xff\xd8'
        text=b'Invented description\0';tiff=b'MM\0*\0\0\0\x08'+struct.pack('>H',2)+struct.pack('>HHII',0x010e,2,len(text),38)+struct.pack('>HHIHH',0x0112,3,1,6,0)+b'\0\0\0\0'+text
        segment=b'Exif\0\0'+tiff;return body[:2]+b'\xff\xe1'+struct.pack('>H',len(segment)+2)+segment+body[2:]
    def put(name, data):adb('shell','content','write','--uri',provider+'/images/'+name,input=data)
    def add(name, data):
        raw=adb('shell','content','call','--uri',provider,'--method','image','--arg',name).decode();put(name,data)
        adb('shell','content','call','--uri',provider,'--method','publish','--arg',name);return re.search(r'content://[a-zA-Z0-9_./]+',raw).group(0)
    def read(name):return adb('shell','content','read','--uri',provider+'/images/'+name)
    def kept():return sorted(x for x in adb('shell','run-as',package,'ls','no_backup/corrections',check=False).decode().split() if x.endswith('.original'))
    def ledger(statement):
        file=out/'corrections-ledger.db';file.write_bytes(adb('shell','run-as',package,'cat','no_backup/uploads/queue.db'))
        with sqlite3.connect(file) as db:return db.execute(statement).fetchall()
    def of(kind):return [r for r in requests if r.get('kind')==kind]
    def sync(label='Sync photos now'):
        before=len(of('deviceReport'));scroll(label);tap(label);wait(lambda:len(of('deviceReport'))>before,label);time.sleep(1)
    def review():
        for _ in range(12):
            nodes=[n for n in tree().iter('node') if (n.get('text') or '').startswith('Photo corrections')]
            if nodes:break
            adb('shell','input','swipe','540','1700','540','1100','300')
        tap(nodes[0].get('text'));find('Proposed ✓')
    def accepts(possible):
        def state():return any(p.get('clickable')=='true' and p.get('enabled')==str(possible).lower() and any(c.get('text')=='Accept correction' for c in p) for p in tree().iter('node'))
        wait(state,'accepting is '+('possible' if possible else 'not possible yet'),25)
    def allow(answer):find(answer,timeout=40);tap(answer)
    names={n:f'invented-{n}.'+('jpg' if n==1 else 'png') for n in range(1,7)}
    data={n:jpeg() if n==1 else png(n) for n in names}
    assert b'Row:' not in adb('shell','content','query','--uri','content://media/external_primary/images/media','--projection','_id'),'Use an empty isolated emulator'
    media={n:add(names[n],data[n]) for n in names}
    for permission in ['READ_MEDIA_IMAGES','READ_MEDIA_VIDEO','READ_MEDIA_VISUAL_USER_SELECTED','ACCESS_MEDIA_LOCATION']:adb('shell','pm','grant',package,'android.permission.'+permission)
    fixture['policy'](sync=True,rows={'new_items':'to_hmfoto','deleted_items':'both'})
    launch();find('Username');write('Username','alice');write('Passphrase','alice-pass');adb('shell','input','keyevent','4');tap('Sign in')
    tap('Uploads off');scroll('Enable media sync');tap('Enable media sync');wait(lambda:len(of('boardUpload'))==6,'six uploads')
    def plant(n, shown=(24,24), **finding):fixture['plant'](names[n],shown,**finding)
    plant(1,(24,48),kind='dust',confidence=.97);plant(2,kind='scratch',confidence=.96);plant(3,kind='glare',confidence=.99)
    plant(4,kind='dust',confidence=.9,review=True);plant(5,kind='smudge',confidence=.98,correctable=False);plant(6,(12,12),kind='dust',confidence=.99)
    sync();review();capture('corrections-list-light')
    tap('Dust · invented-1 · 97%');find('Before ✓');accepts(False);capture('correction-before-light')
    tap('After');find('After ✓');accepts(True);capture('correction-after-light');tap('Accept correction')
    find('Apply to photos on this device (1)');assert not any('invented-1 ' in (n.get('text') or '') for n in tree().iter('node'))
    tap('Scratch · invented-2 · 96%');find('Reject correction');tap('Photo corrections');tap('smudge · invented-5 · 98%');find('No correction available')
    assert not any(n.get('text') in ('After','Accept correction') for n in tree().iter('node'));tap('Reject correction');find('Proposed ✓')
    passed('before-and-after-are-seen-before-a-correction-can-be-accepted')

    tap('Apply to photos on this device (1)');allow('Deny');find('Apply to photos on this device (1)');assert read(names[1])==data[1] and not kept()
    tap('Apply to photos on this device (1)');allow('Allow');find('On this device: corrected 1, restored 0, left unchanged 0.')
    corrected=read(names[1]);assert corrected!=data[1] and corrected[:2]==b'\xff\xd8' and b'Invented description' in corrected,'The description was lost'
    (out/'corrected.jpg').write_bytes(corrected);shape=subprocess.run(['sips','-g','pixelWidth','-g','pixelHeight',str(out/'corrected.jpg')],check=True,capture_output=True,text=True).stdout
    assert 'pixelWidth: 24' in shape and 'pixelHeight: 48' in shape,shape
    sha=hashlib.sha256(data[1]).hexdigest();assert kept()==[sha+'.original'] and adb('shell','run-as',package,'cat','no_backup/corrections/'+sha+'.original')==data[1]
    passed('android-is-asked-and-the-exact-original-is-kept')

    tap('Uploads');uploads=len(of('boardUpload'));sync();sync('Check everything');assert len(of('boardUpload'))==uploads and read(names[1])==corrected
    passed('a-corrected-photograph-is-never-uploaded-as-a-new-one')

    review();scroll('Minimum confidence: 95%');tap('Accept eligible above 95%');find('Accept every eligible correction at or above 95% confidence?');tap('Cancel');assert len(of('decide'))==2
    tap('Accept eligible above 95%');tap('Accept eligible corrections');find('Apply to photos on this device (2)');assert of('decide')[-1]['body']=={'min_confidence':.95}
    find('Glare · invented-3 · 99%');find('Dust · invented-4 · 90%');tap('Apply to photos on this device (2)');allow('Allow');find('On this device: corrected 1, restored 0, left unchanged 1.')
    assert read(names[2])!=data[2] and read(names[6])==data[6] and read(names[3])==data[3]
    passed('bulk-acceptance-takes-only-eligible-ones-and-another-size-is-left-alone')

    tap('Accepted');tap('Dust · invented-1 · 97%');tap('Undo correction');find('Apply to photos on this device (1)');tap('Apply to photos on this device (1)');allow('Allow')
    find('On this device: corrected 0, restored 1, left unchanged 0.');assert read(names[1])==data[1],'The original did not come back byte for byte'
    assert sha+'.original' not in kept();passed('undo-restores-the-exact-original')

    edited=png(20);put(names[2],edited);tap('Scratch · invented-2 · 96%');tap('Undo correction');tap('Apply to photos on this device (1)');allow('Allow')
    find('On this device: corrected 0, restored 0, left unchanged 1.');assert read(names[2])==edited;passed('a-later-edit-is-never-overwritten')

    tap('Proposed');tap('Glare · invented-3 · 99%');tap('After');accepts(True);tap('Accept correction');tap('Apply to photos on this device (1)');allow('Allow')
    find('On this device: corrected 1, restored 0, left unchanged 0.');adb('shell','am','force-stop',package)
    ledger('SELECT 1');file=out/'corrections-ledger.db'
    with sqlite3.connect(file) as db:assert db.execute('UPDATE correction_active SET done=0').rowcount==1
    adb('shell','run-as',package,'sh','-c',"'cat > no_backup/uploads/queue.db'",input=file.read_bytes());put(names[3],b'\x89PNG half a picture')
    uploads=len(of('boardUpload'));launch();tap('Uploads on');sync();assert not any(r['name']==names[3] for r in of('boardUpload')[uploads:]),'Half a picture was uploaded'
    review();tap('Accepted');tap('Glare · invented-3 · 99%');tap('Undo correction');tap('Apply to photos on this device (1)');allow('Allow');wait(lambda:read(names[3])==data[3],'the kept original')
    passed('an-interrupted-write-ends-as-the-original')

    tap('Proposed');tap('Dust · invented-4 · 90%');tap('After');accepts(True);tap('Accept correction');tap('Apply to photos on this device (1)');allow('Allow')
    find('On this device: corrected 1, restored 0, left unchanged 0.');adb('shell','cmd','uimode','night','yes');time.sleep(1.5);capture('corrections-list-dark');adb('shell','cmd','uimode','night','no');time.sleep(1.5)
    tap('Uploads');sync();adb('shell','content','delete','--uri',media[4]);sync();scroll('Move them to HMFoto’s bin');tap('Move them to HMFoto’s bin') # One of six is more than a tenth, so the person is asked.
    wait(lambda:'invented-4' in mock.PHOTO_BIN,'the delete in HMFoto')
    passed('deleting-a-corrected-photograph-names-its-original')
