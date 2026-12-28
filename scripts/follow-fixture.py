"""HMNews's Follow routes over the invented news of news-fixture.py: api/hm/follow, a try, a topic's forms and the item writes.
`state['follow']` is 'old' (an HMNews from before 0.18.0, which answers 404), 'member' or 'admin'."""
import json
from urllib.parse import urlsplit


def configure(mock, requests, state):
    field = lambda key, type='text', **more: {'key': key, 'type': type, 'label': {'en': key}, **more}
    state['views']['entities'].append({'kind': 'rule', 'title': {'en': 'Rules'}, 'layouts': ['list'], 'list': {'path': 'api/hm/items/rule', 'page': 'cursor'},
        'detail': {'path': 'api/hm/items/rule/{id}'}, 'fields': [field('name', role='title'), field('about'), field('do_alert', 'bool'), field('do_mute', 'bool')]})
    thread = next(e for e in state['views']['entities'] if e['kind'] == 'thread'); thread['fields'] += [field('name'), field('words_any'), field('days', 'int')]
    state['contract']['entities'].append('rule'); state['contract']['sync']['kinds'].append('rule')
    for t in state['threads']: t.update(name=t['title'], words_any=t['title'].lower(), words_none=None, days=7, household=t['id'] == '2', feeds=None, feed_ids=[])
    rules = []; answered = {}; state.update(follow='old', rules=rules); state['carried']['rule'] = rules
    feeds = [{'id': '1', 'title': 'Example Daily', 'trouble': False}, {'id': '2', 'title': 'Example Science', 'trouble': True}]
    def matching(words, none):
        said = lambda t, w: w in t['title'].lower()
        found = [t for t in state['topics'] if not words or any(said(t, w) for w in words)]
        return [t for t in found if not any(said(t, w) for w in none)], [t for t in found if any(said(t, w) for w in none)]
    def words(text): return [w.strip().lower() for w in (text or '').split(',') if w.strip()]
    def bump(uri): state['rev'] += 1; state['revs'][uri] = state['rev']
    get, post = mock.H.do_GET, mock.H.do_POST; old = {m: getattr(mock.H, 'do_' + m, None) for m in ('PATCH', 'DELETE')}
    def mine(handler): return urlsplit(handler.path).path.removeprefix('/news/') if handler.path.startswith('/news/') else ''
    def do_GET(handler):
        route = mine(handler)
        if route == 'follow': return handler.send(200, '<!doctype html><title>Follow</title><p>Invented web follow page</p>', 'text/html')
        if state['follow'] == 'old' or not route.startswith('api/hm/follow'): return get(handler)
        if not handler.identity(): return handler.send(401, {'error': 'unauthenticated'})
        with state['mutex']:
            requests.append({'kind': 'followRead', 'path': route}); admin = state['follow'] == 'admin'
            if route.startswith('api/hm/follow/from/'):
                topic = next(t for t in state['topics'] if t['id'] == route.rsplit('/', 1)[1])
                return handler.send(200, {'thread': {'name': topic['title'][:40], 'words_any': 'story', 'days': 30}, 'rule': {'name': 'Mute: ' + topic['title'], 'do_feed': False, 'do_mute': True, 'about': topic['title']}})
            return handler.send(200, {'admin': admin, 'days': [1, 3, 7, 30], 'feeds': [f if admin else {k: f[k] for k in ('id', 'title')} for f in feeds],
                'threads': [{**t, 'editable': admin or not t['household']} for t in state['threads']], 'rules': [{**r, 'editable': True} for r in rules]})
    def do_POST(handler):
        route = mine(handler)
        if not (route.startswith('api/hm/follow/try/') or route in ('api/hm/items/thread', 'api/hm/items/rule')): return post(handler)
        if not handler.identity(): return handler.send(401, {'error': 'unauthenticated'})
        body = json.loads(handler.rfile.read(int(handler.headers.get('Content-Length', '0')))); kind = route.rsplit('/', 1)[1]
        with state['mutex']:
            if '/try/' in route:
                requests.append({'kind': 'followTry', 'of': kind, 'body': body}); found, left = matching(words(body['words_any']), words(body['words_none']))
                return handler.send(200, {'count': len(found), 'matches': [{'title': t['title']} for t in found[:5]], **({'left': len(left), 'left_out': []} if kind == 'thread' else {'waiting': False})})
            key = handler.headers.get('Idempotency-Key'); requests.append({'kind': 'followWrite', 'method': 'POST', 'of': kind, 'body': body, 'key': key})
            if key not in answered:
                rows = state['threads'] if kind == 'thread' else rules; row = {'id': str(len(rows) + 10), 'title': body['name'], 'feeds': None, **body}; rows.append(row); answered[key] = row
                bump(f"hm://hmnews/{kind}/{row['id']}")
                if kind == 'thread': state['unread'][row['id']] = 0
            return handler.send(201, answered[key])
    def change(method):
        def act(handler):
            route = mine(handler); parts = route.split('/')
            if parts[:3] != ['api', 'hm', 'items'] or len(parts) != 5 or parts[3] not in ('thread', 'rule'): return old[method](handler)
            if not handler.identity(): return handler.send(401, {'error': 'unauthenticated'})
            size = int(handler.headers.get('Content-Length') or 0); body = json.loads(handler.rfile.read(size)) if size else None
            with state['mutex']:
                rows = state['threads'] if parts[3] == 'thread' else rules; row = next((r for r in rows if r['id'] == parts[4]), None)
                requests.append({'kind': 'followWrite', 'method': method, 'of': parts[3], 'id': parts[4], 'body': body})
                if row is None: return handler.send(404, {'error': 'gone'})
                if method == 'DELETE': rows.remove(row); return handler.send(204, b'')
                row.update(body, title=body['name']); bump(f'hm://hmnews/{parts[3]}/{parts[4]}'); return handler.send(200, row)
        return act
    mock.H.do_GET, mock.H.do_POST, mock.H.do_PATCH, mock.H.do_DELETE = do_GET, do_POST, change('PATCH'), change('DELETE')
