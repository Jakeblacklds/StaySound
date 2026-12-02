from PIL import Image, ImageDraw, ImageFont
import os
S=os.path.join(os.path.dirname(os.path.abspath(__file__)),'.build')
n=512
im=Image.new('RGBA',(n,n))
px=im.load()
for y in range(n):
    for x in range(n):
        dx=(x-n*0.35)/n; dy=(y-n*0.33)/n; t=min(1,(dx*dx+dy*dy)**0.5/0.75)
        a=(226,92,40); b=(120,26,30); c=(24,20,60)
        if t<0.55: k=t/0.55; col=tuple(int(a[i]+(b[i]-a[i])*k) for i in range(3))
        else: k=(t-0.55)/0.45; col=tuple(int(b[i]+(c[i]-b[i])*k) for i in range(3))
        px[x,y]=col+(255,)
band=Image.new('RGBA',(n*2,n*2),(0,0,0,0)); d=ImageDraw.Draw(band)
for i in range(5): d.rectangle([n*0.5,n*(0.74+i*0.09),n*2,n*(0.79+i*0.09)],fill=(20,18,52,255))
try: f=ImageFont.truetype('/System/Library/Fonts/Helvetica.ttc',44)
except: f=ImageFont.load_default()
d.text((n*0.8,n*1.26),'ARMIN VAN BUUREN',fill=(255,255,255,255),font=f)
band=band.rotate(24,center=(n,n)).crop((n//2,n//2,n//2+n,n//2+n))
im.alpha_composite(band)
open(S+'/cover.raw','wb').write(im.tobytes())
im.save(S+'/cover.png')
