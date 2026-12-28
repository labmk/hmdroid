"""Invented threads and topics, with the search, read mark and unread counts HMNews declares."""
import copy, json, threading
from urllib.parse import urlsplit, parse_qs


def configure(mock, root, requests):
    def field(key, label, type='text', **more): return {'key': key, 'type': type, 'label': {'en': label}, **more}
    choice = {'key': 'thread', 'label': {'en': 'Thread'}, 'path': 'api/hm/threads', 'of': 'thread', 'default_label': {'en': 'Latest'}, 'seen': 'api/hm/threads/seen'}
    topic = {'kind': 'topic', 'title': {'en': 'Now'}, 'layouts': ['list'],
             'list': {'path': 'api/hm/topics', 'page': 'cursor', 'search': True, 'filters': [choice], 'window': 60}, 'detail': {'path': 'api/hm/topics/{id}'},
             'fields': [field('title', 'Topic', role='title'), field('summary', 'Digest (machine-written)', role='subtitle'), field('source', 'First source', 'uri'), field('read', 'Read', 'bool'),
                        field('thread', 'Threads', 'ref', of='thread', many=True), field('updated', 'Updated', 'datetime', role='date')],
             'actions': [{'id': 'read', 'label': {'en': 'Mark read'}, 'method': 'POST', 'path': 'api/hm/items/topic/{id}'}]}
    thread = {'kind': 'thread', 'title': {'en': 'Threads'}, 'layouts': ['list'], 'list': {'path': 'api/hm/items/thread', 'page': 'cursor'}, 'detail': {'path': 'api/hm/items/thread/{id}'},
              'fields': [field('title', 'Thread', role='title')]}
    views = {'schema': 'hm-views/1', 'entities': [topic, thread]}
    threads = [{'id': '1', 'title': 'Harbour'}, {'id': '2', 'title': 'Orchard'}]
    topics = [{'id': f"{t['id']}-{n}", 'title': f"{t['title']} story {n}", 'summary': f"Invented {t['title']} caf\u00e9 digest {n}.", 'read': False, 'updated': f'2026-12-{24 - n:02d}T08:00:00Z',
               'thread': ['hm://hmnews/thread/' + t['id']], 'source': f"https://publisher.example/{t['id']}/{n}"} for t in threads for n in range(1, 13)]
    topics[1]['source'] = 'http://publisher.example/not-secure'
    contract = {'contract': '2.30', 'app': 'hmnews', 'name': 'HMNews', 'version': '0.16.0', 'settings': [], 'health': 'healthz', 'base_path': '/news', 'entities': ['topic', 'thread'],
                'views': 'api/hm/views', 'sync': {'url': 'api/hm/sync', 'kinds': ['topic', 'thread'], 'stage': 'api/v1/stage', 'window': {'topic': 60}}}
    state = {'rev': 1, 'revs': {}, 'unread': {None: 5, '1': 3, '2': 1}, 'accepted': {}, 'topics': topics, 'mutex': threading.RLock(), 'views': views, 'contract': contract, 'threads': threads, 'carried': {}}
    def carried(kind, row):
        uri = f"hm://hmnews/{kind}/{row['id']}"; return {'uri': uri, 'rev': state['revs'].get(uri, 1), 'item': copy.deepcopy(row), 'resources': []}
    def found(words):
        import unicodedata
        fold = lambda text: ''.join(c for c in unicodedata.normalize('NFD', text.casefold()) if not unicodedata.combining(c))
        return [t for t in topics if all(w in fold(t['title'] + ' ' + t['summary']) for w in fold(words).split())]
    get, post = mock.H.do_GET, mock.H.do_POST
    def do_GET(handler):
        url = urlsplit(handler.path); q = {k: v[0] for k, v in parse_qs(url.query).items()}
        if url.path == '/_hmc/api/apps':
            if not handler.identity(): return handler.send(401, {'error': 'unauthenticated'})
            return handler.send(200, {'apps': [{'app': 'hmnews', 'name': 'HMNews', 'base_path': '/news'}], 'contract': '2.30', 'home': []})
        if not url.path.startswith('/news/'): return get(handler)
        route = url.path[len('/news/'):]
        if route == '.well-known/hm-app.json': return handler.send(200, contract)
        if not handler.identity(): return handler.send(401, {'error': 'unauthenticated'})
        with state['mutex']:
            requests.append({'kind': 'newsRead', 'path': route, 'query': q})
            if route == 'api/hm/views': return handler.send(200, views)
            if route == 'api/hm/threads':
                counted = lambda id: {'unread': state['unread'][id]}
                return handler.send(200, {'items': [{'id': t['id'], 'title': t['title'], **counted(t['id'])} for t in threads], **counted(None)})
            if route == 'api/hm/items/thread': return handler.send(200, {'items': threads, 'next': None})
            if route == 'api/hm/topics':
                rows = found(q['q']) if q.get('q') else topics
                if q.get('thread'): rows = [t for t in rows if 'hm://hmnews/thread/' + q['thread'] in t['thread']]
                start = int(q.get('after', 0)); end = start + 10
                return handler.send(200, {'items': rows[start:end], 'next': str(end) if end < len(rows) else None})
            if route.startswith('api/hm/topics/'):
                row = next((t for t in topics if t['id'] == route.rsplit('/', 1)[1]), None)
                return handler.send(200, row) if row else handler.send(404, {'error': 'gone'})
            if route == 'api/hm/sync':
                since = int(q.get('since', 0)); changes = [c for c in [carried('thread', t) for t in threads] + [carried('topic', t) for t in topics] + [carried(k, t) for k, rows in state['carried'].items() for t in rows] if c['rev'] > since]
                return handler.send(200, {'as_of': state['rev'], 'scope': 'news', 'next': None, 'changes': changes})
        return handler.send(404, {'error': 'News fixture refuses undeclared reads'})
    def do_POST(handler):
        url = urlsplit(handler.path); q = {k: v[0] for k, v in parse_qs(url.query).items()}
        if not url.path.startswith('/news/'): return post(handler)
        if not handler.identity(): return handler.send(401, {'error': 'unauthenticated'})
        route = url.path[len('/news/'):]; handler.rfile.read(int(handler.headers.get('Content-Length', '0'))); key = handler.headers.get('Idempotency-Key')
        with state['mutex']:
            if route == 'api/hm/threads/seen':
                requests.append({'kind': 'newsSeen', 'thread': q.get('thread')}); state['unread'][q.get('thread')] = 0; return handler.send(204, b'')
            row = next((t for t in topics if route == 'api/hm/items/topic/' + t['id']), None)
            if row is None: return handler.send(404, {'error': 'gone'})
            requests.append({'kind': 'newsMark', 'id': row['id'], 'key': key}); uri = 'hm://hmnews/topic/' + row['id']
            if not row['read']: row['read'] = True; state['rev'] += 1; state['revs'][uri] = state['rev']
            return handler.send(200, copy.deepcopy(row), 'application/json', [('ETag', f'"{state["revs"][uri]}"')])
    mock.H.do_GET, mock.H.do_POST = do_GET, do_POST
    return state
