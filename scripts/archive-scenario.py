"""HMArchive's Folders and Review: open, options, search, several at once, a new folder, every answer, a document's own Move, an older HMArchive, no connection."""
import time


def run(env):
    adb,find,tap,tree,passed,launch,write=[env[k] for k in ['adb','find','tap','tree','passed','launch','write']]
    requests=env['requests'];state=env['archive_fixture'];out=env['out'];server=env['server']
    def writes(what=None):return [r for r in requests if r.get('kind')=='archiveWrite' and what in (None,r['what'])]
    def wait(predicate, what, seconds=30):
        deadline=time.monotonic()+seconds
        while time.monotonic()<deadline:
            if predicate():return
            time.sleep(.3)
        raise AssertionError('Not reached: '+what)
    def capture(name):time.sleep(.7);(out/(name+'.png')).write_bytes(adb('exec-out','screencap','-p'))
    def back():adb('shell','input','keyevent','4')
    def labels():return [t for n in tree().iter('node') for t in (n.get('content-desc'),n.get('text')) if t]
    def said(text):wait(lambda:any(text in l for l in labels()),text)
    def gone(label):wait(lambda:label not in labels(),label+' is gone')
    def typed(text):adb('shell','input','text',text.replace(' ','%s'));time.sleep(.4)
    button=lambda n:n.get('class')=='android.widget.Button'
    adb('shell','settings','put','secure','immersive_mode_confirmations','confirmed')
    launch();find('Username');write('Username','alice');write('Passphrase','alice-pass');back();tap('Sign in');tap('HMArchive')
    find('Insurance');find('4 documents, answer them in Review');find('Review 5');capture('archive-folders')
    tap('Home');find('In this folder');find('6 documents');gone('Newest');tap('Bills');find('Bills of the house');find('3 documents · Home');find('Water bill 1');capture('archive-folder');back();find('In this folder');tap('Back');find('Insurance')
    passed('folders-open-one-in-another-and-back-returns')
    tap('Taxes');find('Tax letter 1');tap('View options');tap('By date');wait(lambda:any(r.get('query',{}).get('order')=='date' for r in requests if r.get('kind')=='archiveRead'),'ordered by date')
    for _ in range(14):
        adb('shell','input','swipe','500','1700','500','600','300');time.sleep(.6)
        if any(r.get('query',{}).get('after')=='60' for r in requests if r.get('kind')=='archiveRead'):break
    assert any(r.get('query',{}).get('after')=='60' for r in requests if r.get('kind')=='archiveRead'),'the rest is read on the way down'
    back();tap('Insurance');tap('View options');capture('archive-options');tap('Alice');wait(lambda:any(r.get('query',{}).get('person')=='Alice' for r in requests if r.get('kind')=='archiveRead'),'narrowed');tap('View options');tap('Any person');tap('View options');tap('By name');back()
    passed('options-order-narrow-and-a-long-folder-reads-on')
    tap('Search');typed('water');find('Names and senders');find('City water · Home / Bills');capture('archive-search');tap('Clear search');typed('quiet');find('In the text');find('quiet hours of the house');tap('Clear search');typed('bill');find('Home · 3 documents');back();back()
    if 'Newest' not in labels():back()
    find('Newest');passed('the-search-finds-folders-names-and-text')
    tap('Insurance');find('Policy letter 1');state['refuse']={next(d['id'] for d in state['docs'] if d['title']=='Policy letter 2')}
    tap('Select');tap('Policy letter 1');find('1 selected');find('Send to');tap('Policy letter 2');gone('Send to');capture('archive-select');tap('Move');find('2 documents');find('All folders');gone('Used last')
    capture('archive-move');tap('Home');find('Contracts');find('Move to Home');tap('New folder here');find('Make');time.sleep(.8);typed('Letters');tap('Make',predicate=button);find('Move to Home / Letters');tap('Move to Home / Letters')
    find('Not done: 1. It is being read.');find('1 selected');assert writes('move')[-1]['body']['folder']=='Home/Letters' and len(writes('move'))==1 and len(writes('folder'))==1,writes();capture('archive-refused')
    state['refuse']=set();tap('Delete');find('Delete this document?');tap('Delete',predicate=button);gone('Policy letter 2');find('Policy letter 3');assert len(writes('trash'))==1
    tap('Select');tap('Policy letter 3');tap('Send to');find('Invented send page',timeout=40);back();find('Policy letter 3')
    passed('several-are-moved-or-deleted-and-what-is-refused-stays')
    if 'Cancel' in labels() or 'Done' in labels():tap('Done')
    tap('Back');tap('Tools');capture('archive-tools');tap('New folder');find('Make');time.sleep(.8);typed('Home');tap('Make',predicate=button);find('There is a folder with this name.');tap('OK')
    tap('Tools');tap('Scan');wait(lambda:b'ScanActivity' in adb('shell','dumpsys','activity','activities'),'the scan opens')
    # Out of the camera, and out of the scan it was opened from.
    for _ in range(8):
        time.sleep(1.5)
        if b'MainActivity' in b''.join(l for l in adb('shell','dumpsys','activity','activities').splitlines() if b'topResumedActivity' in l):break
        back()
    # One Back too many on a slow machine leaves the app for HMC's Home.
    if 'Refresh apps' in labels():tap('HMArchive')
    find('Insurance')
    tap('Tools');tap('New folder');find('Make');time.sleep(.8);typed('Letters');tap('Make',predicate=button);find('Nothing in this folder yet.');assert 'Letters' in state['paths'];tap('Back')
    passed('a-new-folder-opens-and-a-taken-name-says-so')
    tap('Review');find('5 to answer');said('City water');capture('archive-review')
    into=lambda:tap('Into Home / Bills')
    into();said('Now in Home / Bills.');find('4 to answer');into();said('The next one from City water goes there by itself.');find('3 to answer');capture('archive-answered')
    tap('Change');find('Move to');tap('Insurance');tap('Move to Insurance');said('Now in Insurance.')
    tap('Choose a folder');find('scan-0412');find('Used last');capture('archive-choose');tap('Find a folder');typed('contr');tap('Contracts');tap('Move to Home / Contracts');said('Now in Home / Contracts.')
    tap('Read again');said('Is being read again.');adb('shell','input','swipe','500','1800','500','700','300')
    find('New folder: Garden');tap('Plants, tools and garden bills');typed(' too');back();tap('Use this text');said('Documents that fit the text go there from now on.');find('Nothing to answer');capture('archive-done')
    assert len(writes('about'))==1 and len(writes('move'))==5 and all(w['key'] for w in writes()) and len({w['key'] for w in writes()})==len(writes()),writes()
    tap('Folders');find('Insurance');tap('Review');find('Everything found its folder.')
    passed('every-question-of-review-is-answered-once')
    tap('Newest');find('Policy letter 1');tap('Search');typed('winter');gone('Policy letter 1');back();tap('Water bill winter');find('Move');tap('Move');find('Move to');find('All folders');gone('Likely');tap('Insurance');tap('Move to Insurance');find('Insurance');assert writes('move')[-1]['body']['folder']=='Insurance';back();find('Water bill winter');tap('Close search');find('Folders')
    passed('a-documents-own-move-chooses-a-folder')
    adb('shell','cmd','uimode','night','yes');time.sleep(1);tap('Folders');find('Insurance');tap('Home');find('In this folder');capture('archive-dark');back();adb('shell','cmd','uimode','night','no');time.sleep(1);find('Insurance')
    tap('Account menu');tap('Sync now');time.sleep(4);back() if 'Sign out' in labels() else None
    state['folders']=False;tap('HMC home');find('Refresh apps');tap('HMArchive');find('Invented web folders page',timeout=40);tap('Review');find('Invented web review page',timeout=40);tap('Newest');find('Policy letter 1');state['folders']=True
    passed('an-older-hmarchive-keeps-its-own-pages')
    tap('HMC home');find('Refresh apps');tap('HMArchive');find('Insurance');tap('Home');find('In this folder');back();find('Insurance')
    server.shutdown();server.server_close();adb('shell','svc','wifi','disable');adb('shell','svc','data','disable')
    try:
        adb('shell','am','force-stop','com.arzumani.hmdroid');launch();find('HMArchive',timeout=60);tap('HMArchive')
        find('Offline, what was here last',timeout=40);find('Insurance');assert 'Tools' not in labels();tap('Home');find('In this folder');capture('archive-offline');tap('House rules');find('Example Housing');tap('Move');find('Move to');said('nothing is kept to be sent later');capture('archive-offline-move');tap('Cancel');back();find('In this folder');back()
        tap('Review');find('Review waits for the connection',timeout=40);capture('archive-offline-review')
        passed('opened-folders-stay-and-answers-wait-for-the-connection')
    finally:
        adb('shell','svc','wifi','enable');adb('shell','svc','data','enable')
