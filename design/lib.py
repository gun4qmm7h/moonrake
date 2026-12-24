import json,os,datetime
R=os.path.dirname(os.path.abspath(__file__))
def page(fn,title,font,ff,bg,fg,body):
    h=f'''<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<title>{title}</title>
<script src="./support.js"></script>
</head>
<body>
<x-dc>
<helmet>
<link rel="stylesheet" href="https://fonts.googleapis.com/css2?{font}&display=swap">
<style>
body{{margin:0}}
button{{font:inherit;color:inherit;border:0;margin:0;padding:0;cursor:pointer}}
a{{color:inherit}}a:hover{{color:inherit}}
</style>
</helmet>
<div style="width: 390px; height: 844px; box-sizing: border-box; overflow: hidden; display: flex; flex-direction: column; background: {bg}; color: {fg}; font-family: {ff}">
{body}
</div>
</x-dc>
<script type="text/x-dc" data-dc-script data-props='{{"$preview":{{"width":390,"height":844}}}}'>
class Component extends DCLogic {{
renderVals() {{ return {{}}; }}
}}
</script>
</body>
</html>
'''
    open(f'{R}/project/{fn}','w').write(h)
def nav(items,style,on,off):
    return f'<nav style="{style}">'+''.join(f'<button style="flex: 1; min-height: 48px; background: none; {on if i==0 else off}">{t}</button>' for i,t in enumerate(items))+'</nav>'

