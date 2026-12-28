"""One tap reads the article, search finds a headline with and without a connection. Invented news only."""
import threading, time


def run(env):
    adb,find,tap,tree,passed,launch,write,scroll=[env[k] for k in ['adb','find','tap','tree','passed','launch','write','scroll_to']]
    requests=env['requests'];state=env['news_fixture'];out=env['out'];server=env['server'];package='com.arzumani.hmdroid'
    def of(kind):return [r for r in requests if r.get('kind')==kind]
    def wait(predicate, what, seconds=40):
        deadline=time.monotonic()+seconds
        while time.monotonic()<deadline:
            if predicate():return
            time.sleep(.3)
        raise AssertionError('Not reached: '+what)
    def capture(name):time.sleep(.7);(out/(name+'.png')).write_bytes(adb('exec-out','screencap','-p'))
    def front():return next((l for l in adb('shell','dumpsys','activity','activities').decode().splitlines() if 'topResumedActivity' in l or 'mResumedActivity' in l),'')
    def back():adb('shell','input','keyevent','4')
    def labels():return [n.get('content-desc') or n.get('text') for n in tree().iter('node')]
    def topics(**query):return [r for r in of('newsRead') if r['path']=='api/hm/topics' and all(r['query'].get(k)==v for k,v in query.items())]
    def search(words):
        env['type_text'](words);wait(lambda:topics(q=words) or not online,'the search is sent');time.sleep(1)
    online=True
    launch();find('Username');write('Username','alice');write('Passphrase','alice-pass');back();tap('Sign in');tap('HMNews');find('Harbour story 1')
    wait(lambda:any(r['thread'] is None for r in of('newsSeen')),'the thread on screen is marked as seen')
    tap('Harbour, 3 new');wait(lambda:any(r['thread']=='1' for r in of('newsSeen')),'an opened thread is marked');find('Harbour story 1')
    find('Orchard, 1 new');assert 'Latest' in labels() and 'Harbour' in labels() and 'Follow' in labels();capture('threads-light')
    passed('threads-show-what-is-new-and-opening-one-clears-it')
    marks=len(of('newsMark'));tap('Harbour story 1');wait(lambda:package+'/' not in front() and front(),'the article opens outside the app')
    wait(lambda:len(of('newsMark'))==marks+1 and of('newsMark')[-1]['id']=='1-1','the read mark is sent')
    for _ in range(4):
        if package+'/' in front():break
        back();time.sleep(1.5)
    find('Harbour story 1');wait(lambda:any(n.get('content-desc')=='Harbour story 1' for n in tree().iter('node')),'the same row');capture('news-light')
    passed('one-tap-opens-the-article-marks-it-read-and-back-returns-to-the-row')
    tap('Sources for Harbour story 3');find('Open article');back();find('Harbour story 3')
    tap('Harbour story 2');find('Invented Harbour café digest 2.');assert package+'/' in front();assert 'Open article' not in labels();back();find('Harbour story 2')
    passed('the-topic-stays-reachable-and-an-address-without-https-opens-it-instead')
    tap('Search');search('cafe 7');wait(lambda:topics(q='cafe 7',thread='1'),'the search reads one thread');find('Harbour story 7');assert 'Orchard story 7' not in labels()
    tap('Search all news');find('Orchard story 7');assert any('thread' not in r['query'] for r in topics(q='cafe 7'));assert 'Searched in the downloaded topics only.' not in labels();capture('news-search-light')
    passed('online-search-covers-one-thread-or-all-news')
    tap('Close search');tap('HMC home');find('Refresh apps');tap('HMNews');find('Harbour story 1');time.sleep(3)
    online=False;server.shutdown();server.server_close();adb('shell','svc','wifi','disable');adb('shell','svc','data','disable')
    try:
        adb('shell','am','force-stop',package);launch();tap('HMNews');find('Harbour story 1');tap('Search');search('cafe orchard 9')
        find('Orchard story 9',timeout=40);find('Searched in the downloaded topics only.');assert 'Harbour story 9' not in labels();capture('news-search-offline-light')
        tap('Orchard story 9');find('Invented Orchard café digest 9.');assert package+'/' in front();back();find('Orchard story 9')
        assert not any(', ' in (l or '') and l.endswith(' new') for l in labels())
        passed('offline-search-covers-the-downloaded-topics-and-says-so')
        adb('shell','cmd','uimode','night','yes');time.sleep(1);capture('news-search-offline-dark')
    finally:
        adb('shell','svc','wifi','enable');adb('shell','svc','data','enable');adb('shell','cmd','uimode','night','no')
