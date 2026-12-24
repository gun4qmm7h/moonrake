import json,math
from lib import page,R
I={'Print':'<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3 2"/>','Move':'<path d="M12 3v18M3 12h18M9 6l3-3 3 3M9 18l3 3 3-3M6 9l-3 3 3 3M18 9l3 3-3 3"/>','Files':'<path d="M6 3h8l5 5v13H6zM14 3v5h5"/>','Macros':'<path d="M13 3 5 14h6l-1 7 8-11h-6z"/>','Console':'<path d="M4 6l6 6-6 6M13 18h7"/>','stop':'<path d="M8.3 3h7.4L21 8.3v7.4L15.7 21H8.3L3 15.7V8.3zM12 8v5M12 16v.1"/>','pause':'<path d="M8 5v14M16 5v14"/>','x':'<path d="M6 6l12 12M18 6 6 18"/>','cam':'<path d="M3 7h12v10H3zM15 11l6-3v8l-6-3"/>'}
def ic(n,s=24): return f'<svg aria-hidden="true" width="{s}" height="{s}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round">{I[n]}</svg>'
def nav(on,off,bg='none'):
    return f'<nav style="display: flex; padding: 6px 12px 22px; background: {bg}">'+''.join(f'<button aria-label="{n}" style="flex: 1; min-height: 48px; background: none; color: {on if n=="Print" else off}; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 4px; font-size: 12px">{ic(n)}<span>{n}</span></button>' for n in ('Print','Move','Files','Macros','Console'))+'</nav>'
def head(title,mut,red='#ff8a7a'):
    return f'<header style="display: flex; justify-content: space-between; align-items: center"><h1 style="margin: 0; font-size: 16px; font-weight: 500; color: {mut}">{title}</h1><button aria-label="Emergency stop" style="width: 48px; height: 48px; margin-right: -12px; background: none; color: {red}; display: flex; align-items: center; justify-content: center">{ic("stop",26)}</button></header>'
def acts(pbg,pfg,cbg,cfg,r,extra=''):
    b=f'min-height: 58px; border-radius: {r}px; font-size: 17px; font-weight: 500; display: flex; align-items: center; justify-content: center; gap: 10px'
    return f'<div style="display: flex; gap: 10px; {extra}"><button style="flex: 2; background: {pbg}; color: {pfg}; {b}">{ic("pause",20)}Pause</button><button style="flex: 1; background: {cbg}; color: {cfg}; {b}">Cancel</button></div>'
M='flex: 1; min-height: 0; padding: 40px 24px 10px; display: flex; flex-direction: column'
SM=[('Fan','89%'),('Speed','100%'),('Flow','100%'),('Z offset','−0.05')]
def small(mut,fs=18): return '<div style="display: flex; justify-content: space-between">'+''.join(f'<button style="background: none; min-height: 52px; text-align: left; display: flex; flex-direction: column; justify-content: center; gap: 3px"><span style="font-size: {fs}px; font-weight: 500">{v}</span><span style="font-size: 13px; color: {mut}">{k}</span></button>' for k,v in SM)+'</div>'

# A Ember: single ring
C=2*math.pi*140
page('Ember.dc.html','Ember','family=Outfit:wght@300;400;500',"'Outfit', sans-serif",'#000000','#f3efe8',f'''<main style="{M}; justify-content: space-between">{head('bracket_v4','#a39e96')}
<svg width="300" height="300" viewBox="0 0 300 300" role="img" aria-label="92 percent done, 7 minutes left" style="align-self: center"><g fill="none" stroke-width="4" stroke-linecap="round" transform="rotate(-90 150 150)"><circle cx="150" cy="150" r="140" stroke="#26231f"/><circle cx="150" cy="150" r="140" stroke="#ffb35c" stroke-dasharray="{C*.92:.1f} 1000"/></g><g text-anchor="middle"><text x="150" y="168" font-size="92" font-weight="300" fill="#f3efe8">92</text><text x="150" y="204" font-size="17" fill="#a39e96">7 min left</text></g></svg>
<div style="display: flex">{''.join(f'<button style="flex: 1; background: none; min-height: 84px; display: flex; flex-direction: column; align-items: center; gap: 4px"><span style="font-size: 44px; line-height: 1; font-weight: 300">{v}°</span><span style="font-size: 15px; color: #a39e96">{k}</span></button>' for k,v in (('Nozzle',210),('Bed',60)))}</div>
{small('#a39e96')}
{acts('#ffb35c','#1d1204','#1b1916','#f3efe8',29)}</main>'''+nav('#ffb35c','#a39e96'))

# B Dusk: type and hairlines
def bar(k,v,mx): return f'<button style="background: none; text-align: left; display: flex; flex-direction: column; gap: 12px; padding: 6px 0"><span style="display: flex; justify-content: space-between; align-items: baseline; width: 100%"><span style="font-size: 16px; color: #aeb0ba">{k}</span><span style="font-size: 28px">{v}°</span></span><span style="display: block; width: 100%; height: 2px; background: #30323c"><span style="display: block; width: {v/mx*100:.0f}%; height: 2px; background: #e58f7b"></span></span></button>'
page('Dusk.dc.html','Dusk','family=Hanken+Grotesk:wght@300;400;500',"'Hanken Grotesk', sans-serif",'#14151a','#eceaf0',f'''<main style="{M}; justify-content: space-between">{head('bracket_v4','#aeb0ba')}
<div style="display: flex; flex-direction: column; gap: 20px"><div style="font-size: 88px; line-height: 0.95; font-weight: 300; letter-spacing: -4px">7 min</div><div style="font-size: 18px; color: #aeb0ba">left, 92% printed</div><div style="height: 2px; background: #30323c"><div style="width: 92%; height: 2px; background: #eceaf0"></div></div></div>
<div style="display: flex; flex-direction: column; gap: 14px">{bar('Nozzle',210,260)}{bar('Bed',60,110)}</div>
{small('#aeb0ba')}
{acts('#eceaf0','#14151a','#22242c','#eceaf0',12)}</main>'''+nav('#e58f7b','#aeb0ba'))

# C Eclipse: moon phase is progress
r=130; f=.9227; e=r*(2*f-1)
page('Eclipse.dc.html','Eclipse','family=Figtree:wght@300;400;500',"'Figtree', sans-serif",'#07090d','#e9ecf2',f'''<main style="{M}; justify-content: space-between">{head('bracket_v4','#98a0ae')}
<svg width="276" height="276" viewBox="-138 -138 276 276" role="img" aria-label="Moon filling up as the print progresses, 92 percent" style="align-self: center"><circle r="{r}" fill="#12161d" stroke="#2a313d" stroke-width="1.5"/><path d="M0 -{r}A{r} {r} 0 0 1 0 {r}A{e:.1f} {r} 0 0 1 0 -{r}Z" fill="#dfe4ec"/><g fill="#cbd2dd"><circle cx="-42" cy="-62" r="22"/><circle cx="58" cy="-74" r="11"/><circle cx="78" cy="34" r="19"/><circle cx="-62" cy="58" r="13"/><circle cx="12" cy="92" r="16"/></g><text y="24" text-anchor="middle" font-size="72" font-weight="300" fill="#07090d">92%</text></svg>
<div style="text-align: center; font-size: 24px; font-weight: 300">7 min left</div>
<div style="display: flex; border-top: 1px solid #222934; border-bottom: 1px solid #222934">{''.join(f'<button style="flex: 1; min-height: 80px; background: none; display: flex; align-items: center; justify-content: center; gap: 12px"><span style="font-size: 34px; font-weight: 300">{v}°</span><span style="font-size: 15px; color: #98a0ae">{k}</span></button>' for k,v in (('Nozzle',210),('Bed',60)))}</div>
{small('#98a0ae')}
{acts('#dfe4ec','#07090d','#171c25','#e9ecf2',29)}</main>'''+nav('#e9ecf2','#98a0ae'))

# D Strata: progress as printed layers
N=40; lit=round(N*.9227)
lines=''.join(f'<path d="M{4+16*(math.sin(i/5.2)+1)*(.5+i/80):.1f} {238-i*6}H{338-16*(math.sin(i/5.2)+1)*(.5+i/80):.1f}" stroke="{"#a9c7a4" if i<lit else "#2a2f2a"}"/>' for i in range(N))
page('Strata.dc.html','Strata','family=Instrument+Sans:wght@400;500',"'Instrument Sans', sans-serif",'#0d0f0d','#edf0ea',f'''<main style="{M}; justify-content: space-between">{head('bracket_v4','#9ba39a')}
<div style="display: flex; justify-content: space-between; align-items: flex-end"><span style="font-size: 72px; line-height: 0.9; letter-spacing: -3px">92%</span><span style="font-size: 18px; color: #9ba39a">7 min left</span></div>
<svg width="342" height="242" viewBox="0 0 342 242" role="img" aria-label="Stack of layers, 92 percent printed" fill="none" stroke-width="2.5" stroke-linecap="round">{lines}</svg>
<div style="display: flex; gap: 10px">{''.join(f'<button style="flex: 1; min-height: 72px; border-radius: 14px; background: #171a17; padding: 0 16px; display: flex; align-items: center; justify-content: space-between"><span style="font-size: 15px; color: #9ba39a">{k}</span><span style="font-size: 28px">{v}°</span></button>' for k,v in (('Nozzle',210),('Bed',60)))}</div>
{small('#9ba39a')}
{acts('#a9c7a4','#0d150c','#171a17','#edf0ea',14)}</main>'''+nav('#a9c7a4','#9ba39a'))

# E Bench Noir: closest to the original
def g(k,v,mx):
    L=282.7
    return f'<button aria-label="Set {k} temperature" style="flex: 1; background: #17181b; border-radius: 24px; padding: 18px 0 16px; display: flex; flex-direction: column; align-items: center; gap: 4px"><svg width="132" height="118" viewBox="6 6 132 118" aria-hidden="true"><g fill="none" stroke-width="3.5" stroke-linecap="round" transform="rotate(135 72 72)"><circle cx="72" cy="72" r="60" stroke="#33353a" stroke-dasharray="{L} 400"/><circle cx="72" cy="72" r="60" stroke="#f0b45a" stroke-dasharray="{L*v/mx:.1f} 400"/></g><text x="72" y="85" text-anchor="middle" font-size="38" font-weight="400" fill="#f1efeb">{v}°</text></svg><span style="font-size: 15px; color: #a7a6a3">{k}</span></button>'
page('Noir.dc.html','Bench Noir','family=Barlow:wght@300;400;500',"'Barlow', sans-serif",'#0c0d0f','#f1efeb',f'''<main style="{M.replace('24px','16px')}; gap: 12px">{head('bracket_v4','#a7a6a3')}
<section style="background: #17181b; border-radius: 24px; padding: 20px; display: flex; flex-direction: column; gap: 18px"><div style="display: flex; justify-content: space-between; align-items: flex-end"><span style="font-size: 68px; line-height: 0.85; font-weight: 300">92%</span><span style="font-size: 17px; color: #a7a6a3">7 min left</span></div><div style="height: 4px; border-radius: 2px; background: #33353a"><div style="width: 92%; height: 4px; border-radius: 2px; background: #f0b45a"></div></div></section>
<div style="display: flex; gap: 12px">{g('Nozzle',210,260)}{g('Bed',60,110)}</div>
<section style="background: #17181b; border-radius: 24px; padding: 14px 20px">{small('#a7a6a3')}</section>
<button style="flex: 1; min-height: 72px; background: #17181b; border-radius: 24px; color: #a7a6a3; display: flex; align-items: center; justify-content: center; gap: 12px; font-size: 15px">{ic('cam')}Camera offline, tap to retry</button>
{acts('#f0b45a','#1b1204','#17181b','#f1efeb',24)}</main>'''+nav('#f0b45a','#a7a6a3'))

# Launcher icons, Lawnicons style: 24 grid, 1.5 stroke = 192 grid, 12 stroke
G=[('Moon rake','A crescent moon as the head of a rake','<path d="M3.5 4.5a8.5 8.5 0 0 0 17 0 8.5 4.5 0 0 1-17 0zM7 11.7V17M12 13v7M17 11.7V17"/>'),
('Moon and nozzle','A nozzle printing in the curve of the moon','<path d="M12 3a6 6 0 0 0 9 9 9 9 0 1 1-9-9zM14.8 3h5.4v2.6l-1.7 2.2h-2l-1.7-2.2z"/>'),
('Layered moon','A moon built up in print layers','<circle cx="12" cy="12" r="9"/><path d="M3 12h18M3.6 15h16.8M5.3 18h13.4"/>')]
def tile(p,bg,fg,s): return f'<span style="width: {s}px; height: {s}px; border-radius: {s}px; background: {bg}; color: {fg}; display: flex; align-items: center; justify-content: center"><svg aria-hidden="true" width="{s*.58:.0f}" height="{s*.58:.0f}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round">{p}</svg></span>'
page('Icons.dc.html','Moonrake icons','family=Outfit:wght@300;400;500',"'Outfit', sans-serif",'#000000','#f3efe8','<main style="flex: 1; padding: 44px 24px 28px; display: flex; flex-direction: column; justify-content: space-between"><h1 style="margin: 0; font-size: 30px; font-weight: 300">Moonrake</h1>'+''.join(f'<section style="display: flex; flex-direction: column; gap: 14px"><div style="display: flex; align-items: center; gap: 18px">{tile(p,"#1f1c18","#ffcf96",128)}{tile(p,"#dfe4ec","#1a2230",72)}{tile(p,"#1b231b","#b9d6b4",56)}</div><div><h2 style="margin: 0; font-size: 19px; font-weight: 500">{t}</h2><p style="margin: 4px 0 0; font-size: 15px; color: #a39e96">{d}</p></div></section>' for t,d,p in G)+'</main>')

c=json.load(open(R+'/project/canvas.json'))
c['pages']=[{"id":"first","name":"First round"},{"id":"remix","name":"Bench remixes"}]
for b in c['boards'].values(): b['page']='first'
for i,(f,t) in enumerate([('Ember','A Ember'),('Dusk','B Dusk'),('Eclipse','C Eclipse'),('Strata','D Strata'),('Noir','E Bench Noir'),('Icons','App icon options')]):
    k=f+'.dc.html'; c['boards'][k]={"x":i*470,"y":0,"w":390,"h":844,"title":t,"page":"remix"}
    if k not in c['order']: c['order'].append(k)
c['launch']={"view":"canvas","page":"remix"}
json.dump(c,open(R+'/project/canvas.json','w'))
