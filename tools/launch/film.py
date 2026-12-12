"""Render Signal from VFR screen recordings. See README for capture and build instructions."""
import bisect, math, subprocess, sys
from functools import lru_cache
from pathlib import Path
import numpy as np
import cv2 as cv
from PIL import Image, ImageFont, ImageDraw
cv.setNumThreads(4)
work=Path('.work')
work.mkdir(exist_ok=True)
W,H=1920,1080
gold=(74,168,255)
white=(240,248,255)
mint=(180,247,99)
def ease(t):
    return 1-(1-min(1,max(t,0)))**4
def mix(a,b,t):
    return a+(b-a)*t

class Clip:
    def __init__(self,key):
        self.key=key
        self.path=str(Path(__file__).parent/'footage'/(key+'.mp4'))
        pts=subprocess.check_output(['ffprobe','-v','error','-select_streams','v:0','-show_entries','packet=pts_time','-of','csv=p=0',self.path])
        self.pts=sorted(float(i) for i in pts.splitlines() if i)
        self.index=999999
    def at(self,t):
        n=max(0,bisect.bisect_right(self.pts,t)-1)
        if n<self.index:
            self.video=cv.VideoCapture(self.path)
            self.index=-1
        while self.index<n:
            self.video.grab()
            self.index+=1
            if self.index==n:
                ok,img=self.video.retrieve()
                assert ok
                self.img=img[60:1030] if self.key=='shells' else img[98:1696]
        return self.img
shell,phone,theme,agent,oled=map(Clip,['shells','mobile','theme','studio','oled'])
@lru_cache(None)
def glyph(s,size,weight):
    f=ImageFont.truetype('app/src/main/res/font/outfit.ttf',size)
    f.set_variation_by_axes([weight])
    a,b,x,y=f.getbbox(s)
    img=Image.new('L',(x-a+4,y-b+4))
    ImageDraw.Draw(img).text((2-a,2-b),s,255,font=f)
    return np.array(img)
def title(s,x,y,size,col=white,weight=600,center=False,opacity=1):
    mask=glyph(s,size,weight)
    h,w=mask.shape
    x=int(x-w/2 if center else x);y=int(y-h/2)
    dst=out[y:y+h,x:x+w]
    assert dst.shape[:2]==(h,w),(s,x,y,w,h)
    a=mask[:,:,None].astype(np.float32)*(opacity/255)
    dst[:]=dst+(np.float32(col)-dst)*a
def poly(pts,c):
    cv.fillConvexPoly(out,np.int32(pts),c,cv.LINE_AA)

# Perspective projection of glass and chamfered metal at different depths.
def screen(src,cx,cy,width,yaw=0,tilt=0,roll=0,anchor=(.5,.5),rim=True):
    h,w=src.shape[:2]
    a,b,g=np.radians([yaw,tilt,roll])
    ca,cb,cg=np.cos([a,b,g]);sa,sb,sg=np.sin([a,b,g])
    def project(pad,z):
        x=(np.array([0,1,1,0])-anchor[0])*width+np.array([-1,1,1,-1])*pad
        y=(np.array([0,0,1,1])-anchor[1])*width*h/w+np.array([-1,-1,1,1])*pad
        u=x*ca+sa*z
        v=y*cb-sb*(z*ca-x*sa)
        depth=y*sb+cb*(z*ca-x*sa)
        k=2800/np.maximum(600,2800+depth)
        return np.float32([cx+k*(u*cg-v*sg),cy+k*(u*sg+v*cg)]).T.copy()
    if rim:
        for i in range(16,-1,-1):
            l=int(29+111*np.exp(-((i-3)/2)**2)+62*np.exp(-((i-14)/1.5)**2))
            poly(project(17,i),(l,l+2,l+5))
        poly(project(15,0),(10,10,11))
        cv.polylines(out,[np.int32(project(16,0))],True,(171,185,199),1,cv.LINE_AA)
        poly(project(2,0),(42,43,44))
    dest=project(0,0)
    mat=cv.getPerspectiveTransform(np.float32([[0,0],[w,0],[w,h],[0,h]]),dest)
    cv.warpPerspective(src,mat,(W,H),dst=out,borderMode=cv.BORDER_TRANSPARENT)
def field(t,amp=1,center=560,bright=1):
    # Travelling contours collapse to a single prompt cursor.
    x=np.arange(-1,1923,4)
    for j in range(72):
        u=x*.005+j*.022
        d=j/72
        y=center+amp*((d-.5)*380+np.sin(u+t*2.6)*162+np.cos(2.07*u-t*3+d*3)*78+np.sin(4.1*u+t*4)*25)
        level=bright*(.23+.77*(.5+.5*math.cos(d*13-t*3))**6)
        cv.polylines(out,[np.int32(np.stack((x,y),1))],False,(int(45*level),int(148*level),int(255*level)),1,cv.LINE_AA)
def logo(t,x,y,s):
    # The two leaves of the prompt fold out from the tip.
    k=ease(t/.54)
    def p(i,j):return x+i*s,y+j*s
    poly([p(0,0),p(.4,0),p(.4-k,-k),p(-k,-k)],(100,193,255))
    poly([p(0,0),p(.4,0),p(.4-k,k),p(-k,k)],(18,114,255))
    poly([p(0,0),p(.4,0),p(.2,.2*k)],(28,95,209))
    u=ease((t-.23)/.55)
    poly([p(.09,.82),p(.09+u*.98,.82),p(.09+u*.98,1),p(.09,1)],white)
def render(t):
    global out
    out=np.full((H,W,3),6,np.uint8)
    if t<2.4:
        field(t,(.005+ease(t/1.3))*(1-ease((t-1.75)/.78)),540)
        if .14<t<1.92:
            logo(t-.14,960,515,117*ease((1.92-t)/.29))
        if t>1.82:
            cv.rectangle(out,(int(950*ease((t-1.82)/.58)),527),(int(1920-820*ease((t-1.82)/.58)),553),gold,-1)
    elif t<4.8:
        u=(t-2.4)/2.4
        screen(shell.at(2.34+u*2.71),112,530-128*u,7200-1650*u,-7+6*u,1,-3+3*u,(.089,.10),False)
    elif t<9.6:
        u=(t-4.8)/4.8
        k=ease(u*1.38)
        field(t,.8,840,.42)
        screen(shell.at(5+u*9.5),980,528,4100-2470*k-135*u,13-21*u,4-8*u,-3+4*u,(.24+.26*k,.22+.28*k))
    elif t<12:
        u=(t-9.6)/2.4
        k=ease(u*1.6)
        field(t,.44,935,.82)
        screen(shell.at(14.5+u*4.1),1340+230*(1-k),520,1080+100*u,-21+15*u,6,-4+3*u)
        title('Four',92,417,176,white,600,opacity=ease(u*5))
        title('shells.',92,589,176,gold,600,opacity=ease(u*5-.42))
    elif t<14.4:
        u=(t-12)/2.4
        k=ease(u*1.5)
        field(t,.63,870,.82)
        screen(phone.at(.6+u*6.6),530,530,962-455*k,18-28*u,7-10*u,7-9*u)
        title('Two on',942,430,156,white,600,opacity=ease(u*5))
        title('a phone.',942,605,156,gold,600,opacity=ease(u*5-.48))
    elif t<16.8:
        u=(t-14.4)/2.4
        screen(theme.at(.65+u*6.9),956,531,2010+213*u,5-10*u,0,-3+6*u,(.5,.61),False)
    elif t<18.6:
        u=(t-16.8)/1.8
        screen(agent.at(1.9+u*3.35),960,530,1650-120*u,0,0,0,(.5,.92),False)
        title('Ask an agent.',960,209,113,white,550,True)
        title('ACP demo',960,835,46,mint,500,True)
    elif t<20.4:
        u=(t-18.6)/1.8
        screen(agent.at(5.86+u*3.53),960,537,1230-120*u,0,0,0,(.5,.515),False)
    elif t<21.6:
        u=(t-20.4)/1.2
        screen(agent.at(9.62+u*3.74),956,512,944+23*u,0,0,0,(.5,.308),False)
    elif t<24:
        u=(t-21.6)/2.4
        k=ease(u*1.25)
        screen(oled.at(3.9+u*6.6),1380,540,1150-651*k,-37+39*u,-8+10*u,-9+12*u)
        title('AMOLED',110,461,185,mint,570,opacity=ease(u*4))
        title('Pitch black.',117,642,112,white,420,opacity=ease(u*4-.6))
    elif t<26.4:
        u=(t-24)/2.4
        field(t,.93,627,.96)
        screen(shell.at(17.1+u*3.6),1030,505,1405-110*u,-12+14*u,4,-2)
        screen(phone.at(1.2+u*5.8),373,629,414+27*u,13-9*u,0,4)
    else:
        u=t-26.4
        field(t,.47,1060,.42)
        logo(u,525,480,101)
        title('TermFold',725,471,203,white,620,opacity=ease((u-.13)/.8))
        title('Debian on Android',960,702,66,gold,440,True,ease((u-.58)/.7))
        if t>29.45: out=cv.convertScaleAbs(out,alpha=(30-t)/.55)
    return out

if '--poster' in sys.argv:
    out=np.full((H,W,3),6,np.uint8)
    field(4.7,.8,836,.96)
    screen(shell.at(18.9),1318,477,1050,-14,3,-3)
    screen(phone.at(3.9),953,627,355,13,0,4)
    logo(1,188,288,69)
    title('TermFold',90,494,130,white,625)
    title('Debian on Android',96,632,58,gold,460)
    cv.imwrite('docs/media/poster.png',out)
    cv.imwrite('docs/media/social-preview.png',cv.resize(out[36:1044],(1200,630),interpolation=cv.INTER_AREA))
elif '--proof' in sys.argv:
    for i,t in enumerate([1,3.6,4.6,5.3,7,9,10.9,13.3,15.5,18,19,20.3,21,22.9,25,28]):
        cv.imwrite(str(work/('p%02d.jpg'%i)),cv.resize(render(t),(480,270),interpolation=cv.INTER_AREA))
else:
    argv='ffmpeg -v error -y -f rawvideo -pix_fmt bgr24 -s 1920x1080 -r 30 -i - -i .work/signal.wav -af volume=-1.4dB -c:v libx264 -crf 16 -preset veryfast -threads 5 -pix_fmt yuv420p -movflags +faststart -c:a aac -b:a 224k .work/launch.mp4'
    with subprocess.Popen(argv.split(),stdin=subprocess.PIPE) as enc:
        for i in range(900):
            enc.stdin.write(render(i/30))
            if i%90==0: print(i,flush=True)
    if enc.returncode: raise RuntimeError('Encoding failed')
