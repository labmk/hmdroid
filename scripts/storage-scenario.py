"""Storage on this phone (hmdroid#107): sizes, one app's copy, cached data, all copies. Invented data only."""
import hashlib, json, re, threading, time


def run(env):
    adb,find,tap,write,scroll,tree,passed=[env[k] for k in ['adb','find','tap','write','scroll_to','tree','passed']]
    launch=env['launch'];out=env['out'];fixture=env['offline_fixture'];requests=env['requests'];package='com.arzumani.hmdroid'
    server=env['server'];fixture['server']=server;address=server.server_address
    root='no_backup/carried/'+hashlib.sha256((env['origin']+'/\0alice').encode()).hexdigest()
    def back():adb('shell','input','keyevent','4')
    def hide_keyboard():
        # Back leaves the current screen if the keyboard is already hidden.
        if b'mInputShown=true' in adb('shell','dumpsys','input_method'):back()
    def wait(predicate, seconds=60):
        deadline=time.monotonic()+seconds
        while time.monotonic()<deadline:
            if predicate():return
            time.sleep(.3)
        raise AssertionError('Storage condition timed out')
    def capture(name):
        time.sleep(.5);(out/(name+'.png')).write_bytes(adb('exec-out','screencap','-p'))
    def read(path):
        try:return json.loads(adb('shell','run-as',package,'cat',root+'/'+path,check=False))
        except ValueError:return {}
    def bytes_of(*paths):
        listed=adb('shell','run-as',package,'find',*paths,'-type','f','-exec','stat','-c','%s','{}','+',check=False).decode().split()
        return sum(int(n) for n in listed if n.isdigit())
    def copy(app):return bytes_of(*[root+'/'+app+'/'+f for f in ['complete.json','walk.json','blobs']])
    def operations(app):return read(app+'/outbox.json').get('operations',[])
    def waiting(app):return [o for o in operations(app) if o['state'] not in ['sent','discarded']]
    def texts():return [n.get('text','') for n in tree().iter('node')]
    def offline():
        fixture['server'].shutdown();fixture['server'].server_close();adb('shell','svc','wifi','disable');adb('shell','svc','data','disable')
    def online():
        if fixture['server'].socket.fileno()<0:
            current=env['FixtureServer'](address,env['Handler']);current.aud=env['origin'];current.direct_host=env['origin'].split('://')[1];current.test_control=False
            fixture['server']=current;threading.Thread(target=current.serve_forever,daemon=True).start()
        adb('reverse','tcp:'+str(address[1]),'tcp:'+str(address[1]));adb('shell','svc','wifi','enable');adb('shell','svc','data','enable')
    def home():tap('HMC home');find('Refresh apps')
    def storage():home();tap('Account menu');tap('Storage on this phone');find('All apps')
    def shown(size):return re.fullmatch(r'\d[\d.,]*\s?\w+',size) is not None
    def beside(label):
        """The value on a row: the text at the same height, right of the name."""
        nodes=list(tree().iter('node'))
        def box(n):return list(map(int,re.findall(r'-?\d+',n.get('bounds'))))
        name=next(n for n in nodes if n.get('text')==label);_,top,right,bottom=box(name)
        return next((n.get('text') for n in nodes if n.get('text') and box(n)[0]>=right and top-60<=(box(n)[1]+box(n)[3])//2<=bottom+60),'')
    def pulls(app,mark):return [r for r in requests[mark:] if r.get('app')==app and r.get('path')=='api/hm/sync']
    def edit(note):
        home();tap('HMTree');find('Invented Ada');scroll('Invented Ada');tap('Invented Ada');tap('Person actions');tap('Edit')
        scroll('Note input');write('Note input',note);hide_keyboard();scroll('Save');tap('Save')
    try:
        adb('logcat','-c');adb('shell','cmd','uimode','night','no');adb('shell','settings','put','system','font_scale','1.0')
        launch();find('Username');write('Username','alice');write('Passphrase','alice-pass');hide_keyboard();tap('Sign in');find('Uploads off')
        wait(lambda:read('hmtrip/complete.json') and read('hmtree/complete.json'))
        storage();find('HMTrip');find('HMTree');find('Web pages')
        wait(lambda:shown(beside('HMTrip')) and beside('HMTrip')!='0 B')
        names=[t for t in texts() if t in ['HMTrip','HMTree']]
        assert names==sorted(names,key=lambda n:-copy(n.lower())),names
        capture('storage-light')
        passed('every-app-with-its-size-largest-first')
        # A change waits, then the copy goes while there is no connection.
        offline();edit('Written before the removal');find('Pending on this device')
        assert len(waiting('hmtree'))==1
        trip=copy('hmtrip');assert trip>0 and copy('hmtree')>0
        storage();find('1 change not sent');tap('HMTree');find('Remove offline copy');capture('storage-app')
        tap('Remove offline copy');find('1 change is not sent yet. It stays on this phone.');capture('storage-remove')
        assert 'Send changes first' not in texts()
        tap_last(find,tree,adb,'Remove offline copy');find('Keep an offline copy');capture('storage-removed')
        assert copy('hmtree')==0 and copy('hmtrip')==trip
        assert len(waiting('hmtree'))==1 and beside('Offline changes')=='1'
        back();find('Online only, 1 change not sent');assert beside('HMTree')=='0 B'
        passed('one-copy-goes-the-other-and-the-waiting-change-stay')
        adb('shell','am','force-stop',package);launch();find('HMTree',timeout=70);find('Online only')
        tap('HMTree');tap('Account menu');find('Pending changes (1)');back();home()
        mark=len(requests);online();tap('Refresh apps')
        wait(lambda:not waiting('hmtree'));assert fixture['data']['hmtree']['person'][0]['note']=='Written before the removal'
        wait(lambda:pulls('hmtrip',mark))
        assert not pulls('hmtree',mark) and copy('hmtree')==0
        passed('the-waiting-change-is-listed-and-sent-without-a-copy')
        tap('HMTree');find('Invented Ada');scroll('Invented Ada');tap('Invented Ada');scroll('Written before the removal')
        edit('Written online');wait(lambda:fixture['data']['hmtree']['person'][0]['note']=='Written online')
        assert not waiting('hmtree') and copy('hmtree')==0 and not pulls('hmtree',mark)
        passed('a-removed-app-reads-and-writes-online')
        storage();tap('HMTree');tap('Keep an offline copy');find('Last synced');wait(lambda:copy('hmtree')>0)
        mark=len(requests);tap('Download offline copy again');tap('Download again')
        wait(lambda:pulls('hmtree',mark) and 'since' not in pulls('hmtree',mark)[0]['query'])
        find('Last synced');wait(lambda:copy('hmtree')>0 and not read('hmtree/removed.json'))
        passed('a-copy-is-kept-again-and-downloaded-from-the-start')
        # The server refuses for now: nothing is removed until the change is through.
        fixture['faults']['busy']=True;edit('Sent before the removal');wait(lambda:len(waiting('hmtree'))==1);held=copy('hmtree')
        storage();tap('HMTree');tap('Remove offline copy');tap('Send changes first')
        find('Some changes could not be sent. Nothing was removed. The app lists them under Pending changes.');capture('storage-unsent')
        assert copy('hmtree')==held and len(waiting('hmtree'))==1
        tap('Remove offline copy');find('Send changes first');capture('storage-send-first');fixture['faults'].pop('busy');tap('Send changes first')
        wait(lambda:not waiting('hmtree'));assert fixture['data']['hmtree']['person'][0]['note']=='Sent before the removal'
        find('Remove the offline copy?');assert 'Send changes first' not in texts();tap('Cancel');assert copy('hmtree')>0
        passed('changes-are-sent-first-and-only-then-removed')
        # Web pages leave files; clearing keeps the session and the copies.
        def web():
            listed=adb('shell','run-as',package,'find',"'cache/WebView/Default/HTTP Cache'",'-type','f',check=False).decode().split('\n')
            return [f for f in listed if f.startswith('cache/') and f.rsplit('/',1)[1] not in ['index','the-real-index']]
        fixture['webPage']=True
        home();tap('Account menu');tap('HMC on the web');find('Invented page');wait(web,20);storage()
        wait(lambda:beside('Web pages') not in ['','0 B']);kept=(copy('hmtrip'),copy('hmtree'));before=beside('Web pages')
        cookies=adb('shell','run-as',package,'ls','app_webview/Default/Cookies',check=False)
        capture('storage-web');tap('Clear cached data');find('Clear cached data?');capture('storage-clear')
        tap_last(find,tree,adb,'Clear cached data')
        wait(lambda:beside('Web pages')=='0 B' and beside('Clear cached data')=='0 B',15);assert not web();capture('storage-cleared')
        (out/'web-cache.json').write_text(json.dumps({'before':before,'after':'0 B'}))
        assert kept==(copy('hmtrip'),copy('hmtree')) and cookies
        assert bytes_of('cache/icons','cache/private')==0
        home();find('Uploads off')
        passed('cached-data-goes-the-session-and-the-copies-stay')
        # Large text, dark, then everything at once.
        adb('shell','cmd','uimode','night','yes');adb('shell','settings','put','system','font_scale','2.0');time.sleep(3)
        storage();capture('storage-dark-large');scroll('Remove all offline copies');capture('storage-dark-large-end')
        adb('shell','cmd','uimode','night','no');adb('shell','settings','put','system','font_scale','1.0');time.sleep(3)
        mark=len(requests);storage();tap('Remove all offline copies');find('Remove all offline copies?');tap_last(find,tree,adb,'Remove all offline copies')
        wait(lambda:copy('hmtree')==0 and copy('hmtrip')==0);wait(lambda:beside('Remove all offline copies')=='0 B')
        assert beside('HMTrip')=='0 B' and beside('HMTree')=='0 B';capture('storage-all-removed')
        home();tap('Refresh apps');time.sleep(4);assert not pulls('hmtrip',mark) and not pulls('hmtree',mark)
        tap('HMTrip');find('Invented first trip');home();find('Uploads off')
        log=adb('logcat','-d','-s','hmc-main-io:E').decode()
        assert 'hmc-main-io' not in log.replace('beginning of',''),log[-2000:]
        passed('all-copies-go-and-the-person-stays-signed-in')
    finally:online()
    return fixture['server']


def tap_last(find,tree,adb,label):
    """The dialog repeats the row's words; its button is drawn last."""
    find(label);time.sleep(.6)
    node=[n for n in tree().iter('node') if n.get('text')==label][-1]
    x1,y1,x2,y2=map(int,re.findall(r'-?\d+',node.get('bounds')))
    adb('shell','input','tap',str((x1+x2)//2),str((y1+y2)//2))
