"""HMFin with invented accounts: its Accounts and Investments routes, the lists beside them, every request and write recorded.
The person `bob` meets an HMFin from before 2.34.0, which has the lists alone."""
import copy, datetime as dt, json, time
from urllib.parse import parse_qs, urlsplit

TODAY = dt.date.today()

def word(en, de=None): return {'en': en, 'de': de or en}
def field(key, type_, role=None, **more): return {'key': key, 'type': type_, 'label': word(key.capitalize()), **({'role': role} if role else {}), **more}
def entity(kind, title, path, fields, filters=(), actions=()):
    return {'kind': kind, 'title': title, 'icon': 'document', 'list': {'path': path, 'page': 'cursor', 'filters': [{'key': k} for k in filters]},
            'detail': {'path': path + '/{id}'}, 'fields': fields, 'layouts': ['list'], 'actions': list(actions)}
# The shape of hmfin/views.py.
VIEWS = {'schema': 'hm-views/1', 'entities': [
    entity('month', word('Months', 'Monate'), 'api/hm/months', [field('title', 'text', 'title'), field('in', 'number'), field('out', 'number')]),
    entity('txn', word('Bookings', 'Buchungen'), 'api/hm/bookings', [field('title', 'text', 'title'), field('purpose', 'text', 'subtitle'), field('date', 'date', 'date'),
           field('amount', 'number'), field('currency', 'text'), field('category', 'text'), field('group', 'enum', choices=['home', 'taxes', 'other']),
           field('way', 'enum', choices=['in', 'out']), field('month', 'ref', of='month')], ['month', 'way', 'group'],
           [{'id': 'category', 'method': 'PATCH', 'path': 'api/hm/items/txn/{id}', 'label': word('Change category', 'Kategorie ändern'),
             'form': [{'key': 'category', 'type': 'enum', 'label': 'Category', 'choices': ['Rent', 'Income tax']}]}]),
    entity('document', word('Documents', 'Dokumente'), 'api/hm/documents', [field('title', 'text', 'title'), field('type', 'enum', 'subtitle', choices=['statement', 'invoice']),
           field('date', 'date', 'date'), field('state', 'enum', choices=['accepted', 'discarded', 'proposed'])], ['state', 'type']),
    entity('watch', word('Watch', 'Beobachtet'), 'api/hm/watch', [field('title', 'text', 'title'), field('published', 'datetime', 'date'), field('summary', 'text')])]}
MONTHS = [{'id': '2026-12', 'title': 'December 2026', 'in': 4200.0, 'out': 3100.5}]
DOCS = [{'id': str(n), 'title': f'Invented paper {n}', 'type': 'statement', 'date': '2026-11-30', 'state': 'discarded' if n == 2 else 'accepted'} for n in range(1, 11)]
WATCH = [{'id': '5', 'title': 'Invented rule about savings', 'published': '2026-12-01T09:00:00Z', 'summary': 'Nothing changes.'}]
CHIPS = {'api/trends/accounts': [(1, 'Bank ..12', 'bank', True, True), (2, 'Spar ..34', 'bank', True, True), (3, 'Card ..56', 'bank', True, False), (4, 'Empty ..78', 'bank', False, True)],
         'api/invest/accounts': [(7, 'Depot ..90', 'depot', None, True), (8, 'Plan ..11', 'depot', None, True)]}
def add(m, n): k = m.year * 12 + m.month - 1 + n; return dt.date(k // 12, k % 12 + 1, 1)
def span(lo, hi):
    m = lo.replace(day=1)
    while m <= hi: yield m; m = add(m, 1)
def flow(m, a): k = m.year * 12 + m.month; return 100000 * a + (k * 37 % 11) * 9000, -(70000 * a + (k * 53 % 13) * 8000)

def series(name, lo, hi, only):
    lines = []
    if name in ('balance', 'value'):
        for a in only:
            points, level = [[lo.isoformat(), 150000 * a]], 150000 * a
            for m in span(lo, hi):
                for day, share in ((9, 1), (24, -1)):
                    at = m.replace(day=day); level += share * (40000 + (m.month * 7 + a * 5) % 9 * 12000) + (4000 if name == 'value' else 0)
                    if lo < at <= hi: points.append([at.isoformat(), level])
            gap = add(hi.replace(day=1), -5)
            lines.append({'key': f'Invented {a}', 'name': 'from the server', 'account': a, 'currency': 'EUR', 'points': points,
                          'gaps': [[gap.isoformat(), add(gap, 1).isoformat()]] if a in (1, 7) and gap > lo else []})
        lines.append({'key': 'Dollars', 'account': 99, 'currency': 'USD', 'points': [[lo.isoformat(), 987654321]], 'gaps': []})
    elif only:
        months = list(span(lo, hi))
        if name == 'cashflow':
            for i, key in enumerate(('in', 'out')): lines.append({'key': key, 'currency': 'EUR', 'points': [[f'{m:%Y-%m}', sum(flow(m, a)[i] for a in only)] for m in months]})
        else:
            for key, title, cents in (('taxes', 'Invented taxes', 41000), ('home', 'Invented home', 90000), ('other', 'Everything else', 7000)):
                lines.append({'key': key, 'name': title, 'currency': 'EUR', 'points': [[f'{m:%Y-%m}', -cents] for m in months]})
    return {'series': name, 'grain': 'day', 'from': lo.isoformat(), 'to': hi.isoformat(), 'lines': lines}

def portfolio(w, only):
    price = w['price']; value = 125000 * price // 1000000
    holding = {'account_id': 7, 'account': 'Invented Depot', 'security': 1, 'isin': 'US0378331005', 'name': 'Invented World', 'currency': 'EUR', 'quantity_micro': 12500000, 'quantity': '12.5',
               'cost_cents': 125000, 'price_e4': price, 'price_on': '2026-12-23', 'price_source': 'exchange', 'value_cents': value, 'unrealised_cents': value - 125000}
    bare = {**holding, 'account_id': 8, 'account': 'Invented Plan', 'security': 2, 'isin': None, 'name': 'Invented Works', 'quantity_micro': 3000000, 'price_e4': None, 'price_on': None, 'price_source': None, 'value_cents': None, 'unrealised_cents': None}
    sold = {**holding, 'security': 3, 'name': 'Invented Sold', 'quantity_micro': 0}
    held = [h for h in (holding, bare, sold) if h['account_id'] in only]
    return {'holdings': held, 'years': [{'year': '2026', 'currency': 'EUR', 'realised': -5000, 'dividends': 1234, 'interest': 100, 'fees': 0, 'tax': 325}],
            'value_cents': value if 7 in only else 0, 'cost_cents': 125000 if 7 in only else 0, 'unpriced': ['Invented Works'] if 8 in only else [],
            'awards': [{'name': 'Invented Works', 'account_id': 8, 'account': 'Invented Plan', 'quantity_micro': 20000000, 'vests_on': '2027-03-01', 'value_cents': 240000}] if 8 in only else [],
            'statements': [{'document_id': 3, 'account_id': 7, 'account': 'Invented Depot', 'security': 1, 'name': 'Invented World', 'from': '2026-07-01', 'to': '2026-09-30', 'opening_micro': 12500000,
                            'in_micro': 0, 'out_micro': 0, 'closing_micro': 13500000, 'ok': False}] if 7 in only else []}


def configure(mock, requests):
    state = {'refuse': False, 'moved': set(), 'rev': 1, 'fetch': 0, 'price': 1052500,
             'chips': {p: [{'id': i, 'short': s, 'name': 'Invented ' + s, 'role': 'spending', 'currency': 'EUR', 'kind': k, 'shown': on, **({} if b is None else {'bookings': b})}
                           for i, s, k, b, on in rows] for p, rows in CHIPS.items()},
             'trades': [{'id': 1, 'kind': 'buy', 'name': 'Invented World', 'isin': 'US0378331005', 'on_date': '2026-03-02', 'quantity_micro': 12500000, 'amount_cents': 125000, 'document_id': 3},
                        {'id': 2, 'kind': 'dividend', 'name': 'Invented World', 'isin': 'US0378331005', 'on_date': '2026-06-02', 'quantity_micro': 0, 'amount_cents': 1234, 'document_id': None}]}
    w = state
    mock.DEMO_VIEWS.clear(); mock.DEMO_VIEWS.update(copy.deepcopy(VIEWS)); mock.DEMO_PATHS.clear()
    mock.DEMO_CONTRACT.update(contract='2.30', app='hmfin', name='HMFin', entities=['month', 'txn', 'document', 'watch'], views='api/hm/views',
                              ingest={'url': 'api/v1/ingest', 'accepts': ['application/pdf'], 'hints': ['statement']},
                              sync={'url': 'api/hm/sync', 'kinds': ['month', 'document', 'watch']})
    originals = {m: getattr(mock.H, 'do_' + m, None) for m in ['GET', 'POST', 'PUT', 'PATCH', 'DELETE']}

    def handle(handler, method):
        url = urlsplit(handler.path); q = {k: v[0] for k, v in parse_qs(url.query, keep_blank_values=True).items()}
        if method == 'GET' and url.path == '/_hmc/api/apps':
            if not handler.identity(): return handler.send(401, {'error': 'unauthenticated'})
            return handler.send(200, {'apps': [{'app': 'hmfin', 'name': 'HMFin', 'base_path': '/demo'}], 'contract': '2.30', 'home': []})
        path = url.path.removeprefix('/demo/')
        if path == url.path or not path.startswith('api/') or path.startswith('api/v1/'): return originals[method](handler)
        who = handler.identity()
        if not who: return handler.send(401, {'error': 'unauthenticated'})
        if path == 'api/hm/views': return handler.send(200, VIEWS)
        user = who['sub']; parts = path.split('/')
        only = [int(x) for x in q['accounts'].split(',') if x] if 'accounts' in q else None
        rows = {'api/hm/months': MONTHS, 'api/hm/documents': DOCS, 'api/hm/watch': WATCH}
        if path == 'api/hm/sync':
            changes = [] if int(q.get('since', 0)) >= state['rev'] else [{'uri': f'hm://hmfin/{k}/{i["id"]}', 'rev': 1, 'item': i, 'resources': []} for k, p in [('month', MONTHS), ('document', DOCS), ('watch', WATCH)] for i in p]
            return handler.send(200, {'as_of': state['rev'], 'scope': 'finance', 'next': None, 'changes': changes})
        if method == 'GET': requests.append({'kind': 'finance', 'user': user, 'path': path, 'query': q})
        else: body = json.loads(handler.raw_body() or b'{}'); requests.append({'kind': 'financeWrite', 'user': user, 'method': method, 'path': path, 'body': body})
        if method == 'GET' and path in rows: return handler.send(200, {'items': rows[path], 'next': None})
        if method == 'GET' and '/'.join(parts[:-1]) in rows:
            item = next((i for i in rows['/'.join(parts[:-1])] if i['id'] == parts[-1]), None)
            return handler.send(200, item) if item else handler.send(404, {'error': 'gone'})
        if user == 'bob': return handler.send(404, {'error': 'Not Found'})
        if path in CHIPS: return handler.send(200, {'accounts': w['chips'][path], 'since': 2015})
        if method == 'PUT' and '/'.join(parts[:-1]) in CHIPS:
            if state['refuse']: return handler.send(409, {'error': 'Invented refusal: try later'})
            chip = next(c for c in w['chips']['/'.join(parts[:-1])] if c['id'] == int(parts[-1])); chip['shown'] = body['shown']; return handler.send(200, chip)
        if parts[:2] == ['api', 'series'] and only is not None: return handler.send(200, series(parts[2], dt.date.fromisoformat(q['from']), dt.date.fromisoformat(q['to']), only))
        if path == 'api/attention': return handler.send(200, {'items': [{'id': 'reminder:1', 'text': 'Invented reminder: check the plan', 'url': None},
            {'id': 'short:1', 'text': 'Invented World: a buy is missing', 'url': 'portfolio#statements'}]})
        if path == 'api/trends/completeness':
            months = {f'{m:%Y-%m}': 'gap' if n in (1, 6) else 'ok' for n, m in enumerate(span(dt.date(TODAY.year - 2, 6, 1), TODAY))}
            return handler.send(200, {'missing': 2, 'accounts': [{'id': 1, 'short': 'Bank ..12', 'label': 'Invented', 'role': 'spending', 'years': [TODAY.year - 2, TODAY.year - 1, TODAY.year], 'months': months}]})
        if path == 'api/accounts': return handler.send(200, {'accounts': [{'id': 1, 'short': 'Bank ..12', 'name': 'Invented bank', 'kind': 'bank'}, {'id': 7, 'short': 'Depot ..90', 'name': 'Invented Depot', 'kind': 'depot'}, {'id': 8, 'short': 'Plan ..11', 'name': 'Invented Plan', 'kind': 'depot'}]})
        if path == 'api/portfolio/securities': return handler.send(200, {'securities': [{'id': 1, 'isin': 'US0378331005', 'name': 'Invented World', 'currency': 'EUR'}, {'id': 2, 'isin': None, 'name': 'Invented Works', 'currency': 'EUR'}]})
        if path == 'api/hm/bookings' and only is not None:
            sign = 1 if q['way'] == 'in' else -1; start = int(q.get('after', 0))
            items = [{'id': str(n), 'title': f'Invented booking {n}', 'purpose': 'Invented purpose', 'date': q['to'] + '-05', 'amount': sign * (10 + n), 'currency': 'EUR'} for n in range(start + 1, start + 21) if not (q.get('group') == 'home' and str(n) in state['moved'])]
            return handler.send(200, {'items': items, 'next': '20' if not start else None})
        if method == 'PATCH' and parts[:4] == ['api', 'hm', 'items', 'txn']: state['moved'].add(parts[4]); parts = ['api', 'hm', 'bookings', parts[4]]; method = 'GET'
        if method == 'GET' and parts[:3] == ['api', 'hm', 'bookings']: return handler.send(200, {'category': 'Income tax' if parts[3] in state['moved'] else 'Rent', 'id': parts[3], 'title': 'Invented booking ' + parts[3], 'amount': 11, 'currency': 'EUR', 'date': '2026-12-05'})
        if path == 'api/portfolio' and only is not None: return handler.send(200, portfolio(w, only))
        if path == 'api/portfolio/trades' and method == 'GET' and only is not None: return handler.send(200, {'trades': w['trades']})
        if path == 'api/portfolio/trades' and method == 'POST':
            w['trades'].insert(0, {'id': 9, 'name': body.get('name', ''), 'kind': body['kind'], 'on_date': body['on_date'], 'quantity_micro': int(float(body['quantity']) * 1e6), 'amount_cents': body['amount_cents'], 'document_id': None})
            return handler.send(201, {'id': 9})
        if method == 'DELETE' and parts[:3] == ['api', 'portfolio', 'trades']: w['trades'] = [t for t in w['trades'] if t['id'] != int(parts[3])]; return handler.send(204)
        if path == 'api/portfolio/prices' and method == 'POST': w['price'] = round(float(body['price']) * 10000); return handler.send(201, {})
        if path == 'api/portfolio/prices/fetch':
            w['fetch'] = 1 if method == 'POST' else w['fetch'] + 1
            running = method == 'POST' or w['fetch'] == 2
            return handler.send(202 if method == 'POST' else 200, {'running': running, 'last': None if running or w['fetch'] < 2 else {'at': time.time(), 'held': 2, 'priced': [{'on_date': '2026-12-23'}], 'venues': [{'venue': 'Invented exchange', 'error': 'timeout'}]}})
        requests.append({'kind': 'fixtureError', 'error': method + ' ' + handler.path}); return handler.send(404, {'error': 'Unknown fixture route'})
    for m in originals: setattr(mock.H, 'do_' + m, lambda handler, m=m: handle(handler, m))
    return state
