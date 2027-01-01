"""HMCards' card scan: a refused photo, matches, search, value, language and variant, another card, collection, camera; and an HMCards
before 0.08.0, which asks for language and variant. Invented cards only."""
import re, subprocess, time

PHOTO = '''import Foundation
import CoreGraphics
import ImageIO
let context = CGContext(data: nil, width: 3000, height: 2000, bitsPerComponent: 8, bytesPerRow: 12000, space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
context.setFillColor(CGColor(red: 0.2, green: 0.4, blue: 0.7, alpha: 1)); context.fill(CGRect(x: 0, y: 0, width: 3000, height: 2000))
let destination = CGImageDestinationCreateWithURL(URL(fileURLWithPath: CommandLine.arguments[1]) as CFURL, "public.jpeg" as CFString, 1, nil)!
let gps: [CFString: Any] = [kCGImagePropertyGPSLatitude: 12.345, kCGImagePropertyGPSLatitudeRef: "N", kCGImagePropertyGPSLongitude: 67.89, kCGImagePropertyGPSLongitudeRef: "E"]
CGImageDestinationAddImage(destination, context.makeImage()!, [kCGImagePropertyGPSDictionary: gps, kCGImagePropertyOrientation: 6] as CFDictionary)
precondition(CGImageDestinationFinalize(destination))
'''


def run(env):
    adb,find,tap,tree,passed,launch,write,scroll=[env[k] for k in ['adb','find','tap','tree','passed','launch','write','scroll_to']]
    requests=env['requests'];state=env['cards_fixture'];out=env['out'];package='com.arzumani.hmdroid';probe=package+'.probe'
    def writes():return [(r['method'],r['path'],r['body']) for r in requests if r.get('kind')=='cardWrite']
    def wait(predicate, what, seconds=40):
        deadline=time.monotonic()+seconds
        while time.monotonic()<deadline:
            if predicate():return
            time.sleep(.3)
        raise AssertionError('Not reached: '+what)
    def capture(name):time.sleep(1);(out/(name+'.png')).write_bytes(adb('exec-out','screencap','-p'))
    def labels():return [x for n in tree().iter('node') for x in (n.get('content-desc'),n.get('text')) if x]
    def back():adb('shell','input','keyevent','4')
    def press(label):scroll(label);tap(label)
    def kept():return adb('shell','run-as',package,'ls','cache/cards',check=False).decode().split()
    def centre(node):
        a=list(map(int,re.findall(r'\d+',node.get('bounds'))));adb('shell','input','tap',str((a[0]+a[2])//2),str((a[1]+a[3])//2))
    def node_of(test):return next((n for n in tree().iter('node') if test(n)),None)
    def square(text):return next((n for n in tree().iter('node') if any(c.get('text')==text for c in n) and wide(n)),None)
    def wide(n):a=list(map(int,re.findall(r'\d+',n.get('bounds'))));return a[2]-a[0]>350 and abs((a[2]-a[0])-(a[3]-a[1]))<6
    def editor():return node_of(lambda n:n.get('class')=='android.widget.EditText')
    def choose_photo():
        # Nothing scrolls while the menu is open: a swipe there meets what lies under it.
        if 'Tools' in labels():tap('Tools');tap('Choose')
        else:press('Choose')
        wait(lambda:node_of(lambda n:(n.get('content-desc') or '').startswith('Photo taken')) is not None,'the photo library')
        time.sleep(1);centre(node_of(lambda n:(n.get('content-desc') or '').startswith('Photo taken')));tap('Done')
    (out/'photo.swift').write_text(PHOTO);subprocess.run(['swift',str(out/'photo.swift'),str(out/'card.jpg')],check=True,capture_output=True)
    assert b'GPS' in (out/'card.jpg').read_bytes() or b'\x88\x25' in (out/'card.jpg').read_bytes(),'The invented photo has no place to remove'
    raw=adb('shell','content','call','--uri','content://'+probe+'.fixtures','--method','image','--arg','invented-90.jpg').decode()
    env['media_uris'].append(re.search(r'content://[a-zA-Z0-9_./]+',raw).group(0))
    adb('shell','content','write','--uri','content://'+probe+'.fixtures/images/invented-90.jpg',input=(out/'card.jpg').read_bytes())
    adb('shell','content','call','--uri','content://'+probe+'.fixtures','--method','publish','--arg','invented-90.jpg')

    launch();find('Username');write('Username','alice');write('Passphrase','alice-pass');back();tap('Sign in');tap('HMCards')
    wait(lambda:'Invented Ben' in labels(),'the children');found=labels()
    assert 'Invented Anna' in found and not any(x in found for x in ['Everyone','Collections','Children','Matches']),found
    assert node_of(lambda n:n.get('content-desc')=='Scan') is not None and 'Tools' in found and 'Scans' in found,'No camera button';capture('start-light')
    choose_photo();find('The invented photo is too dark.');assert 'Which one is it?' not in labels();capture('refused-light')
    choose_photo();find('Which one is it?');wait(lambda:len(state['photos'])==2,'both photos')
    for number,held in enumerate(state['photos']):
        file=out/f'sent-{number}.jpg';file.write_bytes(held['data']);shape=subprocess.run(['sips','-g','pixelWidth','-g','pixelHeight','-g','orientation',str(file)],check=True,capture_output=True,text=True).stdout
        assert held['mime']=='image/jpeg' and held['data'][:2]==b'\xff\xd8','Not a JPEG'
        assert 'pixelWidth: 1733' in shape and 'pixelHeight: 2600' in shape,shape
        assert b'Exif' not in held['data'],'The photo kept its metadata'
    assert not kept(),kept()
    # The system's photo picker leaves the place out, so a library photo is sent without one, never with the phone's.
    assert [w[2] for w in writes() if w[1]=='items/scan']==[{},{}],writes()
    passed('a-refused-photo-says-why-and-the-next-one-is-sent-upright-bounded-and-without-its-place')
    found=labels();assert all(x in found for x in ['Invented lead: check the number.','Invented Fox','Invented Fox star','Invented set · 1/99','Invented Karte']) and not any('€' in x for x in found);capture('matches-light')
    scroll('Name or number');write('Name or number','otter');back();press('Search');find('Invented Otter')
    assert requests[-1]=={'kind':'cardMatches','scan':'s2','q':'otter'} or any(r.get('q')=='otter' and r['scan']=='s2' for r in requests if r.get('kind')=='cardMatches')
    assert 'Invented Fox' not in labels();tap('Name or number');wait(lambda:editor().get('focused')=='true','the focused search field');adb('shell','input','keyevent','123',*['67']*10);wait(lambda:'otter' not in (editor().get('text') or ''),'the empty search field');back();press('Search');find('Invented Fox')
    passed('matches-carry-no-value-and-a-search-stays-within-the-scan')
    # One tap is the whole answer: language and variant come filled in, and no question is left.
    sent=len(writes());press('Invented Fox star');scroll('€12.30');found=labels()
    assert writes()[sent:]==[('POST','items/match/s2-2',{})] and not {'Confirm','Which one is it?','Picture'} & set(found) and 'Invented set · 2/99' in found,(writes()[sent:],found)
    assert found.count('Invented Fox star')>1,'The picture is not on the page';capture('value-light')
    def top(text):return int(re.findall(r'\d+',node_of(lambda n:text in (n.get('text'),n.get('content-desc'))).get('bounds'))[1])
    def change(name,now,to):press(f'{name}: {now}');find(to);capture('menu-'+name.lower());assert 'First edition' not in labels(),labels();tap(to);wait(lambda:f'{name}: {to}' in labels(),f'{name} {to}')
    assert top('Invented Fox star')<top('€12.30')
    change('Language','German','English');change('Variant','Normal','Reverse holo');wait(lambda:'€14.50' in labels(),'the price of the variant');capture('changed-light')
    assert writes()[sent+1:]==[('PATCH','items/scan/s2',{'language':'English'}),('PATCH','items/scan/s2',{'variant':'reverse holo'})],writes()[sent:]
    # The facts wait in a closed fold.
    about='An invented fox with three tails.';assert about not in labels(),labels()
    press('About this card');wait(lambda:about in labels(),'the facts');capture('about-light');press('About this card');wait(lambda:about not in labels(),'the closed facts')
    passed('one-tap-gives-the-price-and-language-and-variant-are-changed-on-it')
    sent=len(writes());press('Another card');find('Which one is it?');capture('another-light');back();scroll('€14.50');press('Another card');find('Which one is it?');press('Invented Fox star');scroll('€12.30')
    assert writes()[sent:]==[('POST','items/match/s2-2',{})],writes()[sent:]
    passed('another-card-shows-the-other-matches-and-back-keeps-the-result')
    sent=len(writes());scroll('Add to a collection');scroll('Invented Anna');scroll('Invented Ben');assert editor() is None,'A collection can still be typed';capture('collect-light');tap('Invented Ben')
    scroll('Open in the collection')
    assert writes()[sent:]==[('POST','items/collect/s2',{'child':'2'})],writes()[sent:]
    assert 'End' not in labels();tap('Open in the collection');find('Invented Fox star');wait(lambda:'Open in the collection' not in labels(),'the card itself');assert 'Picture' in labels() and 'Thumb' not in labels(),'The picture is shown twice';assert not {'Collections','Children'} & set(labels()),labels();capture('card-light')
    passed('a-card-goes-to-the-chosen-child-and-opens-there')
    back();assert 'Collections' not in labels(),labels();scroll('Open in the collection');back();tap('Scans');scroll('Last scans');tap('Cards')
    tap('Invented Ben');find('Invented Fox star');assert not any(x.startswith('Collection') for x in labels()),labels();capture('child-light')
    tap('Invented Anna');wait(lambda:'Invented Fox star' not in labels(),'the other child');tap('Scans');scroll('Last scans');found=labels()
    passed('each-child-is-a-tab-with-their-own-cards')
    found=labels();assert '€12.30' in found,found;capture('recent-light')
    sent=len(writes());press('The invented photo is too dark.');press('End')
    time.sleep(1);assert len(writes())==sent,'Ended without asking'
    capture('end-asks-light');tap('Delete');wait(lambda:len(writes())==sent+1,'the scan ends');assert writes()[-1][:2]==('DELETE','items/scan/s1')
    wait(lambda:'Last scans' in labels() and 'The invented photo is too dark.' not in labels(),'the list without it')
    passed('ending-a-scan-asks-first-and-removes-it-from-the-list')

    def camera(finish, refuse=False):
        centre(node_of(lambda n:n.get('content-desc')=='Scan'));deadline=time.monotonic()+60
        while time.monotonic()<deadline:
            nodes=list(tree().iter('node'))
            if any(n.get('package')==package for n in nodes) and not any('camera' in (n.get('package') or '') for n in nodes):time.sleep(.5);continue
            # HMC's own question for the location, at the first scan only.
            if any('location' in (n.get('text') or '') and 'HMC' in (n.get('text') or '') for n in nodes):
                asked.append(True);centre(next(n for n in nodes if n.get('text') in (['Don’t allow',"Don't allow"] if refuse else ['While using the app'])));time.sleep(1);continue
            ask=next((n for n in nodes if n.get('text') in ['While using the app','NEXT','Next','No thanks','Don’t allow','Got it']),None)
            if ask is not None:centre(ask);time.sleep(1);continue
            shutter=next((n for n in nodes if (n.get('content-desc') or '')=='Shutter' and n.get('enabled')!='false'),None)
            if shutter is not None:
                if not finish:back();return
                time.sleep(1.5);centre(shutter);time.sleep(2);done=node_of(lambda n:(n.get('content-desc') or '')=='Done')
                if done is not None:centre(done);return
            time.sleep(.5)
        raise AssertionError('The camera app did not finish')
    asked=[];scans=len(state['photos']);camera(False,refuse=True);wait(lambda:'Scans' in labels(),'the scan page');time.sleep(1);assert len(asked)==1,asked;assert len(state['photos'])==scans and not kept(),kept()
    camera(True);find('Which one is it?',timeout=60);assert len(state['photos'])==scans+1 and state['photos'][-1]['data'][:2]==b'\xff\xd8' and b'Exif' not in state['photos'][-1]['data'];assert not kept(),kept()
    assert [w for w in writes() if w[1]=='items/scan'][-1][2]=={} and len(asked)==1,'A refused place was sent or asked for again'
    passed('the-camera-app-takes-the-photo-and-its-file-is-gone-after-it')
    back();scroll('Last scans');state['certain']=True;choose_photo();scroll('€12.30');assert 'Which one is it?' not in labels(),labels();state['certain']=False
    passed('a-certain-card-asks-nothing')
    # The whole list is on screen: nothing is scrolled, since a swipe can open a row.
    back();find('Last scans');state['several']=True;sent=len(writes());choose_photo();find('5 cards');wait(lambda:labels().count('€12.30')==4,'the late value');found=labels()
    assert found.count('Invented Wolf')>=1 and 'Not sure. Tap to compare.' in found and not any('Invented set' in x for x in found),found;capture('several-light')
    tap('Not sure. Tap to compare.');find('Which one is it?');back();find('5 cards')
    tap('Invented Fox star');find('Invented set · 2/99');capture('several-card-light');back();find('5 cards')
    tap('Invented Fox star');scroll('End');tap('End');tap('Delete');find('4 cards');assert 'Invented Fox star' not in labels(),labels()
    tap('Invented Wolf');find('Which one is it?');tap('Invented Fox');scroll('Invented set · 1/99');back();find('4 cards');wait(lambda:labels().count('€12.30')==4,'the chosen card with its value');capture('several-after-light')
    assert [w[:2] for w in writes()[sent:]]==[('POST','items/scan'),('DELETE','items/scan/p4'),('POST','items/match/p2-1')],writes()[sent:]
    back();find('Last scans');state['several']=False;state['scans'][:]=[s for s in state['scans'] if not s.get('together')]
    passed('a-photo-of-several-cards-is-one-list-and-back-from-a-card-leads-to-it')
    mode=adb('shell','settings','get','secure','location_mode').decode().strip()
    for name in ['ACCESS_COARSE_LOCATION','ACCESS_FINE_LOCATION']:adb('shell','pm','grant',package,'android.permission.'+name)
    adb('shell','settings','put','secure','location_mode','3');adb('emu','geo','fix','2.25','-1.5')
    try:camera(True);find('Which one is it?',timeout=60)
    finally:adb('shell','settings','put','secure','location_mode',mode)
    place=[w for w in writes() if w[1]=='items/scan'][-1][2].get('place');assert place and [round(float(x),1) for x in place.split(',')]==[-1.5,2.2] or place=='-1.50000,2.25000',place
    passed('a-camera-photo-carries-the-phones-place-and-a-refusal-stops-nothing')
    last=state['scans'][-1]['id']
    font=adb('shell','settings','get','system','font_scale').decode().strip()
    # The words follow the language of the person's HMC account, read at sign-in.
    state['only']='1';state['older']=True;env['faults']['language']='de';adb('shell','pm','clear',package);launch();find('Username');write('Username','alice');write('Passphrase','alice-pass');back();tap('Sign in');find('HMCards')
    adb('shell','cmd','uimode','night','yes');adb('shell','settings','put','system','font_scale','2.0');time.sleep(3)
    try:
        tap('HMCards');wait(lambda:'Invented Anna' in labels(),'the own tab');assert 'Invented Ben' not in labels();capture('start-dark-large-german');tap('Scans');find('Letzte Scans');press('Invented lead: check the number.')
        find('Welche ist es?');capture('matches-dark-large-german');press('Invented Fox star');press('Deutsch');press('Erste Edition');scroll('Bestätigen');capture('confirm-dark-large-german')
        sent=len(writes());press('Bestätigen');scroll('Invented set · 2/99 · Deutsch · Erste Edition');scroll('€12.30');assert writes()[sent:]==[('POST',f'items/match/{last}-2',{'language':'German','variant':'first edition'})],writes()[sent:]
        capture('value-dark-large-german');scroll('Auf der Karte zeigen');scroll('Beenden');sent=len(writes());press('Zu meiner Sammlung');scroll('In der Sammlung öffnen');assert writes()[sent:]==[('POST',f'items/collect/{last}',{'child':'1'})],writes()[sent:]
        passed('german-words-in-dark-at-the-largest-text-reach-every-control-and-an-older-hmcards-asks-as-before')
    finally:
        adb('shell','settings','put','system','font_scale','1.0' if font=='null' else font);adb('shell','cmd','uimode','night','no')
