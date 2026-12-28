"""HMBI's native calendar: periods, swipes read ahead, events made, moved, changed and deleted. Invented data only."""
import datetime as dt, re, time


def run(env):
    adb,find,tap,tree,passed,launch,write=[env[k] for k in ['adb','find','tap','tree','passed','launch','write']]
    requests=env['requests'];state=env['calendar_fixture'];out=env['out'];monday=state['monday'].date();today=dt.date.today()
    def of(kind):return [r for r in requests if r.get('kind')==kind]
    def reads(**query):return [r for r in of('calendarRead') if r['path']=='api/hm/occurrences' and all(r['query'].get(k)==v for k,v in query.items())]
    def writes():return of('calendarWrite')
    def wait(predicate, what, seconds=40):
        deadline=time.monotonic()+seconds
        while time.monotonic()<deadline:
            if predicate():return
            time.sleep(.3)
        raise AssertionError('Not reached: '+what)
    def capture(name):time.sleep(1);(out/(name+'.png')).write_bytes(adb('exec-out','screencap','-p'))
    def labels():return [x for n in tree().iter('node') for x in (n.get('content-desc'),n.get('text')) if x]
    def event(title):
        found=[x for x in labels() if x.startswith(title+', ')];return found[0] if found else None
    def see(title):wait(lambda:event(title),title);return event(title)
    def bounds(label):
        node=next(n for n in tree().iter('node') if label in (n.get('content-desc'),n.get('text')));return list(map(int,re.findall(r'\d+',node.get('bounds'))))
    def center(label):l,t,r,b=bounds(label);return (l+r)//2,(t+b)//2
    def swipe(x1,y1,x2,y2,ms=250):adb('shell','input','swipe',*map(str,(x1,y1,x2,y2,ms)))
    def reveal(title):
        """Scrolls the hours until the whole card is on screen, with room above it unless the day starts there."""
        last=None
        for y1,y2 in [(0,0)]+[(1200,1700)]*5+[(1700,1200)]*9:
            if y1:swipe(540,y1,540,y2,700);time.sleep(.6)
            if event(title):
                l,t,r,b=bounds(event(title))
                if b<2200 and (t>1000 or t>490 and t==last):return event(title)
                last=t
        raise AssertionError('Cannot scroll to '+title)
    def drag(x1,y1,x2,y2):
        """Hold, then move, as one finger."""
        adb('shell',f'input motionevent DOWN {x1} {y1}; sleep 1; '+'; '.join(f'input motionevent MOVE {x1+(x2-x1)*n//6} {y1+(y2-y1)*n//6}' for n in range(1,7))+f'; sleep 0.3; input motionevent UP {x2} {y2}')
    def mode(name):tap('View options');tap(name,attribute='text');time.sleep(.8)
    def name(day):return f'{day:%a}, {day.day} {day:%b} {day.year}'+(', today' if day==today else '')
    def shown():
        """The days whose dates are in full on screen, with their left edges."""
        found={}
        for n in tree().iter('node'):
            m=re.match(r'\w{3}, (\d+) (\w{3}) (\d{4})',n.get('content-desc',''))
            if not m or n.get('visible')!='true':continue
            l,t,r,b=map(int,re.findall(r'-?\d+',n.get('bounds')))
            if l>=80 and r<=1082 and r-l>100:found[dt.datetime.strptime(' '.join(m.groups()),'%d %b %Y').date()]=l
        return dict(sorted(found.items()))
    def monthname(day):return f'{day:%B} {day.year}'
    def pinch(start,end,y=1500):tree(f' pinch 580 {y} {start} {end}');time.sleep(.6)
    launch();find('Username');write('Username','alice');write('Passphrase','alice-pass');adb('shell','input','keyevent','4');tap('Sign in');tap('HMBI')
    wait(lambda:len(shown())==3,'three days for a fresh install');assert list(shown())[0]==today and 'Today' not in labels();capture('three-days-light')
    first=today.replace(day=1);wait(lambda:reads(**{'from':str(first)}),'the whole month is read')
    mode('Week');see('Invented breakfast');see('Invented review');see('Invented choir');assert event('Invented fair').startswith('Invented fair, ')
    a,b=center(event('Invented breakfast')),center(event('Invented review'));assert a[0]+40<b[0] and a[1]<b[1],(a,b);assert any(x==name(today) for x in labels())
    assert list(shown())==[monday+dt.timedelta(days=n) for n in range(7)],shown();capture('week-light')
    passed('three-days-first-and-the-week-shows-overlapping-and-whole-day-events')

    wait(lambda:len({r['query'].get('from') for r in reads()})>=5,'the months around are read');time.sleep(1);state['fail']=True
    swipe(700,1500,430,1500,900);time.sleep(1.2);moved=list(shown());assert len(moved)==7 and moved[0]>monday and moved[0]!=monday+dt.timedelta(days=7),moved
    assert (min(shown().values())-92)<=12,'The strip rests at the start of a day';capture('week-from-any-day-light')
    swipe(900,1500,150,1500);swipe(900,1500,150,1500);time.sleep(1.2);tap('Today');time.sleep(1);assert today in shown() and 'Today' not in labels();state['fail']=False
    passed('a-free-swipe-rests-at-a-day-from-what-was-read-ahead-and-today-leads-back')

    writes_before=len(writes());pinch(100,330);wait(lambda:len(shown())==3,'closer is three days');pinch(100,400);wait(lambda:len(shown())==1,'closer still is one day')
    pinch(400,140);wait(lambda:len(shown())==3,'three again');pinch(400,170,290);wait(lambda:len(shown())==7,'a pinch on the dates too');assert len(writes())==writes_before and 'Title' not in labels()
    pinch(400,150);wait(lambda:any('events' in x for x in labels()) and not event('nothing'),'past a week is the month');capture('month-light')
    passed('two-fingers-change-the-days-smoothly-and-never-make-an-event')

    assert any(x.startswith(name(today)+', ') and x.endswith(('event','events')) for x in labels()) or 'Today' in labels()
    if 'Today' in labels():tap('Today')
    find(monthname(today));tap(next(x for x in labels() if x.startswith(name(today)+', ')));wait(lambda:list(shown())==[today],'a day opens from the month')
    mode('Year');find(str(today.year));tap('View options');find('Year');adb('shell','input','keyevent','4');mode('Month');find(monthname(today));mode('Work week');wait(lambda:list(shown())==[monday+dt.timedelta(days=n) for n in range(5)],'the work week')
    adb('shell','am','force-stop','com.arzumani.hmdroid');launch();tap('HMBI');wait(lambda:list(shown())==[monday+dt.timedelta(days=n) for n in range(5)],'the chosen view stays and opens at its Monday');passed('month-year-and-day-open-from-the-options-and-the-choice-stays')

    tap('Tasks');find('Overdue');order=[x for x in labels() if x in ['Overdue','Today','Later','No date','Finished']];assert order==['Overdue','Today','Later','No date'],order;capture('tasks-light')
    assert 'Invented old errand' not in labels();mode('Show finished');find('Finished');find('Invented old errand');mode('Show finished')
    before=len(writes());tap('Finish Invented parcel');wait(lambda:len(writes())>before,'the task is finished');assert writes()[-1]['method']=='PATCH' and writes()[-1]['body']=={'completed':True},writes()[-1]
    wait(lambda:'Invented parcel' not in labels(),'a finished task leaves the list')
    tap('Invented dentist call');tap('Edit task');find('Repeats: Does not repeat');assert not {'Skip a day','Custom rule'}&set(labels())
    tap('Repeats: Does not repeat');tap('Every week');find('Skip a day');capture('task-form-light');before=len(writes());tap('Save');wait(lambda:len(writes())>before,'the task repeats')
    assert state['tasks']['t3']['repeat']=='weekly',writes()[-1];find('Every week');assert 'Says yes' not in labels();capture('task-light');tap('Back')
    due=state['tasks']['t3']['due'];tap('Finish Invented dentist call');wait(lambda:state['tasks']['t3']['due']!=due,'the next date');time.sleep(1.5);find('Finish Invented dentist call');passed('a-task-repeats-and-done-moves-it-on')
    tap('Calendar');wait(lambda:len(shown())==5,'the calendar keeps its place');passed('tasks-by-their-date-and-a-tick-finishes-one')

    mode('Week');before=len(writes());tap('Tools');tap('New event')
    find('Title');write('Title input','Invented lunch');adb('shell','input','keyevent','4');tap('Save');wait(lambda:len(writes())>before,'the new event');find('HMBI')
    wait(lambda:reveal('Invented lunch'),'the new event is drawn')
    made=writes()[before];assert made['method']=='POST' and made['body']['title']=='Invented lunch',made
    passed('a-new-event-returns-to-the-calendar')

    x,y=center(reveal('Invented breakfast'));hour=bounds(event('Invented breakfast'));hour=hour[3]-hour[1]
    before=len(writes());drag(x,y,x,y+2*hour);wait(lambda:len(writes())>before,'the move');moved=writes()[-1]
    assert moved['method']=='PATCH' and moved['id']=='e1' and set(moved['body'])=={'start','end'},moved
    start,end=map(dt.datetime.fromisoformat,(moved['body']['start'],moved['body']['end']));assert end-start==dt.timedelta(hours=1) and 90<=(start-(state['monday']+dt.timedelta(days=1,hours=9))).total_seconds()/60<=150,moved
    time.sleep(1.5);before=len(writes());x,y=center(reveal('Invented choir'));drag(x,y,x,y-2*hour);time.sleep(2);assert len(writes())==before,'A repeating event has no single date to move'
    if 'App menu' in labels() and not event('Invented choir'):tap('Back')
    passed('holding-a-card-moves-a-single-event-and-never-a-repeating-one')

    tap(reveal('Invented review'));find('Edit event');tap('Edit event');write('Title input','Invented audit');adb('shell','input','keyevent','4');tap('Save');find('View options');wait(lambda:reveal('Invented audit'),'the new title')
    assert writes()[-1]['id']=='e2' and event('Invented review') is None
    tap(reveal('Invented choir'));tap('Delete event');find('This event repeats. Skip only this date, or delete every repeat.');capture('delete-series-light');tap('Cancel');find('Edit event');assert 'e4' in state['events']
    before=len(writes());tap('Delete event');tap('Only this date');wait(lambda:len(writes())>before,'the date is left out');day=str(monday)
    assert writes()[-1]['method']=='PATCH' and writes()[-1]['id']=='e4' and writes()[-1]['body']=={'skipped':day},writes()[-1]
    find('View options');wait(lambda:event('Invented choir') is None,'one date leaves the calendar');assert 'e4' in state['events'];passed('one-date-of-a-series-goes-and-the-series-stays')
    swipe(980,1500,120,1500);swipe(980,1500,120,1500);wait(lambda:event('Invented choir'),'the next week still has it')
    tap(reveal('Invented choir'));tap('Edit event');find('Repeats: Every week');found=[x for x in labels() if x.startswith('Skipped: ')];assert len(found)==1,found
    before=len(writes());tap(found[0]);tap('Save');wait(lambda:len(writes())>before,'the day is back');assert writes()[-1]['body']['skipped']=='' and writes()[-1]['body']['repeat']=='weekly',writes()[-1];find('View options')
    tap('Today');wait(lambda:reveal('Invented choir'),'the date is drawn again');passed('a-skipped-day-is-taken-back-in-the-form')
    tap(reveal('Invented choir'))
    tap('Delete event');tap('Delete');wait(lambda:'e4' not in state['events'],'the series is deleted');find('View options');wait(lambda:event('Invented choir') is None,'the repeats leave the calendar')
    passed('an-occurrence-changes-its-event-and-a-delete-names-the-series')

    tap('Search');env['type_text']('exhibition');find('Invented long exhibition');capture('search-light');tap('Close search');wait(lambda:len(shown())==7,'the same week')
    tap('Review');find('Invented review inbox',timeout=40);find('HMC home');find('Tasks');capture('review-light');tap('Calendar');wait(lambda:len(shown())==7,'back to the same week');passed('search-and-the-inbox-return-to-the-same-calendar')

    adb('shell','cmd','uimode','night','yes');time.sleep(2);find('View options');wait(lambda:reveal('Invented audit'),'the week in dark');capture('week-dark');mode('Month');see('Invented fair');capture('month-dark');mode('Week');adb('shell','cmd','uimode','night','no');time.sleep(1.5)
    port='tcp:'+str(env['server'].server_port);adb('reverse','--remove',port);adb('shell','svc','wifi','disable');adb('shell','svc','data','disable')
    try:
        time.sleep(3);adb('shell','am','force-stop','com.arzumani.hmdroid');launch();tap('HMBI');find('Shown from the offline copy.');wait(lambda:reveal('Invented audit'),'the week offline');capture('offline-light')
        tap(see('Invented fair'));tap('Delete event');tap('Delete');find('View options');wait(lambda:event('Invented fair') is None,'a pending delete hides its occurrences');assert 'e3' in state['events']
    finally:adb('reverse',port,port);adb('shell','svc','wifi','enable');adb('shell','svc','data','enable')
    wait(lambda:'e3' not in state['events'],'the pending delete is sent',90);wait(lambda:'Shown from the offline copy.' not in labels(),'the calendar is read again');assert event('Invented fair') is None
    passed('offline-the-copy-is-drawn-with-a-pending-delete-applied')
