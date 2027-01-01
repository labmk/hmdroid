"""HMCards with invented cards: the shape of hmcards/views.py, its first photo refused, every write recorded."""
import copy, json, struct, threading, zlib
from urllib.parse import parse_qs, urlsplit

LANGUAGES = ['English', 'German', 'Japanese']; VARIANTS = ['normal', 'holo', 'reverse holo', 'first edition']
GERMAN = {'Scan': 'Scannen', 'Confirm': 'Bestätigen', 'Add to a collection': 'In eine Sammlung', 'End': 'Beenden', 'Language': 'Sprache', 'Variant': 'Variante'}


def picture_bytes(n):
    def chunk(kind, data): return struct.pack('!I', len(data)) + kind + data + struct.pack('!I', zlib.crc32(kind + data) & 0xffffffff)
    row = b'\x00' + bytes([60 * n % 256, 110, 160]) * 120
    return b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('!IIBBBBB', 120, 168, 8, 2, 0, 0, 0)) + chunk(b'IDAT', zlib.compress(row * 168)) + chunk(b'IEND', b'')


def configure(mock, requests):
    def word(en): return {'en': en, 'de': GERMAN.get(en, en)}
    def field(key, type_, role=None, **more): return {'key': key, 'type': type_, 'label': word(key.capitalize()), **({'role': role} if role else {}), **more}
    head = [field('title', 'text', 'title'), field('thumb', 'image', 'thumb'), field('picture', 'image')]
    card = [field('alongside', 'text'), field('set', 'text'), field('number', 'text'), field('language', 'enum', choices=LANGUAGES), field('variant', 'enum', choices=VARIANTS),
            *[field(k, 'text') for k in ['shown_as', 'value', 'value_note', 'types', 'height', 'weight', 'evolution', 'description']], field('place', 'geo'), field('variants', 'enum', choices=VARIANTS, many=True)]
    pick = [{'key': 'language', 'type': 'enum', 'label': 'Language', 'choices': LANGUAGES}, {'key': 'variant', 'type': 'enum', 'label': 'Variant', 'choices': VARIANTS}]
    views = {'schema': 'hm-views/1', 'entities': [
        {'kind': 'scan', 'title': word('Scan'), 'icon': 'search', 'list': {'path': 'api/hm/scans', 'page': 'none', 'preview': 'picture'}, 'detail': {'path': 'api/hm/scans/{id}'},
         'fields': [*head, field('message', 'text', 'subtitle'), field('at', 'datetime', 'date'),
                    field('state', 'enum', choices=['matches', 'unsure', 'none', 'retake', 'confirmed', 'saved']), *card, field('card', 'ref', of='card'), field('together', 'text')],
         'layouts': ['custom:hmcards.scan', 'list'], 'actions': [
            {'id': 'new', 'method': 'POST', 'path': 'api/hm/items/scan', 'label': word('Scan a card'), 'form': [{'key': 'photo', 'type': 'file', 'label': 'Photo', 'accepts': ['image/jpeg'], 'max_bytes': 15728640}, {'key': 'place', 'type': 'string', 'label': 'Place'}]},
            {'id': 'change', 'method': 'PATCH', 'path': 'api/hm/items/scan/{id}', 'label': word('Change'), 'form': pick, 'when': {'state': ['confirmed']}},
            {'id': 'collect', 'method': 'POST', 'path': 'api/hm/items/collect/{id}', 'label': word('Add to a collection'), 'form': [{'key': 'child', 'type': 'item', 'of': 'child', 'label': 'Collection'}], 'when': {'state': ['confirmed']}},
            {'id': 'delete', 'method': 'DELETE', 'path': 'api/hm/items/scan/{id}', 'label': word('End')}]},
        {'kind': 'match', 'title': word('Matches'), 'icon': 'check', 'detail': {'path': 'api/hm/matches/{id}'},
         'list': {'path': 'api/hm/matches', 'page': 'none', 'search': True, 'preview': 'picture', 'filters': [{'key': 'scan'}]},
         'fields': [*head, field('line', 'text', 'subtitle'), field('alongside', 'text'), field('language', 'enum', choices=LANGUAGES), field('scan', 'ref', of='scan')],
         'layouts': ['list'], 'actions': [{'id': 'confirm', 'method': 'POST', 'path': 'api/hm/items/match/{id}', 'label': word('Confirm'), 'form': pick}]},
        {'kind': 'card', 'title': word('Collections'), 'icon': 'archive', 'detail': {'path': 'api/hm/cards/{id}'},
         'list': {'path': 'api/hm/cards', 'page': 'cursor', 'search': True, 'preview': 'picture', 'filters': [
            {'key': 'child', 'label': word('Collection'), 'path': 'api/hm/children', 'of': 'child', 'default_label': word('Everyone')}]},
         'fields': [*head, field('line', 'text', 'subtitle'), field('child', 'ref', of='child', many=True), *card], 'layouts': ['list'], 'actions': []},
        {'kind': 'child', 'title': word('Children'), 'icon': 'people', 'list': {'path': 'api/hm/items/child', 'page': 'none'}, 'detail': {'path': 'api/hm/items/child/{id}'},
         'fields': [field('name', 'text', 'title'), field('cards', 'number'), field('order', 'number')], 'layouts': ['list'], 'actions': []}]}
    # An HMCards before 0.08.0: nothing is changed on a result, so language and variant are asked for.
    older = copy.deepcopy(views); older['entities'][0]['actions'] = [a for a in older['entities'][0]['actions'] if a['id'] != 'change']
    mock.STAGE_MAX_BYTES = 15 * 1024 * 1024  # As HMCards; the demo's own limit is smaller than a photo.
    mock.DEMO_CONTRACT.update(contract='2.30', app='hmcards', name='HMCards', entities=['scan', 'match', 'card', 'child'], views='api/hm/views',
                              ingest={'url': 'api/v1/ingest', 'accepts': ['application/pdf'], 'hints': ['card'], 'into': ['card']},
                              sync={'url': 'api/hm/sync', 'kinds': ['card', 'child'], 'stage': 'api/v1/stage'})
    state = {'scans': [], 'count': 0, 'rev': 2, 'only': None, 'older': False, 'certain': False, 'several': False,
             'rows': {f'hm://hmcards/child/{n}': (n, {'id': str(n), 'name': name, 'cards': 0, 'order': n}) for n, name in enumerate(['Invented Anna', 'Invented Ben'], 1)}, 'photos': [], 'mutex': threading.RLock()}
    def picture(n): return {'thumb': f'api/hm/picture/{n}.png', 'picture': f'api/hm/picture/{n}.png'}
    def match(scan, n, title): return {'id': f'{scan}-{n}', 'title': title, 'line': f'Invented set · {n}/99', 'alongside': 'Invented Karte' if n == 1 else None,
                                       'language': 'German', 'scan': 'hm://hmcards/scan/' + scan, **picture(n)}
    def rows(kind): return [i for u, (_, i) in state['rows'].items() if f'/{kind}/' in u]
    def scan_of(id_): return next((s for s in state['scans'] if s['id'] == id_), None)
    originals = {m: getattr(mock.H, 'do_' + m) for m in ['GET', 'POST', 'PATCH', 'DELETE']}

    def result(scan, n, language, variant):
        scan.update(picture(n), state='confirmed', title={1: 'Invented Fox', 2: 'Invented Fox star'}[n], message='Not in a collection yet.', set='Invented set', number=f'{n}/99', language=language, variant=variant,
                    variants=['normal', 'reverse holo'], value='€14.50' if variant == 'reverse holo' else '€12.30', value_note='An invented note.', description='An invented fox with three tails.', types='Fire', height='0.6 m')
        return scan

    def handle(handler, method):
        url = urlsplit(handler.path); q = {k: v[0] for k, v in parse_qs(url.query).items()}
        if method == 'GET' and url.path == '/_hmc/api/apps':
            if not handler.identity(): return handler.send(401, {'error': 'unauthenticated'})
            return handler.send(200, {'apps': [{'app': 'hmcards', 'name': 'HMCards', 'base_path': '/demo'}], 'contract': '2.30', 'home': []})
        if not url.path.startswith('/demo/api/hm/'): return originals[method](handler)
        if not handler.identity(): return handler.send(401, {'error': 'unauthenticated'})
        parts = url.path[len('/demo/api/hm/'):].split('/')
        with state['mutex']: return answer(handler, method, parts, q)

    def answer(handler, method, parts, q):
        if method == 'GET':
            if parts == ['views']: return handler.send(200, older if state['older'] else views)
            if parts[0] == 'picture': return handler.send(200, picture_bytes(int(parts[1].split('.')[0])), 'image/png')
            if parts == ['scans'] and state['several']:       # one value comes only after the list was read once
                shown = copy.deepcopy(state['scans']); late = next((s for s in state['scans'] if s['state'] == 'matches'), None)
                if late: result(late, 2, 'German', 'normal')
                return handler.send(200, {'items': shown[::-1], 'next': None})
            if parts == ['scans']: return handler.send(200, {'items': list(reversed(state['scans'])), 'next': None})
            if parts[0] == 'scans' and scan_of(parts[1]): return handler.send(200, scan_of(parts[1]))
            if parts == ['matches']:
                requests.append({'kind': 'cardMatches', 'scan': q.get('scan'), 'q': q.get('q')}); scan = q['scan']
                return handler.send(200, {'items': [match(scan, 9, 'Invented Otter')] if q.get('q') else
                    [match(scan, 1, 'Invented Fox'), match(scan, 2, 'Invented Fox star'), match(scan, 3, 'Invented Wolf')], 'next': None})
            if parts == ['children']: return handler.send(200, {'items': [{'id': i['id'], 'title': i['name']} for i in rows('child') if state['only'] in (None, i['id'])]})
            if parts == ['cards']:
                return handler.send(200, {'items': [i for i in rows('card') if q.get('child') is None or 'hm://hmcards/child/' + q['child'] in i['child']], 'next': None})
            if parts == ['items', 'child']: return handler.send(200, {'items': rows('child'), 'next': None})
            if parts[0] == 'cards' and f'hm://hmcards/card/{parts[1]}' in state['rows']: return handler.send(200, state['rows'][f'hm://hmcards/card/{parts[1]}'][1])
            if parts == ['sync']:
                changes = [{'uri': u, 'rev': r, 'item': i, 'resources': []} for u, (r, i) in state['rows'].items() if r > int(q.get('since', 0))
                           and (state['only'] is None or not u.startswith('hm://hmcards/child/') or i['id'] == state['only'])]
                return handler.send(200, {'as_of': state['rev'], 'scope': 'cards', 'next': None, 'changes': changes})
        else:
            raw = handler.rfile.read(int(handler.headers.get('Content-Length') or 0)); body = json.loads(raw or b'{}')
            requests.append({'kind': 'cardWrite', 'method': method, 'path': '/'.join(parts), 'body': {k: v for k, v in body.items() if k != 'photo'}})
            if method == 'POST' and parts == ['items', 'scan']:
                held = mock.STAGES.get(('alice', body.get('photo')))
                if held is None or not {'photo'} <= set(body) <= {'photo', 'place'}: return handler.send(400, {'error': 'No such staged photo'})
                state['photos'].append(held); state['count'] += 1; again = state['count'] == 1
                fresh = {'id': f"s{state['count']}", 'at': f"2026-12-24T10:00:0{state['count']}Z", 'title': 'Card', 'state': 'retake' if again else 'unsure',
                         'place': dict(zip(['lat', 'lon'], map(float, body['place'].split(',')))) if 'place' in body else None,
                         'message': 'The invented photo is too dark.' if again else 'Invented lead: check the number.'}
                if state['several']:
                    made = []
                    for n, kind in enumerate([1, 0, 1, 2, 1], 1):
                        one = {**fresh, 'id': f'p{n}', 'title': {0: 'Invented Wolf', 1: 'Invented Fox', 2: 'Invented Fox star'}[kind], 'together': 'p', **picture(n)}
                        if kind == 1: result(one, 1, 'German', 'normal')
                        if kind == 2: one['state'] = 'matches'
                        made.append(one)
                    state['scans'] += made[::-1]; return handler.send(201, made[0])
                if state['certain']: result(fresh, 1, 'German', 'normal')
                state['scans'].append(fresh); return handler.send(201, fresh)
            if method == 'POST' and parts[:2] == ['items', 'match']:
                id_, n = parts[2].split('-')
                if set(body) != ({'language', 'variant'} if state['older'] else set()): return handler.send(400, {'error': 'Unexpected choice'})
                return handler.send(200, result(scan_of(id_), int(n), body.get('language', 'German'), body.get('variant', 'normal')))
            if method == 'PATCH' and parts[:2] == ['items', 'scan'] and scan_of(parts[2]):
                scan = scan_of(parts[2])
                if scan['state'] != 'confirmed' or not body or set(body) - {'language', 'variant'}: return handler.send(409, {'error': 'Nothing to change'})
                return handler.send(200, result(scan, int(scan['number'].split('/')[0]), body.get('language', scan['language']), body.get('variant', scan['variant'])))
            if method == 'POST' and parts[:2] == ['items', 'collect']:
                scan = scan_of(parts[2]); state['rev'] += 1; scan.update(state='saved', card='hm://hmcards/card/7', message='In a collection.')
                saved = {'id': '7', 'title': scan['title'], 'line': 'Invented set · 2/99', 'child': ['hm://hmcards/child/' + body['child']], **picture(2), 'set': scan['set'], 'number': scan['number'], 'value': scan['value'], 'place': scan['place']}
                state['rows']['hm://hmcards/card/7'] = (state['rev'], saved); return handler.send(200, scan)
            if method == 'DELETE' and parts[:2] == ['items', 'scan'] and scan_of(parts[2]):
                state['scans'].remove(scan_of(parts[2])); return handler.send(204)
        requests.append({'kind': 'fixtureError', 'error': 'Unknown cards route', 'frames': [method + ' ' + handler.path]}); return handler.send(404, {'error': 'Unknown fixture route'})
    for m in originals: setattr(mock.H, 'do_' + m, lambda handler, m=m: handle(handler, m))
    return state
