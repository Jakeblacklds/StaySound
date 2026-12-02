from PIL import Image, ImageDraw, ImageFont, ImageChops
import os
S=os.path.join(os.path.dirname(os.path.abspath(__file__)),'.build'); O=S+'/out/'
def font(size, bold=False):
    for path in ['/System/Library/Fonts/HelveticaNeue.ttc','/System/Library/Fonts/Helvetica.ttc']:
        try: return ImageFont.truetype(path, size, index=1 if bold else 0)
        except Exception: pass
    return ImageFont.load_default()
def layer(name):
    w,h=map(int,open(O+name+'.size').read().split())
    return Image.frombytes('RGBA',(w,h),open(O+name+'.raw','rb').read()).transpose(Image.FLIP_TOP_BOTTOM)
def over(dst, src, x, y, opacity=1.0, mask=None):
    """Premultiplied source-over of src onto dst (RGB) at x,y."""
    w,h=src.size; box=(x,y,x+w,y+h)
    region=dst.crop(box)
    r,g,b,a=src.split()
    if opacity<1 or mask is not None:
        k=Image.new('L',(w,h),int(255*opacity)) if mask is None else mask.point(lambda v:int(v*opacity))
        r,g,b,a=[ImageChops.multiply(c,k) for c in (r,g,b,a)]
    inv=ImageChops.invert(a)
    keep=ImageChops.multiply(region, Image.merge('RGB',(inv,inv,inv)))
    dst.paste(ImageChops.add(keep, Image.merge('RGB',(r,g,b))), box)
def disc(dst, cx, cy, r, glass=False):
    cover=Image.open(S+'/cover.png').convert('RGB').resize((2*r,2*r),Image.LANCZOS)
    m=Image.new('L',(2*r*2,2*r*2),0); ImageDraw.Draw(m).ellipse([0,0,4*r-1,4*r-1],fill=255); m=m.resize((2*r,2*r),Image.LANCZOS)
    dst.paste(cover,(cx-r,cy-r),m)
ACC=(240,150,48)

def full(theme, shot):
    W,H=2880,1800; im=Image.new('RGB',(W,H),(0,0,0)); d=ImageDraw.Draw(im)
    cx,cy,r=756,744,343
    if theme=='escenario':
        over(im, layer('stage-full-'+shot),0,0)
    # fp-bg-scrim, roughly: sides and bottom darken, the header band on top.
    scrim=Image.new('L',(W,H),0); sp=scrim.load()
    for y in range(0,H,4):
        for x in range(0,W,4):
            fx=x/W; fy=y/H
            h=0.42+(0.12-0.42)*(fx/0.46) if fx<0.46 else 0.12+(0.5-0.12)*((fx-0.46)/0.54)
            v=0.18+(0.10-0.18)*(fy/0.55) if fy<0.55 else 0.10+(0.55-0.10)*((fy-0.55)/0.45)
            t=max(0,1-y/300)*0.72; b=max(0,1-(H-y)/400)
            keep=(1-h)*(1-v)*(1-t)*(1-b)
            val=int(255*(1-keep))
            for yy in range(y,min(H,y+4)):
                for xx in range(x,min(W,x+4)): sp[xx,yy]=val
    if theme=='escenario': im=Image.composite(Image.new('RGB',(W,H),(0,0,0)), im, scrim); d=ImageDraw.Draw(im)
    disc(im,cx,cy,r)
    if theme=='waveform': fx=layer('ring-full-'+shot); over(im,fx,cx-fx.width//2,cy-fx.height//2)
    if theme=='refraccion': fx=layer('glass-full-'+shot); over(im,fx,cx-fx.width//2,cy-fx.height//2)
    if theme=='refraccion-video': fx=layer('glass-nocover-full-hit'); over(im,fx,cx-fx.width//2,cy-fx.height//2)
    if theme=='waveform-pausa': fx=layer('ring-paused-full-hit'); over(im,fx,cx-fx.width//2,cy-fx.height//2)
    d=ImageDraw.Draw(im)
    d.text((cx-r,cy+r+56),'Another You',fill=(255,255,255),font=font(84,True))
    d.text((cx-r,cy+r+160),'Armin van Buuren',fill=(170,170,170),font=font(40))
    lines=['I don\'t wanna waste','another minute','Just looking for','another you','Every face I see','is a stranger']
    for i,t in enumerate(lines): d.text((1560,360+i*150),t,fill=(255,255,255) if i==2 else (92,92,92),font=font(86,True))
    d.rectangle([0,H-300,W,H],fill=(0,0,0)); d.line([0,H-300,W,H-300],fill=(34,34,34),width=2)
    d.ellipse([W//2-56,H-230,W//2+56,H-118],fill=ACC)
    return im.resize((1440,900),Image.LANCZOS)

def bar(theme, shot, zoom=False):
    W,H=2880,300; im=Image.new('RGB',(W,H),(0,0,0)); d=ImageDraw.Draw(im)
    d.line([0,0,W,0],fill=(34,34,34),width=2)
    cx,cy,r=138,150,64
    if theme=='escenario':
        st=layer('stage-bar-'+shot); mask=Image.new('L',st.size,255); mp=mask.load()
        for x in range(st.width):
            v=int(255*max(0,min(1,(st.width-x)/(st.width*0.45))))
            for y in range(st.height): mp[x,y]=v
        over(im,st,0,0,1.0,mask)
    if theme in ('waveform','psicodelia'):
        fx=layer(('ring' if theme=='waveform' else 'matrix')+'-bar-'+shot); 
        x0=cx-fx.width//2; y0=cy-fx.height//2
        crop=fx.crop((max(0,-x0),max(0,-y0),fx.width,min(fx.height,H-y0))); over(im,crop,max(0,x0),max(0,y0))
    disc(im,cx,cy,r)
    if theme=='refraccion':
        fx=layer('glass-bar-'+shot); x0=cx-fx.width//2; y0=cy-fx.height//2
        crop=fx.crop((max(0,-x0),0,fx.width,fx.height)); over(im,crop,max(0,x0),y0)
    d=ImageDraw.Draw(im)
    d.text((234,92),'Another You',fill=(255,255,255),font=font(34,True))
    d.text((234,140),'Armin van Buuren',fill=(160,160,160),font=font(28))
    d.rounded_rectangle([234,184,360,214],radius=8,outline=(80,80,80),width=2); d.text((246,188),'LOSSLESS',fill=(150,150,150),font=font(20,True))
    d.ellipse([W//2-56,40,W//2+56,152],fill=ACC)
    d.line([W//2-500,230,W//2+500,230],fill=(70,70,70),width=6)
    d.text((W-560,130),'Radio   Playlist   Cola',fill=(150,150,150),font=font(30))
    return im if zoom else im.resize((1440,150),Image.LANCZOS)

full('escenario','hit').save(O+'full-escenario.png')
full('waveform','hit').save(O+'full-waveform.png')
full('refraccion','hit').save(O+'full-refraccion.png')
full('refraccion','wake').save(O+'full-refraccion-estela.png')
full('refraccion-video','hit').save(O+'full-refraccion-video.png')
full('waveform-pausa','hit').save(O+'full-waveform-pausa.png')
sheet=Image.new('RGB',(1440,150*9+80),(40,40,40)); y=0
for theme in ['psicodelia','escenario','waveform','refraccion']:
    for shot in (['pre','hit'] if theme!='refraccion' else ['hit','wake']):
        sheet.paste(bar(theme,shot),(0,y)); y+=160
sheet.crop((0,0,1440,y)).save(O+'barras.png')
# Close-ups at device resolution.
for name in ['ring-full-hit','glass-full-hit','glass-full-wake']:
    fx=layer(name); bg=Image.new('RGB',fx.size,(0,0,0))
    r=343; c=fx.width//2
    disc(bg,c,c,r); over(bg,fx,0,0); bg.resize((fx.width//2,fx.height//2),Image.LANCZOS).save(O+'zoom-'+name+'.png')
bz=Image.new('RGB',(4*640+30,300),(40,40,40))
for i,(theme,shot) in enumerate([('psicodelia','hit'),('escenario','hit'),('waveform','hit'),('refraccion','wake')]):
    bz.paste(bar(theme,shot,True).crop((0,0,640,300)),(i*650,0))
bz.save(O+'barras-zoom.png')
