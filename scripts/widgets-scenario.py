"""Widgets drawn from HMC's feed on a test home screen, and the wallpaper from an album. Invented data only."""
import re, time


def run(env):
    adb,find,tap,tree,passed,launch,write=[env[k] for k in ['adb','find','tap','tree','passed','launch','write']]
    requests=env['requests'];state=env['widgets_fixture'];out=env['out'];package='com.arzumani.hmdroid';probe=package+'.probe'
    def of(kind):return [r for r in requests if r.get('kind')==kind]
    def wait(predicate, what, seconds=60):
        deadline=time.monotonic()+seconds
        while time.monotonic()<deadline:
            if predicate():return
            time.sleep(.5)
        raise AssertionError('Not reached: '+what)
    def capture(name):time.sleep(1);(out/(name+'.png')).write_bytes(adb('exec-out','screencap','-p'))
    def labels():return [x for n in tree().iter('node') for x in (n.get('text'),n.get('content-desc')) if x]
    def host():adb('shell','am','start','-W','-n',probe+'/.WidgetHost')
    def ids():return dict(re.findall(r'(Today|Trip|Photo|News)=(\d+)',adb('logcat','-d','-s','HMdroidWidgets').decode()))
    def wallpaper():return re.findall(r'id=(\d+)',adb('shell','dumpsys','wallpaper').decode())[:1]
    def expire():
        """Time passes for the reading on the device: the next run has to ask HMC again."""
        path='no_backup/widgets/feed.json';text=adb('shell','run-as',package,'cat',path).decode()
        old=re.sub(r'"readAt":"\d{4}','"readAt":"2020',text);adb('shell','run-as',package,'sh','-c',"'cat > "+path+"'",input=old.encode())
        adb('shell','am','start','-W','-n',package+'/.WidgetSourceActivity','--ei','appWidgetId',ids()['News']);tap('Now · demo')
    adb('logcat','-c');adb('shell','appwidget','grantbind','--package',probe,'--user','0')
    host();find('Sign in to HMC');assert labels().count('Sign in to HMC')>=3 and not of('widgetRead')
    passed('without-a-sign-in-the-widgets-ask-for-one-and-read-nothing')
    launch();find('Username');write('Username','alice');write('Passphrase','alice-pass');adb('shell','input','keyevent','4');tap('Sign in');find('Refresh apps')
    host();find('Invented all-day fair',timeout=60);find('4 days to go');find('Invented Lisbon');find('Invented headline 1');find('Favourite')
    assert 'Invented breakfast tomorrow' not in labels() and all(r['surface']=='home' for r in of('widgetRead')) and of('widgetPicture');capture('widgets-light')
    passed('each-widget-draws-its-card-and-an-unknown-card-is-left-out')
    reads=len(of('widgetRead'));adb('shell','am','start','-W','-n',package+'/.WidgetSourceActivity','--ei','appWidgetId',ids()['News']);find('Now · demo');capture('choose-news-light')
    chosen=len(of('widgetRead'));tap('Harbour · demo');host();find('Invented harbour headline');assert 'Invented headline 1' not in labels()
    assert len(of('widgetRead'))==chosen,'Choosing draws from the reading the device already has'
    passed('a-news-widget-shows-the-chosen-feed-without-another-reading')
    tap('Invented all-day fair');find('App menu',timeout=40);wait(lambda:any('/n1' in (r.get('path') or '') for r in requests) or 'Back' in labels(),'the item is open');assert 'Refresh apps' not in labels();capture('opened-item-light')
    passed('a-tap-opens-the-item-the-row-names')
    state.update(stale=True,private=True);expire();host();find('Out of date');find('Private');assert '4 days to go' not in labels() and 'Invented Lisbon' not in labels()
    adb('shell','cmd','uimode','night','yes');time.sleep(2);capture('widgets-dark');adb('shell','cmd','uimode','night','no')
    passed('old-and-private-cards-say-so-and-show-no-value')
    before=wallpaper();launch();time.sleep(1)
    if 'Refresh apps' not in labels():tap('HMC home')
    tap('Account menu');tap('Wallpaper');find('Off ✓');tap('Invented winter album · demo');wait(lambda:of('wallpaperRead'),'the album is read');size=re.search(r'(\d+)x(\d+)',adb('shell','wm','size').decode())
    assert of('wallpaperRead')[0]=={'kind':'wallpaperRead','w':int(size[1]),'h':int(size[2]),'source':'demo/winter'};wait(lambda:wallpaper()!=before,'the wallpaper changed')
    passed('the-wallpaper-comes-from-the-chosen-album-in-the-size-of-the-screen')
    if 'Refresh apps' not in labels():launch();find('Refresh apps')
    tap('Sign out');find('Username');host();find('Sign in to HMC');assert not any('Invented' in x for x in labels())
    assert b'feed.json' not in adb('shell','run-as',package,'ls','no_backup/widgets',check=False) and 'wallpaper' not in adb('shell','run-as',package,'cat','shared_prefs/widgets.xml',check=False).decode()
    passed('signing-out-clears-the-widgets-and-stops-the-wallpaper')
