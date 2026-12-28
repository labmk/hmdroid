"""HMNews's Follow: threads and rules listed, tried, made, changed and removed; a topic's own forms; an older HMNews; no connection."""
import time


def run(env):
    adb,find,tap,tree,passed,launch,write,scroll=[env[k] for k in ['adb','find','tap','tree','passed','launch','write','scroll_to']]
    requests=env['requests'];state=env['news_fixture'];out=env['out'];server=env['server'];package='com.arzumani.hmdroid'
    def writes():return [r for r in requests if r.get('kind')=='followWrite']
    def wait(predicate, what, seconds=30):
        deadline=time.monotonic()+seconds
        while time.monotonic()<deadline:
            if predicate():return
            time.sleep(.3)
        raise AssertionError('Not reached: '+what)
    def capture(name):time.sleep(.7);(out/(name+'.png')).write_bytes(adb('exec-out','screencap','-p'))
    def back():adb('shell','input','keyevent','4')
    def labels():return [t for n in tree().iter('node') for t in (n.get('content-desc'),n.get('text')) if t]
    def gone(label):wait(lambda:label not in labels(),label+' is gone')
    def typed(text):adb('shell','input','text',text.replace(' ','%s'));time.sleep(.4)
    def reopen():tap('HMC home');find('Refresh apps');tap('HMNews');find('Harbour story 1')
    launch();find('Username');write('Username','alice');write('Passphrase','alice-pass');back();tap('Sign in');tap('HMNews');find('Harbour story 1')
    tap('Follow');find('Invented web follow page',timeout=40)
    passed('an-older-hmnews-keeps-its-own-page')
    state['follow']='admin';tap('News');find('Harbour story 1');reopen()
    # The app asks an HMNews again when it is opened again.
    tap('Follow');find('2 threads, 0 rules, 2 feeds');find('harbour · 7 days');find('Household');find('2 feeds, 1 without an answer');capture('follow-light')
    tap('Add');find('Import and export');capture('follow-plus');tap('New thread');find('Name');capture('follow-new')
    tap('Name');typed('Rail');tap('Add a word');typed('harbour,');find('Remove harbour');find('12 matches now');typed('orchard');wait(lambda:'24 matches now' in labels(),'a word being typed counts')
    capture('follow-form');tap('Save');wait(lambda:len(writes())==1,'one save');assert writes()[0]['body']['words_any']=='harbour, orchard',writes()[0];assert writes()[0]['key']
    find('harbour, orchard · 7 days');find('3 threads, 0 rules, 2 feeds')
    passed('a-thread-is-made-with-the-word-still-being-typed')
    tap('Rail');find('Edit thread');tap('Remove orchard');find('12 matches now');back();find('Discard the changes?');tap('Discard');find('harbour, orchard · 7 days');assert len(writes())==1
    tap('Rail');find('Edit thread');scroll('30 days');tap('30 days');tap('Save');find('harbour, orchard · 30 days');assert writes()[-1]['method']=='PATCH'
    tap('News');find('Rail');tap('Follow');find('harbour, orchard · 30 days')
    passed('a-thread-is-changed-or-left-and-is-a-tab-in-news')
    tap('Rail');find('Edit thread');scroll('Remove thread');tap('Remove thread');find('Remove Rail?');capture('follow-remove');tap('Keep');find('Edit thread');assert writes()[-1]['method']=='PATCH'
    tap('Remove thread');find('Remove Rail?');tap('Remove thread',predicate=lambda n:n.get('class')=='android.widget.Button');find('2 threads, 0 rules, 2 feeds');assert writes()[-1]['method']=='DELETE'
    passed('a-thread-is-removed-after-a-question')
    tap('News');tap('Sources for Harbour story 1');scroll('Mute');tap('Mute');find('Mute: Harbour story 1');capture('follow-mute');assert 'HMC home' not in labels(),'the form has the whole screen';tap('Save');wait(lambda:writes()[-1]['of']=='rule','the rule is sent')
    assert writes()[-1]['body']['do_mute'] is True and writes()[-1]['body']['do_alert'] is False;scroll('Follow');tap('Follow');find('New thread');find('Remove story');tap('Cancel');find('Open article');back()
    find('Harbour story 1');tap('Follow');find('Mute · about Harbour story 1');find('2 threads, 1 rule, 2 feeds');capture('follow-rules')
    passed('a-topic-opens-both-forms-filled-in')
    adb('shell','cmd','uimode','night','yes');time.sleep(1);capture('follow-dark');adb('shell','cmd','uimode','night','no')
    state['follow']='member';tap('News');find('Harbour story 1');tap('Follow');find('2 threads, 1 rule');gone('All feeds');tap('Orchard');time.sleep(1);assert 'Edit thread' not in labels();capture('follow-member')
    tap('Account menu');tap('Sync now');time.sleep(4);back() if 'Sign out' in labels() else None
    server.shutdown();server.server_close();adb('shell','svc','wifi','disable');adb('shell','svc','data','disable')
    try:
        tap('Harbour');find('Edit thread');find('Matches are unavailable');tap('30 days');tap('Save');find('Not saved');capture('follow-offline-save');tap('OK');find('Edit thread');tap('Cancel');tap('Discard')
        tap('News');find('Harbour story 1');tap('Follow');find('Offline, what was here last',timeout=40);find('Mute · about Harbour story 1');assert 'Add' not in labels();tap('Harbour');time.sleep(1);assert 'Edit thread' not in labels();capture('follow-offline')
        passed('a-member-reads-and-without-hmc-nothing-changes')
    finally:
        adb('shell','svc','wifi','enable');adb('shell','svc','data','enable')
