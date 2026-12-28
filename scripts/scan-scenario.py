"""Generic Scan shortcut and review; real queue/ingest, invented two-page PDFs."""
import hashlib, json, re, time, urllib.request


def pdf_bytes(label):
    objects = [b'<< /Type /Catalog /Pages 2 0 R >>',
        b'<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>',
        b'<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 400] /Contents 5 0 R >>',
        b'<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 400] /Contents 6 0 R >>']
    for page in [1, 2]:
        stream = ('% Invented '+label+' page '+str(page)+'\n0.2 0.5 0.7 rg 20 20 200 300 re f\n').encode()
        objects.append(b'<< /Length '+str(len(stream)).encode()+b' >>\nstream\n'+stream+b'endstream')
    body = b'%PDF-1.4\n'; offsets = [0]
    for index, obj in enumerate(objects, 1):
        offsets.append(len(body));body += str(index).encode()+b' 0 obj\n'+obj+b'\nendobj\n'
    xref = len(body)
    body += b'xref\n0 7\n0000000000 65535 f \n'
    body += b''.join(('%010d 00000 n \n'%offset).encode() for offset in offsets[1:])
    return body+b'trailer\n<< /Size 7 /Root 1 0 R >>\nstartxref\n'+str(xref).encode()+b'\n%%EOF\n'


def run(env):
    adb,find,tap,write,scroll,passed=[env[key] for key in ['adb','find','tap','write','scroll_to','passed']]
    mock,fixture,requests,out=env['mock'],env['scan_fixture'],env['requests'],env['out']
    package='com.arzumani.hmdroid';origin=env['origin']
    def control(body):
        request=urllib.request.Request(origin+'/_mock/control',data=json.dumps(body).encode(),headers={'Content-Type':'application/json'})
        with urllib.request.urlopen(request) as response:assert response.status==204, 'Pinned control must answer 204'
    def wait(predicate,seconds=60):
        end=time.monotonic()+seconds
        while time.monotonic()<end:
            if predicate():return
            time.sleep(.3)
        raise AssertionError('Scan condition timed out')
    def shortcuts():
        # The shell uses ShortcutManager.FLAG_MATCH_DYNAMIC (2), not LauncherApps' query mask.
        return adb('shell','cmd','shortcut','get-shortcuts','--flags','2',package).decode()
    def refresh():
        env['launch']();find('Refresh apps');tap('Refresh apps');find('Uploads off')
    def scan(name='direct'):
        data=pdf_bytes(name);uri='content://com.arzumani.hmdroid.probe.fixtures/invented-'+name+'.pdf'
        adb('shell','content','write','--uri',uri,input=data)
        adb('shell','am','start','-W','-n','com.arzumani.hmdroid.probe/.ScanFixture','-d',uri,
            '--es','origin',origin+'/','--es','account','alice')
        find('Review Scan');find('Pages: 2');return data
    def choose():
        tap('Destination',attribute='content-desc');tap('HMArchive');find('PDF name',attribute='content-desc')
    def capture(name):(out/(name+'.png')).write_bytes(adb('exec-out','screencap','-p'))
    control({'scan':True})
    adb('shell','cmd','uimode','night','no');adb('shell','settings','put','system','font_scale','1.0')
    env['launch']();find('Username');write('Username','alice');write('Passphrase','alice-pass')
    adb('shell','input','keyevent','4');tap('Sign in');find('Uploads off')
    wait(lambda:'id=document-scan' in shortcuts())
    actual=shortcuts();(out/'shortcuts-on.txt').write_text(actual)
    assert actual.count('id=document-scan')==1 and 'Scan' in actual and 'ScanActivity' in actual
    passed('one-generic-shortcut-for-two-declaring-apps')
    fixture['enabled']=False;refresh();wait(lambda:'id=document-scan' not in shortcuts())
    fixture['enabled']=True;refresh();wait(lambda:'id=document-scan' in shortcuts())
    passed('no-declaring-app-removes-shortcut-and-refresh-restores-it')
    before=len([r for r in requests if r.get('kind')=='scanDelivery'])
    scan('cancel');scroll('Cancel');tap('Cancel');time.sleep(1)
    assert len([r for r in requests if r.get('kind')=='scanDelivery'])==before
    assert not mock.HMC_RECEIPTS
    passed('cancel-after-capture-has-zero-ingest-or-queue-delivery')
    data=scan('direct');choose();write('PDF name','Family record.PDF.pdf',attribute='content-desc')
    adb('shell','input','keyevent','4');scroll('Add');capture('scan-review-light')
    adb('shell','cmd','uimode','night','yes');find('Review Scan');find('HMArchive');scroll('Add');capture('scan-review-dark')
    adb('shell','settings','put','system','font_scale','2.0');find('Review Scan');find('HMArchive');scroll('Add');capture('scan-review-largest-font')
    adb('shell','settings','put','system','font_scale','1.0');adb('shell','cmd','uimode','night','no');find('HMArchive');scroll('Add')
    passed('review-destination-name-add-order-and-theme-text-renders')
    # The scan page always names its app; the upload history reads every app's receipts on its own schedule.
    def receipt_reads(): return [r['query'] for r in requests if r.get('kind') == 'scanReceiptRead' and 'app' in r['query']]
    def source_reads(): return sum(r.get('kind') == 'scanSourceRead' for r in requests)
    baseline = source_reads()
    fixture['pending']=True;tap('Add');find('Accepted by HMC. Waiting for delivery.',timeout=90)
    assert not any(n.get('text')=='Undo' for n in env['tree']().iter('node'))
    wait(lambda: len(receipt_reads()) >= 1)
    adb('shell','input','keyevent','3')
    time.sleep(2.5)
    parked = len(receipt_reads())
    time.sleep(3)
    assert len(receipt_reads()) == parked
    adb('shell','input','keyevent','KEYCODE_APP_SWITCH')
    time.sleep(1)
    # Bring the same task back without delivering a second camera result.
    adb('shell','input','keyevent','KEYCODE_APP_SWITCH')
    fixture['pending']=False
    find('Delivered',timeout=30);find('Undo')
    after = len(receipt_reads())
    time.sleep(3.5)
    assert len(receipt_reads()) == after and source_reads() == baseline
    sent=[r for r in requests if r.get('kind')=='scanDelivery'];assert len(sent)==1
    first=sent[0];assert first['route']=='/_hmc/api/ingest'
    receipt=first['receipts'][0]
    assert len(first['receipts'])==1 and receipt['app']=='demo' and receipt['hint']=='note'
    assert receipt['filename']=='Family record.pdf' and receipt['sha256']==hashlib.sha256(data).hexdigest() and receipt['bytes']==len(data)
    passed('direct-second-app-hint-normalized-name-and-exact-pdf')
    assert all(q == {"app": "demo", "limit": "1", "before": str(receipt["id"] + 1)} for q in receipt_reads())
    passed('receipt-stays-accepted-until-server-confirms-delivery')
    tap('Undo');find('Undone');assert mock.HMC_RECEIPTS[-1]['result']=='undone'
    assert len(receipt_reads()) == after
    tap('Done');fixture['parts']=True;refresh()
    second=scan('parts');choose();write('PDF name','Parts statement',attribute='content-desc')
    adb('shell','input','keyevent','4');scroll('Add');tap('Add');find('Delivered',timeout=90)
    assert len(receipt_reads()) == after
    sent=[r for r in requests if r.get('kind')=='scanDelivery'];assert len(sent)==2
    receipt=sent[-1]['receipts'][0]
    assert sent[-1]['route'].endswith('/complete') and receipt['app']=='demo' and receipt['hint']=='note'
    assert receipt['filename']=='Parts statement.pdf' and receipt['sha256']==hashlib.sha256(second).hexdigest()
    assert any(r.get('kind')=='uploadPart' for r in requests)
    tap('Undo');find('Undone');assert mock.HMC_RECEIPTS[-1]['result']=='undone';tap('Done')
    passed('parts-second-app-name-exact-pdf-and-undo-both-transfers')
    env['launch']();find('Account menu');tap('Sign out');find('Username');wait(lambda:'id=document-scan' not in shortcuts())
    (out/'shortcuts-signed-out.txt').write_text(shortcuts())
    passed('signout-removes-scan-shortcut')
