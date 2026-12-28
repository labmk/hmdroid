"""HMFin's Accounts and Investments: range, chips, charts and their box, bookings, folds, trades, prices. Invented accounts only."""
import datetime as dt, os, re, time


def run(env):
    adb,find,tap,tree,passed,launch,write,scroll=[env[k] for k in ['adb','find','tap','tree','passed','launch','write','scroll_to']]
    requests=env['requests'];state=env['finance_fixture'];out=env['out'];package='com.arzumani.hmdroid';today=dt.date.today()
    def month(n):k=today.year*12+today.month-1+n;return f'{k//12:04d}-{k%12+1:02d}'
    def writes():return [(r['method'],r['path'],{k:v for k,v in r['body'].items() if k!='on_date'}) for r in requests if r.get('kind')=='financeWrite']
    def asked(path,**q):return any(r.get('kind')=='finance' and r['path']==path and all(r['query'].get(k)==v for k,v in q.items()) for r in requests)
    def wait(predicate, what, seconds=30):
        deadline=time.monotonic()+seconds
        while time.monotonic()<deadline:
            if predicate():return
            time.sleep(.3)
        raise AssertionError('Not reached: '+what)
    def capture(name):time.sleep(1);(out/(name+'.png')).write_bytes(adb('exec-out','screencap','-p'))
    def words():return [x for n in tree().iter('node') for x in (n.get('content-desc'),n.get('text')) if x]
    def shows(part):return any(part in x for x in words())
    def back():adb('shell','input','keyevent','4')
    def bounds(node):return list(map(int,re.findall(r'-?\d+',node.get('bounds'))))
    def touch(x,y):adb('shell','input','tap',str(int(x)),str(int(y)))
    def centre(node):a=bounds(node);touch((a[0]+a[2])/2,(a[1]+a[3])/2)
    def part(text):return next((n for n in tree().iter('node') if text in (n.get('text') or '') or text in (n.get('content-desc') or '')),None)
    def press(label):scroll(label);tap(label)
    def press_part(text):
        for _ in range(12):
            node=part(text)
            if node is not None and bounds(node)[3]<2330 and bounds(node)[1]>450:time.sleep(.5);centre(part(text));return
            adb('shell','input','swipe','500','1700','500','1150','500')
        raise AssertionError('Cannot reach '+text)
    def reach(text, seconds=60):
        # What the page adds below the visible part is reached by scrolling, not by waiting.
        deadline=time.monotonic()+seconds
        while time.monotonic()<deadline:
            node=part(text)
            if node is not None:return node
            adb('shell','input','swipe','500','1700','500','1450','400');time.sleep(.5)
        raise AssertionError('Not reached: '+text)
    def chart(label,at):a=bounds(scroll(label,attribute='content-desc'));touch(a[0]+(a[2]-a[0])*at,a[1]+(a[3]-a[1])*.75)
    def top():
        for _ in range(8):adb('shell','input','swipe','500','900','500','2100','150')
        time.sleep(.8)
    def sign_in(user):launch();find('Username');write('Username',user);write('Passphrase',user+'-pass');back();tap('Sign in');find('HMFin');tap('HMFin')
    lo,hi=month(-11),month(0)

    # HM_FINANCE_PART repeats one part while something is being fixed; a report passes only with every case.
    part_only=os.environ.get('HM_FINANCE_PART')
    if part_only in [None,'accounts']:
        sign_in('alice');find('Balances');wait(lambda:shows('Bank ..12'),'the chips');capture('accounts-light')
        found=words();assert all(x in found or any(x in y for y in found) for x in ['Accounts','Invest','Plan','Papers','Last 12 months','Spar ..34','Card ..56']),found
        assert not shows('Empty ..78'),'An account without bookings has a chip'
        assert asked('api/series/balance',**{'from':lo+'-01','to':today.isoformat(),'accounts':'1,2'}) and asked('api/series/cashflow',**{'from':'2015-01-01','accounts':'1,2'})
        passed('accounts-opens-first-with-the-persons-chips-and-range')
        chart('Balance per account',.62);wait(lambda:shows('no statement') or shows('€'),'the box');capture('line-box-light')
        chart('In and out',.5);wait(lambda:shows('Left'),'the pair of bars');capture('bars-box-light')
        centre(min((n for n in tree().iter('node') if n.get('text')=='In'),key=lambda n:bounds(n)[1]))
        wait(lambda:shows('Invented booking 1'),'the bookings');assert any(r.get('path')=='api/hm/bookings' and r['query']['way']=='in' and r['query']['from']==r['query']['to'] and 'group' not in r['query'] for r in requests);capture('bookings-light')
        press('Load more');scroll('Invented booking 40');assert asked('api/hm/bookings',after='20');press_part('Invented booking 40');wait(lambda:shows('Invented booking 40') and not shows('Invented booking 39'),'the booking')
        back();wait(lambda:shows('Invented booking 39'),'the list again');back();scroll('Out per group')
        passed('a-chart-gives-its-values-and-a-bar-opens-its-bookings-and-back')
        press_part('Invented home');find('Group: Invented home');assert asked('api/hm/bookings',**{'from':lo,'to':hi,'way':'out','group':'home','accounts':'1,2'});wait(lambda:shows('Invented booking 1'),'the bookings');tap('Invented booking 1') if any(x=='Invented booking 1' for x in words()) else press_part('Invented booking 1')
        scroll('Change category');tap('Change category');press('Category: Rent');tap('Income tax');press('Save');wait(lambda:writes() and writes()[-1]==('PATCH','api/hm/items/txn/1',{'category':'Income tax'}),'the category')
        wait(lambda:shows('Income tax'),'the changed booking');back();wait(lambda:shows('Invented booking 2') and not any(x.startswith('Invented booking 1,') or x=='Invented booking 1' for x in words()),'the list without it');back();scroll('Out per group')
        reach('Everything else');order=[x for x in words() if x.startswith(('Invented home','Invented taxes','Everything else'))];assert [x.split(',')[0].split(' €')[0] for x in order[:3]]==['Invented home','Invented taxes','Everything else'],order;capture('groups-light')
        passed('groups-come-largest-first-with-the-names-hmfin-gives')
        scroll('Recent documents');press('Recent documents');scroll('Data completeness');press('Data completeness');scroll('Year before, Bank ..12');tap('Year before, Bank ..12');wait(lambda:any(x.startswith('January '+str(today.year-1)) for x in words()),'the year before');capture('completeness-light')
        assert not shows('Invented paper 2'),'A discarded paper is listed'
        passed('folds-list-recent-papers-and-each-accounts-months')
        top();tap('View options');tap('Earlier');wait(lambda:asked('api/series/balance',**{'from':month(-23)+'-01'}),'the year before');tap('View options');tap('Later')
        tap('View options');find('Last 3 years');capture('range-light');tap('Last 3 years');wait(lambda:asked('api/series/group',**{'from':month(-35)+'-01'}),'three years');find('Last 3 years')
        chart('In and out',.5);wait(lambda:any(re.match(r'Q\d \d{4}',x) for x in words()),'a quarter');capture('quarters-light');top()
        tap('View options');tap('From, To…');press('From: '+str(today.year-3 if today.month<12 else today.year-2));press(str(today.year-1));press('Show range');wait(lambda:shows(' to '),'the pinned range');capture('pinned-light')
        passed('the-range-moves-by-its-length-and-takes-any-from-and-to')
        top();sent=len(writes());tap('Spar ..34');wait(lambda:asked('api/series/group',accounts='1'),'one account');tap('Bank ..12');find('No statement with a closing balance yet.');assert asked('api/series/cashflow',accounts='')
        capture('no-chip-light');tap('Bank ..12');wait(lambda:len(writes())==sent+3,'three presses')
        assert writes()[sent:]==[('PUT','api/trends/accounts/2',{'shown':False}),('PUT','api/trends/accounts/1',{'shown':False}),('PUT','api/trends/accounts/1',{'shown':True})],writes()[sent:]
        state['refuse']=True;tap('Bank ..12');find('Invented refusal: try later');state['refuse']=False
        assert any(n.get('on')=='true' and any(c.get('content-desc')=='Bank ..12' for c in n) for n in tree().iter('node')),'A refused chip stayed changed'
        passed('a-chip-is-kept-by-hmfin-and-goes-back-when-it-refuses')
    if part_only in [None,'investments']:
        if part_only:sign_in('alice');scroll('Needs a look')
        press_part('a buy is missing');find('Held');assert asked('api/series/value',accounts='7,8');capture('investments-light')
        scroll('Not yours yet');press('Depot statements');reach('does not add up');press_part('Shares');press('Fetch exchange prices');reach('Not reached: Invented exchange');capture('shares-light')
        press('Trades');press('Add a trade');find('Depot: Depot ..90');press('Add');scroll('ISIN is not a valid ISIN');capture('trade-form-light')
        def fill(label,value):scroll(label);write(label,value);back()
        fill('ISIN input','US0378331005');fill('Name input','Invented World');press('Add');reach('a buy or a sale has a quantity')
        fill('Units input','2.5');fill('Amount, € (Kurswert or gross income) input','1.234,56');fill('Fees, € input','1,50');sent=len(writes());press('Add');wait(lambda:len(writes())==sent+1,'the trade')
        assert writes()[-1]==('POST','api/portfolio/trades',{'kind':'buy','isin':'US0378331005','account_id':7,'name':'Invented World','quantity':'2.5','amount_cents':123456,'fee_cents':150}),writes()[-1]
        press('Remove: Buy Invented World');find('Remove this trade?');capture('remove-asks-light');tap('Remove');wait(lambda:writes()[-1]==('DELETE','api/portfolio/trades/9',{}),'the trade is removed')
        press('Add a price');find('Security: Invented World (US0378331005)');fill('Price per unit, € input','120,5');press('Add');wait(lambda:writes()[-1]==('POST','api/portfolio/prices',{'security':1,'price':'120.5'}),'the price')
        passed('trades-and-prices-are-checked-before-they-are-sent-and-a-removal-asks')
    if part_only in [None,'older']:
        adb('shell','pm','clear',package);sign_in('bob');find('December 2026');assert not shows('Balances');capture('older-light')
        passed('an-hmfin-without-the-routes-keeps-its-lists')
    if part_only in [None,'german']:
        font=adb('shell','settings','get','system','font_scale').decode().strip()
        env['faults']['language']='de';adb('shell','pm','clear',package);state['chips']['api/trends/accounts'][0]['shown']=state['chips']['api/trends/accounts'][1]['shown']=True
        launch();find('Username');write('Username','alice');write('Passphrase','alice-pass');back();tap('Sign in');find('HMFin');adb('shell','cmd','uimode','night','yes');adb('shell','settings','put','system','font_scale','2.0');time.sleep(3)
        try:
            tap('HMFin');wait(lambda:shows('Letzte 12 Monate'),'the German range');capture('accounts-dark-large-german');chart('Saldo pro Konto',.4);capture('line-box-dark-large-german')
            chart('Ein- und Ausgänge',.4);capture('bars-box-dark-large-german');scroll('Ausgaben nach Gruppe');capture('groups-dark-large-german');top();tap('Anlagen');wait(lambda:shows('Bestand') or shows('Wert'),'the German investments');scroll('Bestand');capture('investments-dark-large-german')
            press('Transaktionen');scroll('Transaktion hinzufügen');capture('trades-dark-large-german')
            passed('german-words-in-dark-at-the-largest-text-reach-every-part')
        finally:
            adb('shell','settings','put','system','font_scale','1.0' if font=='null' else font);adb('shell','cmd','uimode','night','no')
