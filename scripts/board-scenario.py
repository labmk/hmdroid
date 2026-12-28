"""The account's photo policy on one device. Only the separate probe writes invented pictures."""
import hashlib, re, sqlite3, struct, time, zlib


def run(env):
    adb,find,tap,write,tree,passed,launch,scroll=[env[k] for k in ['adb','find','tap','write','tree','passed','launch','scroll_to']]
    fixture=env['board_fixture'];requests=env['requests'];mock=env['mock'];out=env['out'];package='com.arzumani.hmdroid';provider='content://'+package+'.probe.fixtures'
    def wait(predicate, what, seconds=70):
        deadline=time.monotonic()+seconds
        while time.monotonic()<deadline:
            if predicate():return
            time.sleep(.3)
        raise AssertionError('Not reached: '+what)
    def capture(name):time.sleep(.7);(out/(name+'.png')).write_bytes(adb('exec-out','screencap','-p'))
    def picture(number):
        def chunk(kind, value):return struct.pack('!I',len(value))+kind+value+struct.pack('!I',zlib.crc32(kind+value))
        pixels=(b'\0'+bytes([number%256,45,205])*24)*24;name=f'invented-{number}.png'
        data=b'\x89PNG\r\n\x1a\n'+chunk(b'IHDR',struct.pack('!IIBBBBB',24,24,8,2,0,0,0))+chunk(b'IDAT',zlib.compress(pixels))+chunk(b'IEND',b'')
        raw=adb('shell','content','call','--uri',provider,'--method','image','--arg',name).decode()
        adb('shell','content','write','--uri',provider+'/images/'+name,input=data)
        adb('shell','content','call','--uri',provider,'--method','publish','--arg',name)
        return re.search(r'content://[a-zA-Z0-9_./]+',raw).group(0)
    def present(uri):
        return b'is_trashed=0' in adb('shell','content','query','--uri',uri,'--projection','is_trashed',check=False) # Android names trashed ones by address too.
    def remove(*numbers):
        for number in numbers:
            adb('shell','content','delete','--uri',pictures[number]);assert not present(pictures[number])
    def ledger(statement):
        file=out/'board-ledger.db';file.write_bytes(adb('shell','run-as',package,'cat','no_backup/uploads/queue.db'))
        with sqlite3.connect(file) as db:return db.execute(statement).fetchall()
    def of(kind):return [r for r in requests if r.get('kind')==kind]
    def grant(*permissions, verb='grant'):
        for permission in permissions:adb('shell','pm',verb,package,'android.permission.'+permission)
    MEDIA=['READ_MEDIA_IMAGES','READ_MEDIA_VIDEO','READ_MEDIA_VISUAL_USER_SELECTED','ACCESS_MEDIA_LOCATION']
    def sign_in():
        launch();find('Username');write('Username','alice');write('Passphrase','alice-pass');adb('shell','input','keyevent','4');tap('Sign in')
    def last_run():
        rows=fixture['board']('alice')['devices'];return rows[0]['last_run'] if rows else None
    def sync(label='Sync photos now'):
        kind={'Sync photos now':'force','Check everything':'check'}[label]
        before=len(of('deviceReport'));scroll(label);tap(label)
        wait(lambda:len(of('deviceReport'))>before,label);assert last_run()['kind']==kind,last_run()
        return last_run()
    def binned():return sorted(mock.PHOTO_BIN)

    assert b'Row:' not in adb('shell','content','query','--uri','content://media/external_primary/images/media','--projection','_id'),'Use an empty isolated emulator'
    pictures={number:picture(number) for number in range(1,13)}
    grant(*MEDIA)
    sign_in();tap('Uploads off');scroll('Enable media sync');tap('Enable media sync')
    find('Photo sync setup');capture('setup-light');tap('Cancel');find('Enable media sync')
    assert not of('boardWrite') and not of('boardUpload')
    scroll('Enable media sync');tap('Enable media sync');tap('Review sync settings');find('Invented photo policy',timeout=40);tap('Home');find('Refresh apps')
    assert not of('boardWrite') and not of('boardUpload')
    tap('Uploads off');scroll('Enable media sync');tap('Enable media sync');tap('Upload only')
    wait(lambda:len(of('boardUpload'))==12,'twelve uploads')
    assert [(r['match'],r['body']) for r in of('boardWrite')]==[('"0"',{'sync':False})],of('boardWrite')
    passed('first-choice-is-asked-once-and-cancel-writes-nothing')

    def follow(**changes):fixture['policy'](**changes);time.sleep(1.1)
    follow(sync=True,rows={'new_items':'off'});pictures[13]=picture(13);sync()
    assert not any(r['name']=='invented-13.png' for r in of('boardUpload'))
    find('Photo sync settings do not send new photos from devices.')
    follow(rows={'new_items':'to_hmfoto'});sync();wait(lambda:any(r['name']=='invented-13.png' for r in of('boardUpload')),'the new picture')
    fixture['faults']['board']=True;pictures[14]=picture(14);count=len(of('boardRead'));scroll('Sync photos now');tap('Sync photos now')
    wait(lambda:len(of('boardRead'))>count,'a refused policy read');time.sleep(2);assert not any(r['name']=='invented-14.png' for r in of('boardUpload'))
    fixture['faults'].pop('board');adb('shell','am','force-stop',package);launch();tap('Uploads on');sync()
    wait(lambda:any(r['name']=='invented-14.png' for r in of('boardUpload')),'the picture after the outage')
    passed('new-photos-follow-the-policy-and-an-unreadable-policy-sends-nothing')

    remove(1);sync();follow(rows={'deleted_items':'both'});sync();sync() # gone before the policy, so before any baseline
    assert not of('bin') and not binned(),'A delete from before the baseline was sent'
    remove(2);fixture['faults']['loseBin']=True;scroll('Sync photos now');tap('Sync photos now');wait(lambda:len(of('bin'))==1,'the first bin request')
    wait(lambda:len(of('bin'))>=2,'the same request again',100);assert len({r['key'] for r in of('bin')})==1 and binned()==['invented-2'],of('bin')
    wait(lambda:ledger('SELECT COUNT(*) FROM board_gone')==[(0,)],'an empty list');sync()
    passed('device-delete-reaches-the-bin-once-and-never-from-before-the-baseline')

    remove(3,4,5);sent=len(of('bin'));sync();scroll('Keep them in HMFoto');find('3 photos were deleted on this device. Delete them in HMFoto too?');capture('many-deletes-light')
    assert len(of('bin'))==sent;tap('Keep them in HMFoto');sync();assert binned()==['invented-2']
    remove(6,7);sync();scroll('Move them to HMFoto’s bin');tap('Move them to HMFoto’s bin')
    wait(lambda:binned()==['invented-2','invented-6','invented-7'],'the confirmed deletes');assert of('bin')[-1]['confirmed'] is True
    passed('many-deletes-wait-for-the-person')

    sent=len(of('bin'));grant('READ_MEDIA_VIDEO',verb='revoke');remove(8);launch();tap('Uploads on');sync()
    grant('READ_MEDIA_VIDEO');adb('shell','am','force-stop',package);launch();tap('Uploads on');sync();sync();assert len(of('bin'))==sent
    passed('partial-access-is-never-taken-for-a-delete')

    fixture['delete_in_app']('invented-9.png');sync();scroll('Review HMFoto deletions (1)');tap('Review HMFoto deletions (1)');find('Deny');capture('trash-confirmation')
    tap('Deny');find('Review HMFoto deletions (1)');assert present(pictures[9])
    tap('Review HMFoto deletions (1)');find('Deny');tap('Allow');wait(lambda:not present(pictures[9]),'the trashed picture')
    wait(lambda:not any('Review HMFoto deletions' in (n.get('text') or '') for n in tree().iter('node')),'the settled review')
    sent=len(of('bin'));sync();sync();assert len(of('bin'))==sent and 'invented-9' not in binned()
    follow(rows={'deleted_items':'to_hmfoto'});fixture['delete_in_app']('invented-10.png');sync();assert present(pictures[10])
    assert not any('Review HMFoto deletions' in (n.get('text') or '') for n in tree().iter('node'))
    passed('hmfoto-delete-asks-android-and-does-not-echo')

    follow(cleanup={'after_days':3});fixture['age']('invented-11.png',5);fixture['age']('invented-12.png',1)
    fixture['age']('invented-13.png',5);mock.DEMO_ITEMS['invented-13']['sha256']='0'*64
    proofs=len(of('proof'));scroll('Free up space');tap('Free up space');find('Deny');assert len(of('proof'))==proofs+1;capture('cleanup-confirmation')
    tap('Deny');time.sleep(1);assert present(pictures[11]);scroll('Free up space');tap('Free up space');find('Deny');tap('Allow')
    wait(lambda:not present(pictures[11]),'the freed original');assert all(present(pictures[n]) for n in [10,12,13,14])
    wait(lambda:(last_run() or {}).get('freed')==1,'the freed report');assert last_run()['freed_bytes']>0
    sent=len(of('bin'));sync();sync();assert len(of('bin'))==sent and 'invented-11' not in binned()
    scroll('Free up space');tap('Free up space');find('Nothing can be freed now. HMFoto must hold an original long enough first.')
    passed('only-proved-old-originals-are-freed-and-they-do-not-echo')

    uploads=len(of('boardUpload'));sync('Check everything');assert len(of('boardUpload'))==uploads
    adb('shell','pm','clear',package);grant(*MEDIA);sign_in();tap('Uploads off');scroll('Enable media sync');tap('Enable media sync');wait(lambda:len(fixture['board']('alice')['devices'])==2,'the second device')
    assert not any(n.get('text')=='Photo sync setup' for n in tree().iter('node')) and len(of('boardWrite'))==1
    adb('shell','cmd','uimode','night','yes');time.sleep(1.5);scroll('Free up space');capture('upload-settings-dark');adb('shell','cmd','uimode','night','no');time.sleep(1.5);capture('upload-settings-light')
    passed('checking-everything-sends-nothing-twice-and-a-second-device-is-not-asked')
