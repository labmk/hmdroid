"""An invented widget feed with every template a widget draws, and an invented album as wallpaper source."""
import datetime, json, struct, threading, zlib
from urllib.parse import urlsplit, parse_qs


def picture(width, height, colour):
    def chunk(kind, value): return struct.pack('!I', len(value)) + kind + value + struct.pack('!I', zlib.crc32(kind + value))
    return b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('!IIBBBBB', width, height, 8, 2, 0, 0, 0)) + chunk(b'IDAT', zlib.compress((b'\0' + bytes(colour) * width) * height)) + chunk(b'IEND', b'')


def configure(mock, root, requests):
    state = {'stale': False, 'private': False, 'rotation': 0, 'mutex': threading.RLock()}
    zone = datetime.datetime.now().astimezone().tzinfo
    def feed(sub, surface, now=None):
        moment = datetime.datetime.now(zone); requests.append({'kind': 'widgetRead', 'surface': surface})
        midnight = moment.replace(hour=0, minute=0, second=0, microsecond=0); at = lambda value: value.isoformat(timespec='seconds')
        def card(id, title, template, role, data, **more): return {'id': id, 'app': 'demo', 'title': {'en': title}, 'template': template, 'role': role, 'data': data, 'sensitivity': 'personal', 'refresh': 3600, **more}
        cards = [{'id': 'hmc.badges', 'app': None, 'title': {'en': 'Waiting for you'}, 'template': 'stat', 'data': {'value': '1'}, 'sensitivity': 'personal', 'refresh': 900},
                 card('today', 'Today', 'list', 'agenda', {'rows': [{'text': 'Invented all-day fair', 'sub': 'Old Town', 'at': at(midnight), 'uri': 'hm://demo/note/n1'},
                                                                    {'text': 'Invented breakfast tomorrow', 'at': at(midnight + datetime.timedelta(days=1, hours=9))}]}),
                 card('trip', 'Next trip', 'stat', 'trip', {'value': '4', 'note': 'Invented Lisbon'}, uri='hm://demo/trip/t1', starts=at(midnight + datetime.timedelta(days=4, hours=8))),
                 card('picture', 'Favourite', 'image', 'photo', {'image': 'widget.png'}),
                 card('headlines', 'Now', 'list', 'news', {'rows': [{'text': f'Invented headline {n}', 'uri': 'hm://demo/note/n1'} for n in range(1, 4)]}),
                 card('harbour', 'Harbour', 'list', 'news', {'rows': [{'text': 'Invented harbour headline'}]}),
                 card('broken', 'Unknown template', 'hologram', 'news', {})]
        if state['private']:
            for c in cards:
                if c.get('role') == 'trip': c.update(masked=True, data={}); c.pop('starts')
        return {'as_of': at(moment), 'surface': surface, 'cards': cards, 'apps': [{'app': 'demo', 'state': 'stale' if state['stale'] else 'ok', 'as_of': at(moment)}]}
    mock.hmc_widgets = feed
    original = mock.H.do_GET
    def do_GET(handler):
        url = urlsplit(handler.path); q = {k: v[0] for k, v in parse_qs(url.query).items()}
        if url.path not in ('/_hmc/api/wallpaper/sources', '/_hmc/api/wallpaper', '/demo/widget.png'): return original(handler)
        if not handler.identity(): return handler.send(401, {'error': 'unauthenticated'})
        if url.path.endswith('/sources'): return handler.send(200, {'sources': [{'app': 'demo', 'id': 'winter', 'title': {'en': 'Invented winter album'}}], 'chosen': None})
        width, height = int(q['w']), int(q['h'])
        if url.path == '/demo/widget.png':
            requests.append({'kind': 'widgetPicture', 'w': width, 'h': height}); return handler.send(200, picture(width, height, (70, 130, 180)), 'image/png')
        state['rotation'] += 1; requests.append({'kind': 'wallpaperRead', 'w': width, 'h': height, 'source': q.get('source')})
        return handler.send(200, picture(width, height, (40, 90 + state['rotation'] * 30, 120)), 'image/png')
    mock.H.do_GET = do_GET
    return state
