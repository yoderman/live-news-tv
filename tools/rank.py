"""Builds the app's channel list from the link list and the test results.
Links that played are ordered by: checked source, picture quality, source type, start time."""
import json, os, re
D = os.path.dirname(os.path.abspath(__file__)); R = os.path.join(D, '..')
res = json.load(open(D + '/results-vpn-off.json'))
src = {c['name']: c['links'] for c in json.load(open(R + '/linktest/src/main/assets/channels.json'))}
KIND = {'broadcaster': 0, 'partner': 1, 'unverified': 2}
WRONG = re.compile(r'fox2sanfranciscoktvu|fox35orlandowofl|amg00488c4-vizio|cnatvlive')  # other stations under the wrong name
META = [
 ('U.S.', [('ABC News Live','ABC’s free news channel'),('CBS News 24/7','CBS’s free news channel'),('NBC News NOW','NBC’s free news channel'),('LiveNOW from FOX','Live events from Fox stations'),('Scripps News','National news from E.W. Scripps'),('CNN Headlines','CNN’s free channel'),('Reuters TV','News agency video'),('USA TODAY','The newspaper’s free channel'),('TODAY All Day','From NBC’s morning show')]),
 ('World', [('Al Jazeera English','Funded by the state of Qatar'),('BBC News','UK public broadcaster'),('CBC News Network','Canada’s public broadcaster'),('DW English','Germany’s public international broadcaster'),('Euronews English','European news'),('France 24','France’s public international broadcaster'),('NHK World-Japan','Japan’s public international broadcaster'),('TRT World','Turkey’s state broadcaster'),('ABC Australia','Australia’s public broadcaster'),('Arirang TV','South Korea’s international broadcaster'),('Africanews English','African news from Euronews'),('Africa 24 English','African news'),('News Central','African news from Nigeria'),('Al Arabiya English','Saudi-owned news channel'),('i24NEWS English World','Israeli news channel'),('CGTN','China’s state broadcaster'),('CNA','News from Singapore'),('GB News','British news and opinion channel'),('India Today','Indian news channel'),('NDTV 24x7','Indian news channel'),('News9Live','Indian news channel'),('WION','Indian world news channel'),('ticker News','Australian news and business'),('UN Web TV','United Nations events')]),
 ('Business', [('Bloomberg TV','Markets and business'),('Bloomberg Originals','Business documentaries'),('CNBC UK','CNBC’s free UK feed'),('Cheddar News','Business and culture')]),
 ('Weather', [('FOX Weather','National weather'),('WeatherNation','National weather'),('AccuWeather NOW','National weather')]),
 ('Opinion', [(n, 'News and opinion') for n in ('Blaze Live','Free Speech TV','Newsmax 2','Newsmax TV','NTD TV English','OAN Plus','Real America\'s Voice','Salem News Channel','The First TV','The Young Turks')]),
]
NICE = {'Reuters TV':'Reuters','Euronews English':'Euronews','CBC News Network':'CBC News','Africanews English':'Africanews','i24NEWS English World':'i24NEWS','NTD TV English':'NTD TV'}
HOST = [('roku','Roku'),('uplynk','Uplynk'),('amagi','Amagi'),('pbs.org','PBS'),('bloomberg.com','Bloomberg')]
out = []
for group, chans in META:
    for name, about in chans:
        good = []
        for l in src[name]:
            r = res.get(l['url'], {})
            if not r.get('off', {}).get('ok') or WRONG.search(l['url']) or r['channel'] != name: continue
            o = r['off']; good.append(((l['kind'] == 'unverified', -min(o['height'], 1080), KIND[l['kind']], o['ms']), l, o['height']))
        good.sort(key=lambda g: g[0])
        links, used = [], {}
        for _, l, h in good:
            s = l['source']
            if s == 'Free-TV list': s = re.sub(r'https?://([^/:]+).*', r'\1', l['url'])
            for k, v in HOST:
                if k in s: s = v
            if l['kind'] == 'unverified': s = 'Unverified'
            elif '.' in s: s = {'broadcaster': 'Official', 'partner': 'Partner'}[l['kind']]
            used[s] = used.get(s, 0) + 1
            x = dict(url=l['url'], name=s + (f' {used[s]}' if used[s] > 1 else ''), height=h)
            if l.get('headers'): x['headers'] = l['headers']
            links.append(x)
        assert links, name
        out.append(dict(name=NICE.get(name, name), group=group, about=about, links=links))
json.dump(dict(version=1, channels=out), open(R + '/app/src/main/assets/channels.json', 'w'), ensure_ascii=False, indent=1)
print(len(out), 'channels', sum(len(c['links']) for c in out), 'links')
for c in out[:12]: print(c['name'], [l['name'] for l in c['links']][:5])
