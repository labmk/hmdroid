"""An invented HMArchive: a few folders, what waits for an answer, and the phone's folder routes of 2.35.0.
`state['folders']` False is an HMArchive from before them, which answers 404."""
import copy, json, threading
from urllib.parse import urlsplit, parse_qs


def configure(mock, requests):
    field = lambda key, type='text', **more: {'key': key, 'type': type, 'label': {'en': key.capitalize()}, **more}
    one = 'api/hm/items/item/{id}'
    item = {'kind': 'item', 'title': {'en': 'Documents'}, 'layouts': ['list'], 'list': {'path': 'api/hm/items', 'page': 'cursor', 'search': True}, 'detail': {'path': one},
            'fields': [field('title', role='title'), field('sender', role='subtitle'), field('date', 'date', role='date'), field('folder'), field('state')],
            'actions': [{'id': 'move', 'method': 'PATCH', 'path': one, 'label': {'en': 'Move'}, 'form': [{'key': 'folder', 'type': 'string', 'label': 'Folder'}]}]}
    rule = {'kind': 'rule', 'title': {'en': 'Rules'}, 'layouts': ['list'], 'list': {'path': 'api/hm/items/rule', 'page': 'cursor'}, 'detail': {'path': 'api/hm/items/rule/{id}'}, 'fields': [field('sender', role='title')]}
    views = {'schema': 'hm-views/1', 'entities': [item, rule]}
    contract = {'contract': '2.30', 'app': 'hmarchivist', 'name': 'HMArchive', 'version': '2.35.0', 'settings': [], 'health': 'healthz', 'base_path': '/archive', 'entities': ['item', 'rule'],
                'views': 'api/hm/views', 'sync': {'url': 'api/hm/sync', 'kinds': ['item', 'rule'], 'stage': 'api/v1/stage'}}
    docs = []
    def put(folder, title, sender='', n=1, **more):
        for k in range(n): docs.append({'id': str(len(docs) + 1), 'title': title + (f' {k + 1}' if n > 1 else ''), 'sender': sender or None, 'date': f'2026-{12 - k % 12:02d}-05', 'kind': 'letter', 'person': None, 'folder': folder, 'state': 'filed', 'problem': None, 'picture': None, **more})
    put('Home/Bills', 'Water bill', 'City water', 3); put('Home/Contracts', 'Contract page', 'Example Housing', 2); put('Home', 'House rules', 'Example Housing'); put('Insurance', 'Policy letter', 'Example Insurance', 4, person='Alice')
    put('Taxes', 'Tax letter', 'Tax office', 70)
    for k, season in enumerate(['summer', 'winter']): put('_Inbox', f'Water bill {season}', 'City water', state='ask', likely='Home/Bills')
    put('_Inbox', 'scan-0412', state='ask'); put('_Inbox', 'photo-2231', state='failed', problem='The PDF is damaged')
    state = {'folders': True, 'docs': docs, 'rev': 1, 'mutex': threading.RLock(), 'paths': ['Garden', 'Home', 'Home/Bills', 'Home/Contracts', 'Insurance', 'Taxes', '_Inbox'], 'asked': {'Garden': 'Plants, tools and garden bills'}, 'answers': {}, 'refuse': set()}
    name = lambda path: path.rsplit('/', 1)[-1]
    parent = lambda path: path.rpartition('/')[0]
    within = lambda path: [d for d in docs if d['folder'] == path or d['folder'].startswith(path + '/')]
    shelf = lambda path: {'path': path, 'name': name(path), 'total': len(within(path))}
    waits = lambda: [d for d in docs if d['folder'] == '_Inbox' and d['state'] in ('ask', 'failed')]
    asks = lambda: len(waits()) + len(state['asked'])
    get, post = mock.H.do_GET, mock.H.do_POST
    def do_GET(handler):
        url = urlsplit(handler.path); q = {k: v[0] for k, v in parse_qs(url.query).items()}
        if url.path == '/_hmc/api/apps':
            if not handler.identity(): return handler.send(401, {'error': 'unauthenticated'})
            return handler.send(200, {'apps': [{'app': 'hmarchivist', 'name': 'HMArchive', 'base_path': '/archive', 'scan': {'label': 'Scan to the archive'}}], 'contract': '2.30', 'home': []})
        if url.path == '/_hmc/send/new': return handler.send(200, '<!doctype html><title>Send</title><p>Invented send page</p>', 'text/html')
        if not url.path.startswith('/archive/'): return get(handler)
        route = url.path[len('/archive/'):]
        if route == '.well-known/hm-app.json': return handler.send(200, contract)
        if route in ('', 'review'): return handler.send(200, f'<!doctype html><title>Archive</title><p>Invented web {route or "folders"} page</p>', 'text/html')
        if not handler.identity(): return handler.send(401, {'error': 'unauthenticated'})
        with state['mutex']:
            requests.append({'kind': 'archiveRead', 'path': route, 'query': q})
            if route == 'api/hm/views': return handler.send(200, views)
            if route == 'api/hm/items': return handler.send(200, {'items': [d for d in reversed(docs) if q.get('q', '').lower() in d['title'].lower()][:20], 'next': None})
            if route == 'api/hm/items/rule': return handler.send(200, {'items': [], 'next': None})
            if route.startswith('api/hm/items/item/'):
                row = next((d for d in docs if d['id'] == route.rsplit('/', 1)[1]), None); return handler.send(200, row) if row else handler.send(404, {'error': 'gone'})
            if route == 'api/hm/sync':
                since = int(q.get('since', 0)); changes = [{'uri': f"hm://hmarchivist/item/{d['id']}", 'rev': d.get('rev', 1), 'item': {k: v for k, v in d.items() if k != 'rev'}, 'resources': []} for d in copy.deepcopy(docs) if d.get('rev', 1) > since]
                return handler.send(200, {'as_of': state['rev'], 'scope': 'archive', 'next': None, 'changes': changes})
            if not state['folders']: return handler.send(404, {'error': 'not found'})
            if route == 'api/hm/folders':
                path = q.get('path', '')
                if path and path not in state['paths']: return handler.send(404, {'error': 'gone'})
                here = [d for d in docs if d['folder'] == path and q.get('person') in (None, d['person'])]; here.sort(key=lambda d: d['date'] if q.get('order') else d['title'], reverse=bool(q.get('order')))
                at = int(q.get('after', 0)); lost = shelf('_Inbox')
                return handler.send(200, {'path': path, 'name': name(path), 'about': 'Bills of the house' if path == 'Home/Bills' else None, 'total': len(within(path)) if path else len(docs), 'folders': [shelf(p) for p in state['paths'] if parent(p) == path and p != '_Inbox'],
                    'lost': {**lost, 'asks': len(waits())} if not path and lost['total'] else None, 'documents': here[at:at + 60] if path else [], 'next': str(at + 60) if path and at + 60 < len(here) else None, 'persons': ['Alice'] if path == 'Insurance' else [], 'kinds': [], 'asks': asks(), 'send': True})
            if route == 'api/hm/folders/all':
                doc = next((d for d in docs if d['id'] == q.get('document')), {})
                return handler.send(200, {'folders': [shelf(p) for p in state['paths']], 'recent': ['Insurance'], 'likely': doc.get('likely')})
            if route == 'api/hm/review': return handler.send(200, {'count': asks(), 'documents': waits(), 'folders': [{'path': p, 'text': t} for p, t in state['asked'].items()]})
            if route == 'api/hm/find':
                words = q['q'].lower()
                return handler.send(200, {'folders': [shelf(p) for p in state['paths'] if words in p.lower()], 'names': [d for d in docs if words in d['title'].lower()][:5], 'texts': [{**docs[5], 'snippet': 'quiet hours of the house'}] if words in 'quiet hours' else []})
        return handler.send(404, {'error': 'Archive fixture refuses undeclared reads'})
    def do_POST(handler):
        route = urlsplit(handler.path).path.removeprefix('/archive/') if handler.path.startswith('/archive/') else ''
        if not route.startswith('api/hm/items/'): return post(handler)
        if not handler.identity(): return handler.send(401, {'error': 'unauthenticated'})
        body = json.loads(handler.rfile.read(int(handler.headers.get('Content-Length', '0'))) or b'{}'); key = handler.headers.get('Idempotency-Key'); what = route.removeprefix('api/hm/items/')
        with state['mutex']:
            requests.append({'kind': 'archiveWrite', 'what': what, 'body': body, 'key': key})
            if key in state['answers']: return handler.send(200, state['answers'][key])
            state['rev'] += 1
            if what == 'folder':
                path = (body['path'] + '/' if body['path'] else '') + body['name']
                if path in state['paths']: return handler.send(409, {'error': 'exists', 'message': 'There is a folder with this name.'})
                state['paths'].append(path); state['paths'].sort(); answer = shelf(path)
            elif what == 'about': state['asked'].pop(body['path'], None); answer = {'path': body['path']}
            elif what in ('move', 'trash'):
                left = [i for i in body['ids'] if i in state['refuse']]; done = [i for i in body['ids'] if i not in left]; rule = []
                for d in [d for d in docs if d['id'] in done]:
                    if what == 'trash': docs.remove(d)
                    else:
                        if d.get('likely') and d['folder'] == '_Inbox': state['same'] = state.get('same', 0) + 1; rule = [d['sender']] if state['same'] == 2 else rule
                        d.update(folder=body['folder'], state='filed', rev=state['rev'])
                answer = {'done': done, 'refused': [{'id': i, 'message': 'It is being read.'} for i in left], 'asks': asks(), 'rule': rule, 'days': 30}
            else:
                row = next(d for d in docs if d['id'] == what.rsplit('/', 1)[1]); row.update(state='reading', problem=None, rev=state['rev']); answer = row
            state['answers'][key] = answer; return handler.send(200, answer)
    mock.H.do_GET, mock.H.do_POST = do_GET, do_POST
    return state
