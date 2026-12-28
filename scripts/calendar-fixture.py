"""Invented events with their occurrences expanded, read by a range of days as HMBI declares. A copy is carried."""
import copy, datetime as dt, json, threading, uuid
from urllib.parse import urlsplit, parse_qs


def configure(mock, root, requests):
    def field(key, label, type='text', **more): return {'key': key, 'type': type, 'label': {'en': label}, **more}
    inputs = [{'key': 'title', 'type': 'string', 'label': 'Title'}, {'key': 'start', 'type': 'datetime', 'label': 'Start'},
              {'key': 'end', 'type': 'datetime', 'label': 'End'}]
    choices = ['never', 'daily', 'weekly', 'biweekly', 'monthly', 'yearly', 'custom']
    repeating = [{'key': 'repeat', 'type': 'enum', 'label': 'Repeats', 'choices': choices}, {'key': 'rule', 'type': 'string', 'label': 'Custom rule'}]
    skipping = [{'key': 'skipped', 'type': 'string', 'label': 'Dates to skip'}]
    occurrence = {'kind': 'occurrence', 'title': {'en': 'Calendar'}, 'icon': 'calendar', 'layouts': ['custom:hmbi.calendar', 'timeline', 'list'],
                  'list': {'path': 'api/hm/occurrences', 'page': 'cursor', 'search': True, 'histogram': True, 'range': {'end': 'end', 'days': 62}}, 'detail': {'path': 'api/hm/occurrences/{id}'},
                  'fields': [field('title', 'Title', role='title'), field('location', 'Location', role='subtitle'), field('start', 'Start', 'datetime', role='date'), field('end', 'End', 'datetime'),
                             field('all_day', 'All day', 'bool'), field('repeats', 'Repeats', 'bool'), field('event', 'Event', 'ref', of='event')]}
    event = {'kind': 'event', 'title': {'en': 'Events'}, 'layouts': ['list'], 'list': {'path': 'api/hm/items/event', 'page': 'cursor'}, 'detail': {'path': 'api/hm/items/event/{id}'},
             'fields': [field('title', 'Title', role='title'), field('start', 'Start', 'datetime', role='date'), field('end', 'End', 'datetime'), field('repeats', 'Says yes', 'bool'), field('repeat', 'Repeats', 'enum', choices=choices), field('skipped', 'Dates to skip')],
             'actions': [{'id': 'new', 'label': {'en': 'New event'}, 'method': 'POST', 'path': 'api/hm/items/event', 'form': inputs + repeating},
                         {'id': 'edit', 'label': {'en': 'Edit event'}, 'method': 'PATCH', 'path': 'api/hm/items/event/{id}', 'form': inputs + repeating + skipping},
                         {'id': 'delete', 'label': {'en': 'Delete event'}, 'method': 'DELETE', 'path': 'api/hm/items/event/{id}'}]}
    task = {'kind': 'task', 'title': {'en': 'Tasks'}, 'layouts': ['list'], 'list': {'path': 'api/hm/items/task', 'page': 'cursor', 'search': True}, 'detail': {'path': 'api/hm/items/task/{id}'},
            'fields': [field('title', 'Title', role='title'), field('due', 'Due', 'datetime', role='date'), field('completed', 'Completed', 'bool'), field('repeats', 'Says yes', 'bool'), field('repeat', 'Repeats', 'enum', choices=choices), field('skipped', 'Dates to skip')],
            'actions': [{'id': 'new', 'label': {'en': 'New task'}, 'method': 'POST', 'path': 'api/hm/items/task', 'form': [{'key': 'title', 'type': 'string', 'label': 'Title'}]},
                        {'id': 'edit', 'label': {'en': 'Edit task'}, 'method': 'PATCH', 'path': 'api/hm/items/task/{id}', 'form': [{'key': 'title', 'type': 'string', 'label': 'Title'}, {'key': 'completed', 'type': 'bool', 'label': 'Completed'}] + repeating + skipping}]}
    views = {'schema': 'hm-views/1', 'entities': [event, occurrence, task]}
    contract = {'contract': '2.30', 'app': 'hmbi', 'name': 'HMBI', 'version': '3.30.0', 'settings': [], 'health': 'healthz', 'base_path': '/bi', 'entities': ['event', 'task', 'occurrence'],
                'views': 'api/hm/views', 'sync': {'url': 'api/hm/sync', 'kinds': ['event', 'occurrence'], 'stage': 'api/v1/stage'}}
    zone = dt.datetime.now().astimezone().tzinfo; today = dt.datetime.now(zone).replace(hour=0, minute=0, second=0, microsecond=0)
    monday = today - dt.timedelta(days=today.weekday())
    def at(day, hour=0, minute=0): return (monday + dt.timedelta(days=day, hours=hour, minutes=minute)).isoformat()
    events = {}
    def add(id, title, start, end, location=None, all_day=False, repeat='never'):
        events[id] = {'id': id, 'title': title, 'start': start, 'end': end, 'location': location, 'all_day': all_day, 'repeats': repeat != 'never', 'repeat': repeat, 'skipped': None}
    add('e1', 'Invented breakfast', at(1, 9), at(1, 10), 'Harbour cafe'); add('e2', 'Invented review', at(1, 9, 30), at(1, 11)); add('e3', 'Invented fair', at(2), at(5), 'Old Town', True)
    add('e4', 'Invented choir', at(-14, 18), at(-14, 19), None, False, 'weekly'); add('e5', 'Invented long exhibition', at(-100), at(3), None, True); add('e6', 'Invented next week', at(8, 12), at(8, 13))
    def due(day, hour=0): return (today + dt.timedelta(days=day, hours=hour)).isoformat()
    tasks = {id: {'id': id, 'title': title, 'due': when, 'completed': done, 'repeats': False, 'repeat': 'never', 'skipped': None} for id, title, when, done in [('t1', 'Invented tax letter', due(-2), False),
        ('t2', 'Invented parcel', due(0), False), ('t3', 'Invented dentist call', due(4, 9), False), ('t4', 'Invented attic', None, False), ('t5', 'Invented old errand', due(-9), True)]}
    state = {'rev': 1, 'tasks': tasks, 'revs': {}, 'gone': {}, 'events': events, 'mutex': threading.RLock(), 'monday': monday, 'fail': False, 'delay': 0}
    def occurrences():
        rows = []
        for e in events.values():
            start, end = dt.datetime.fromisoformat(e['start']), dt.datetime.fromisoformat(e['end'] or e['start'])
            for n in range(10 if e['repeat'] == 'weekly' else 1):
                step = dt.timedelta(weeks=n)
                if str((start + step).date()) in (e['skipped'] or ''): continue
                rows.append({'id': f"{e['id']}-{n}", 'title': e['title'], 'location': e['location'], 'start': (start + step).isoformat(), 'end': (end + step).isoformat(), 'all_day': e['all_day'],
                             'repeats': e['repeat'] != 'never', 'event': 'hm://hmbi/event/' + e['id']})
        return sorted(rows, key=lambda r: (r['start'], r['id']))
    def touching(first, last):
        def days(r):
            start, end = dt.datetime.fromisoformat(r['start']), dt.datetime.fromisoformat(r['end'])
            until = end.date() - dt.timedelta(days=1) if end.time() == dt.time() else end.date()
            return start.date(), max(start.date(), until)
        return [r for r in occurrences() if days(r)[0] <= last and days(r)[1] >= first]
    def carried(kind, row):
        uri = f"hm://hmbi/{kind}/{row['id']}"; parent = 'hm://hmbi/event/' + row['id'].split('-')[0]
        return {'uri': uri, 'rev': state['revs'].get(parent, 1), 'item': copy.deepcopy(row), 'resources': []}
    get = mock.H.do_GET; before = {m: getattr(mock.H, 'do_' + m, None) for m in ('POST', 'PATCH', 'DELETE')}
    def do_GET(handler):
        url = urlsplit(handler.path); q = {k: v[0] for k, v in parse_qs(url.query).items()}
        if url.path == '/_hmc/api/apps':
            if not handler.identity(): return handler.send(401, {'error': 'unauthenticated'})
            return handler.send(200, {'apps': [{'app': 'hmbi', 'name': 'HMBI', 'base_path': '/bi'}], 'contract': '2.30', 'home': []})
        if not url.path.startswith('/bi/'): return get(handler)
        route = url.path[len('/bi/'):]
        if route == '.well-known/hm-app.json': return handler.send(200, contract)
        if not handler.identity(): return handler.send(401, {'error': 'unauthenticated'})
        if route == 'review': return handler.send(200, '<h1>Invented review inbox</h1>', 'text/html')
        with state['mutex']:
            requests.append({'kind': 'calendarRead', 'path': route, 'query': q})
            if route == 'api/hm/views': return handler.send(200, views)
            if route == 'api/hm/occurrences':
                if state['fail']: return handler.send(503, {'error': 'Invented outage'})
                if 'from' in q:
                    first, last = dt.date.fromisoformat(q['from']), dt.date.fromisoformat(q['to'])
                    if (last - first).days >= 62 or any(k in q for k in ('until', 'order')): return handler.send(400, {'error': 'range'})
                    rows = touching(first, last); start = int(q.get('after', 0))
                    return handler.send(200, {'items': rows[start:start + 3], 'next': str(start + 3) if start + 3 < len(rows) else None})
                rows = [r for r in reversed(occurrences()) if q.get('q', '').casefold() in r['title'].casefold()]
                return handler.send(200, {'items': rows, 'next': None})
            if route.startswith('api/hm/occurrences/'):
                row = next((r for r in occurrences() if r['id'] == route.rsplit('/', 1)[1]), None); return handler.send(200, row) if row else handler.send(404, {'error': 'gone'})
            if route == 'api/hm/items/task': return handler.send(200, {'items': [t for t in tasks.values() if q.get('q', '').casefold() in t['title'].casefold()], 'next': None})
            if route.startswith('api/hm/items/task/'): return handler.send(200, tasks[route.rsplit('/', 1)[1]])
            if route == 'api/hm/items/event': return handler.send(200, {'items': list(events.values()), 'next': None})
            if route.startswith('api/hm/items/event/'):
                row = events.get(route.rsplit('/', 1)[1]); return handler.send(200, row) if row else handler.send(404, {'error': 'gone'})
            if route == 'api/hm/sync':
                since = int(q.get('since', 0)); changes = [c for c in [carried('event', e) for e in events.values()] + [carried('occurrence', r) for r in occurrences()] if c['rev'] > since]
                changes += [{'uri': u, 'rev': r, 'deleted': True} for u, r in state['gone'].items() if since and r > since]
                return handler.send(200, {'as_of': state['rev'], 'scope': 'calendar', 'next': None, 'changes': changes})
        return handler.send(404, {'error': 'Calendar fixture refuses undeclared reads'})
    def write(method):
        def do(handler):
            url = urlsplit(handler.path)
            if not url.path.startswith('/bi/'): return before[method](handler)
            if not handler.identity(): return handler.send(401, {'error': 'unauthenticated'})
            raw = handler.rfile.read(int(handler.headers.get('Content-Length', '0'))); body = json.loads(raw) if raw else {}; id = url.path.rsplit('/', 1)[1]
            with state['mutex']:
                requests.append({'kind': 'calendarWrite', 'method': method, 'id': id, 'body': body})
                if '/items/task/' in url.path:
                    task = tasks[id]; task.update(body); task['repeats'] = task['repeat'] != 'never'
                    # As HMBI: done moves a repeating task to its next date.
                    if body.get('completed') and task['repeat'] == 'weekly': task.update(completed=False, due=(dt.datetime.fromisoformat(task['due']) + dt.timedelta(weeks=1)).isoformat())
                    return handler.send(200, task)
                if method == 'POST': id = 'n' + uuid.uuid4().hex[:6]; add(id, body['title'], body['start'], body.get('end'))
                elif id not in events: return handler.send(404, {'error': 'gone'})
                state['rev'] += 1; uri = 'hm://hmbi/event/' + id; tag = [('ETag', f'"{state["rev"]}"')]
                if method == 'DELETE':
                    state['gone'].update({uri: state['rev'], **{'hm://hmbi/occurrence/' + r['id']: state['rev'] for r in occurrences() if r['event'] == uri}}); events.pop(id)
                    return handler.send(204, b'', 'application/json', tag)
                if method == 'PATCH':
                    held = {r['id'] for r in occurrences()}; events[id].update(body)
                    state['gone'].update({'hm://hmbi/occurrence/' + r: state['rev'] for r in held - {r['id'] for r in occurrences()}})
                state['revs'][uri] = state['rev']
                if method == 'POST': tag.append(('Location', uri))
                return handler.send(201 if method == 'POST' else 200, copy.deepcopy(events[id]), 'application/json', tag)
        return do
    mock.H.do_GET = do_GET
    for m in before: setattr(mock.H, 'do_' + m, write(m))
    return state
