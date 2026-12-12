"""Render Orbit from VFR screen recordings. See README for capture and build instructions."""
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
                self.img=img[60:1030] if self.key=='shells' else img[98:1696] if self.key=="mobile" else img
        return self.img
shell,phone,store,setup,orbit=map(Clip,['shells','mobile','store','setup','orbit'])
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
def rings(t,x,y,r,brightness=1):
    for i in range(68):
        a=t*.87+i*.039
        k=brightness*(.18+.82*(.5+.5*math.sin(a*5-t*6))**3)
        cv.ellipse(out,(int(x+r*.26*math.cos(a)),int(y+r*.14*math.sin(a*2))),
            (int(r*(.86+.11*math.sin(a*3))),int(r*(.42+.18*math.cos(a*2)))),a*57,0,360,
            (int(82*k),int((149+55*math.sin(a))*k),int(255*k)),1,cv.LINE_AA)

def pair(u,first,second,x=107,size=137):
    k=ease(u*4)
    title(first,x,425+65*(1-k),size,white,580,opacity=k)
    k=ease(u*4-.5)
    title(second,x,425+size+22+65*(1-k),size,gold,580,opacity=k)

def render(t):
    global out
    out=np.full((H,W,3),6,np.uint8)
    u=(t / 2.4 + 1e-8) % 1
    if t<2.4:
        rings(t,960,540,1100-740*ease(u*1.4)+1300*u**9)
        logo(t,960,525,114*ease(u*4))
    elif t<4.8:
        rings(t,1490,670,710,.46)
        screen(store.at(u*2.4),1410,540,540+135*u,22-25*u,3,-4+4*u,(.5,.44-.12*u))
        pair(u,'Linux apps','on Android.',size=142)
    elif t<7.2:
        screen(store.at(2.4+u*3),933,261,1320-170*u,-7+12*u,2,-2+3*u,(.5,.115))
    elif t<9.6:
        rings(t,360,640,650,.39)
        screen(store.at(1.3+u),503,350,970-90*u,11-15*u,-1,-3+3*u,(.5,.107))
        pair(u,'File or','URL.',1080,147)
    elif t<12:
        screen(setup.at(.1+u*2.1),960,540,982+110*u,5-10*u,0,-1+2*u)
    elif t<14.4:
        screen(setup.at(2.2+u*4.5),949,375,1450-165*u,-5+9*u,1,2-3*u,(.5,.135))
    elif t<16.8:
        screen(orbit.at(.1+u*2.4),968,494,1140+310*u,0,0,0,(.5,.22+.28*ease((u-.35)*2)))
    elif t<19.2:
        rings(t,1360,670,740,.37)
        screen(orbit.at(2.5+u*4.1),1330,540,1130-625*ease(u),-19+23*u,3,-3+5*u)
        pair(u,'No root','needed.',size=155)
    elif t<21.6:
        screen(shell.at(2.34+u*2.71),112,530-128*u,7200-1650*u,-7+6*u,1,-3+3*u,(.089,.10),False)
    elif t<24:
        field(t,.8,840,.42)
        k=ease(u*1.38)
        screen(shell.at(5+u*10),980,528,4100-2470*k-135*u,13-21*u,4-8*u,-3+4*u,(.24+.26*k,.22+.28*k))
    elif t<26.4:
        field(t,.75,700,.72)
        screen(shell.at(15+u*5),1030,505,1405-110*u,-12+14*u,4,-2)
        screen(phone.at(1.2+u*5.8),373,629,414+27*u,13-9*u,0,4)
    else:
        u=t-26.4
        rings(t,970,520,790+160*ease(u/3),.30)
        logo(u,525,480,101)
        title('TermFold',725,471,203,white,620,opacity=ease((u-.13)/.8))
        title('Linux apps and shells on Android. No root.',960,702,64,gold,460,True,ease((u-.58)/.7))
        if t>29.45: out=cv.convertScaleAbs(out,alpha=(30-t)/.55)
    return out

if '--poster' in sys.argv:
    out=np.full((H,W,3),6,np.uint8)
    rings(4.7,1240,540,772,.68)
    screen(shell.at(18.9),1318,477,1050,-14,3,-3)
    screen(orbit.at(4.8),988,587,402,13,0,4)
    logo(1,188,288,69)
    title('TermFold',90,494,130,white,625)
    title('Linux apps and shells',96,626,54,gold,500)
    title('on Android. No root.',96,694,54,gold,500)
    cv.imwrite('docs/media/poster.png',out)
    cv.imwrite('docs/media/social-preview.png',cv.resize(out[36:1044],(1200,630),interpolation=cv.INTER_AREA))
elif '--proof' in sys.argv:
    for i,t in enumerate([1,3.6,4.6,5.3,7,9,10.9,12.4,13.9,14.9,16,18,20.3,22.9,25,28]):
        cv.imwrite(str(work/('p%02d.jpg'%i)),cv.resize(render(t),(480,270),interpolation=cv.INTER_AREA))
else:
    argv='ffmpeg -v error -y -f rawvideo -pix_fmt bgr24 -s 1920x1080 -r 30 -i - -i .work/signal.wav -af volume=-1.4dB -c:v libx264 -crf 16 -preset veryfast -threads 5 -pix_fmt yuv420p -movflags +faststart -c:a aac -b:a 224k .work/launch.mp4'
    with subprocess.Popen(argv.split(),stdin=subprocess.PIPE) as enc:
        for i in range(900):
            enc.stdin.write(render(i/30))
            if i%90==0: print(i,flush=True)
    if enc.returncode: raise RuntimeError('Encoding failed')
