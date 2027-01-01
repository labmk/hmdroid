"""Ordered albums through the real UI; only the separate probe writes invented media."""
import hashlib, json, re, time


def run(env):
    adb,find,tap,write,tree,passed,launch=[env[k] for k in ['adb','find','tap','write','tree','passed','launch']]
    fixture=env['albums_fixture'];out=env['out'];package='com.arzumani.hmdroid';probe=package+'.probe'
    def wait(predicate, seconds=70):
        deadline=time.monotonic()+seconds
        while time.monotonic()<deadline:
            if predicate():return
            time.sleep(.3)
        raise AssertionError('Albums condition timed out')
    def capture(name):
        time.sleep(.7);(out/(name+'.png')).write_bytes(adb('exec-out','screencap','-p'))
    def rows():
        raw=adb('shell','content','query','--uri','content://media/external/images/media','--projection','_id').decode()
        assert 'Error' not in raw and 'Exception' not in raw, raw
        return sorted(re.findall(r'_id=(\d+)',raw))
    name='invented-21.png';camera=fixture['files']['1'];before_seed=rows()
    assert not before_seed, 'Albums scenario requires an empty isolated emulator media library'
    raw=adb('shell','content','call','--uri','content://'+probe+'.fixtures','--method','image','--arg',name).decode()
    camera_uri=re.search(r'content://[a-zA-Z0-9_./]+',raw).group(0)
    adb('shell','content','write','--uri','content://'+probe+'.fixtures/images/'+name,input=camera)
    adb('shell','content','call','--uri','content://'+probe+'.fixtures','--method','publish','--arg',name)
    initial=rows();assert len(initial)==len(before_seed)+1
    adb('shell','pm','grant',package,'android.permission.READ_MEDIA_IMAGES')
    adb('shell','cmd','uimode','night','no');adb('shell','settings','put','system','font_scale','1.0')
    owner=hashlib.sha256((env['origin']+'/\0alice').encode()).hexdigest()
    root='no_backup/carried/'+owner+'/hmfoto'
    def complete():
        try:return json.loads(adb('shell','run-as',package,'cat',root+'/complete.json'))
        except Exception:return None
    def blobs():
        raw=adb('shell','run-as',package,'ls',root+'/blobs',check=False).decode()
        return sorted(x for x in raw.split() if re.fullmatch('[a-f0-9]{64}',x))
    def sha(id):return hashlib.sha256(fixture['files'][id]).hexdigest()
    def blob_ids(ids):return sorted(sha(id) for id in ids)
    def member_ids(id):return [u.rsplit('/',1)[1] for u in complete()['rows']['hm://hmfoto/collection/'+id]['item']['items']]
    def ready(rev):return complete() is not None and complete()['as_of']==rev
    def home():tap('HMC home');find('Refresh apps')
    def source_assertions():
        assert sha('1') not in blobs(), 'Camera image copied to private storage'
        assert not any(r.get('path')=='/demo/api/memes/1/file' for r in env['requests']), 'Camera original downloaded'
        assert adb('shell','content','read','--uri','content://'+probe+'.fixtures/images/'+name)==camera
    launch();find('Username');write('Username','alice');write('Passphrase','alice-pass');adb('shell','input','keyevent','4');tap('Sign in');find('Uploads off')
    wait(lambda:ready(2));assert blobs()==blob_ids(['2','3','4'])
    for id in ['2','3','4']:
        body=adb('shell','run-as',package,'cat',root+'/blobs/'+sha(id));assert body==fixture['files'][id]
    tap('HMFoto');find('Photographs');tap('Albums');find('Invented summer');find('Invented shared');find('4 photos');find('2 photos')
    album_nodes=[n for n in tree().iter('node') if n.get('content-desc') in ['Invented summer','Invented shared']]
    assert [n.get('content-desc') for n in album_nodes]==['Invented summer','Invented shared']
    capture('albums-list-light');passed('two-albums-server-order-counts-and-private-original-hashes')
    tap('Invented summer');find('Photo 1 of 4');find('Photo 2 of 4');capture('albums-members-light')
    tap('Photo 2 of 4');find('Photo preview');find('Photo 2 of 4');source_assertions()
    capture('albums-camera-viewer-light')
    adb('shell','input','swipe','850','1000','200','1000','200');find('Photo 3 of 4')
    adb('shell','input','swipe','200','1000','850','1000','200');find('Photo 2 of 4')
    assert member_ids('20')==['3','1','2','4']
    tap('Back');tap('Back');tap('Invented shared');tap('Photo 1 of 2');find('Photo preview');source_assertions()
    passed('shared-camera-reads-media-uri-in-both-albums-existing-viewer-order')
    # Force-stop and turn radios off. All album data and non-device images must remain readable.
    wifi=adb('shell','settings','get','global','wifi_on').strip()==b'1'
    data=adb('shell','settings','get','global','mobile_data').strip()==b'1'
    try:
        fixture['offline']=True
        adb('shell','svc','wifi','disable');adb('shell','svc','data','disable')
        adb('shell','am','force-stop',package);launch();find('HMFoto',timeout=70);tap('HMFoto');find('Photographs');tap('Albums')
        tap('Invented summer');tap('Photo 1 of 4');find('Photo preview');capture('albums-offline-viewer')
        passed('cold-offline-albums-and-unvisited-private-member')
    finally:
        fixture['offline']=False
        adb('shell','svc','wifi','enable' if wifi else 'disable');adb('shell','svc','data','enable' if data else 'disable')
    home();tap('HMFoto');tap('Albums');find('Invented summer')
    adb('shell','cmd','uimode','night','yes');time.sleep(1);capture('albums-list-dark')
    tap('Invented summer');find('Photo 1 of 4');capture('albums-members-dark')
    passed('album-list-and-members-light-dark-screenshots')
    fixture['republish']();tap('Sync now');wait(lambda:ready(3));wait(lambda:blobs()==blob_ids(['2','3','4','5']))
    find('Photo 4 of 4');assert member_ids('20')==['4','1','5','3']
    tap('Photo 1 of 4');find('Photo preview');capture('albums-republished-viewer')
    source_assertions();passed('republish-removes-adds-reorders-open-album-without-duplicate-blobs')
    fixture['tombstone']();tap('Sync now');wait(lambda:ready(4));find('Invented shared')
    assert all(n.get('content-desc')!='Invented summer' for n in tree().iter('node'))
    wait(lambda:blobs()==blob_ids(['2']));tap('Invented shared');find('Photo 2 of 2');tap('Photo 2 of 2');find('Photo preview')
    source_assertions();capture('albums-tombstone-shared-survivor')
    passed('tombstone-removes-open-album-and-unshared-private-blobs-preserves-shared')
    original_reads=[r['path'] for r in env['requests'] if r.get('kind')=='albumsRead' and r['path'].endswith('/file')]
    assert sorted(original_reads)==[f'/demo/api/memes/{i}/file' for i in ['2','3','4','5']], original_reads
    assert rows()==initial, 'HMC changed MediaStore rows'
    evidence={'mediaStoreRowsBefore':initial,'mediaStoreRowsAfter':rows(),'fixtureCameraURI':camera_uri,
        'cameraSHA256':sha('1'),'privateBlobsAfterTombstone':blobs(),'originalDownloads':original_reads,
        'initialMembers':['3','1','2','4'],'republishedMembers':['4','1','5','3'],'finalMembers':member_ids('10')}
    (out/'albums-evidence.json').write_text(json.dumps(evidence,indent=2)+'\n')
    passed('mediastore-row-identities-and-camera-bytes-unchanged-remote-downloaded-once')
    # Revocation terminates the app. Its cold reader must recover the original into
    # private storage without a prompt, then return to read-only device reuse on grant.
    adb('shell','pm','revoke',package,'android.permission.READ_MEDIA_IMAGES')
    launch();find('HMFoto',timeout=70);wait(lambda:blobs()==blob_ids(['1','2']))
    tap('HMFoto');tap('Albums');tap('Invented shared');tap('Photo 1 of 2');find('Photo preview')
    camera_downloads=[r for r in env['requests'] if r.get('path')=='/demo/api/memes/1/file']
    assert len(camera_downloads)==1
    assert adb('shell','run-as',package,'cat',root+'/blobs/'+sha('1'))==camera
    capture('albums-permission-refused-private-fallback')
    adb('shell','pm','grant',package,'android.permission.READ_MEDIA_IMAGES');tap('Sync now')
    wait(lambda:blobs()==blob_ids(['2']));find('Photo preview')
    assert rows()==initial
    assert adb('shell','content','read','--uri','content://'+probe+'.fixtures/images/'+name)==camera
    evidence.update(permissionLossCameraDownloads=len(camera_downloads),restoredGrantPrivateBlobs=blobs())
    (out/'albums-evidence.json').write_text(json.dumps(evidence,indent=2)+'\n')
    passed('permission-loss-private-recovery-once-and-restored-device-reference-without-prompt')

    home(); tap('HMFoto'); find('Invented photograph 1')
    tap('Select'); find('0 selected'); tap('New album')
    find('Choose at least one photo.')
    capture('new-album-needs-a-photo')
    tap('OK'); find('0 selected')
    assert not any(row['kind'] == 'newAlbum' for row in env['requests'])
    passed('new-album-without-photos-explains-how-to-continue')

    tap('Invented photograph 1'); find('1 selected'); tap('New album')
    write('Title input', 'Invented new album')
    adb('shell', 'input', 'keyevent', '4')
    env['scroll_to']('Save'); tap('Save'); find('Photographs')
    writes = [row for row in env['requests'] if row['kind'] == 'newAlbum']
    assert writes == [{'kind':'newAlbum','path':'/demo/api/hm/collections/new',
                       'body':{'title':'Invented new album','ids':['1']}}], writes
    tap('Albums'); tap('Sync now'); find('Invented new album')
    passed('new-album-submits-the-selected-photo-and-appears-in-albums')

    adb('shell', 'settings', 'put', 'system', 'font_scale', '2.0')
    find('Account menu'); env['ask_sign_out']()
    find('You need your passphrase to sign in again.')
    capture('sign-out-confirmation-large-dark')
    adb('shell', 'input', 'keyevent', '4')
    find('Invented new album')
    env['sign_out']()
    passed('sign-out-from-hmfoto-can-be-dismissed-or-confirmed')
