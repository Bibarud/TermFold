"""Signal. Original 100 bpm stereo score, no samples. Run from repository root."""
from pathlib import Path
import numpy as np
from scipy import signal
from scipy.io.wavfile import write
R = 48000
np.random.seed(73)
mix = np.zeros((R*30, 2))
space = np.zeros_like(mix)
def time(d):
    return np.arange(round(R*d))/R
def sine(x):
    return np.sin(2*np.pi*x)
def noise(t, band=(350,5500)):
    return signal.sosfilt(signal.butter(2,band,fs=R,btype='bandpass',output='sos'), np.random.randn(len(t)))
def put(at, y, vol, pan=0, wet=.12):
    i=round(R*at)
    j=min(len(mix),i+len(y))
    if j<=i: return
    y[-120:]*=np.linspace(1,0,120)
    z=y[:j-i,None]*vol*np.sqrt([1-pan,1+pan])
    mix[i:j]+=z
    space[i:j]+=z*wet
def bell(at,n,v,p):
    f=440*2**((n-69)/12)
    t=time(1.9)
    y=sine(f*t+.19*sine(2.004*f*t)*np.exp(-14*t))+.22*sine(3.01*f*t)*np.exp(-9*t)
    y*=np.exp(-4.6*t)*(1-np.exp(-970*t))
    put(at,y,v,p,.48)
    put(at+.45,y,v*.23,-p,.25)
for bar,root in enumerate([30,30,30,26,33,28,30,26,33,28,26,30]):
    a=2.4*bar
    t=time(3.4)
    env=(1-np.exp(-t*2.4))*np.exp(-np.maximum(0,t-1.8)*3)
    for k,n in enumerate([root+24,49,56,57,64]):
        f=440*2**((n-69)/12)
        for p in [-.85,.85]:
            put(a,env*sine(t*(f+p*.56)+.08*sine(t*f*2)),.022,p,.4)
    if bar in [0,1,6,11]:
        t=time(2.4)
        put(a,np.tanh(1.7*sine(46.25*t-.96*np.exp(-23*t)))*np.exp(-1.9*t),.34)
    if 2<=bar<=10:
        for beat in ([0,1.75,2.5] if bar!=6 else [0]):
            t=time(.48)
            put(a+.6*beat,np.tanh(sine(48*t-1.76*np.exp(-52*t))*2)*np.exp(-8*t)+noise(t)*np.exp(-360*t)*.45,.54,wet=.018)
        f=440*2**((root-69)/12)
        for b in [0,.9,1.5,2.1]:
            t=time(.75 if b in (0,1.5) else .28)
            env=np.minimum(1,t*22)*np.exp(-2*t)
            put(a+b,np.tanh((sine(f*t)+.36*sine(2*f*t)+.13*sine(3*f*t))*2.3)*env,.255,wet=.01)
        t=time(.25)
        put(a+1.2,(noise(t,(950,9700))+.4*sine(187*t))*np.exp(-21*t),.235,.08,.41)
        for i in range(16):
            if i%2 and (bar<4 or i%3):continue
            t=time(.12)
            put(a+.15*i,noise(t,(7700,15800))*np.exp(-t*(40 if i%4==2 else 109)),.085 if i%2==0 else .038,(-1)**i*.41,.2)
    seq=[66,73,76,68,69,61,64,73]
    for i in ([0,2,5] if bar<2 or bar==11 else [0,1,3,4,6,7]):
        if bar==11 and i>0:continue
        bell(a+.3*i,seq[(i+bar%2*3)%8]-(12 if bar%3==1 else 0),.115 if i%2==0 else .07,.54*(-1)**i)
for at in [2.4,4.8,7.2,9.6,12,14.4,16.8,19.2,21.6,24,26.4]:
    t=time(.92)
    put(at-.69,noise(t,(250,5100))*np.exp(-abs((t-.69)*8)),.135,.42,.45)
    put(at-.58,noise(t,(140,2100))*np.exp(-abs((t-.61)*10)),.165,-.53,.22)
for at in [2.64,2.76,2.88,3.01,3.22,3.36,3.48,3.6,3.74,3.88,18.6,19.5,20.1]:
    t=time(.06)
    put(at,(noise(t)+sine(1700*t)*.55)*np.exp(-140*t),.26,np.random.uniform(-.5,.5),.19)
for c in range(2):
    t=time(2.1)
    ir=noise(t,(180,6400))*np.exp(-t*3)
    ir[:950]=0
    mix[:,c]+=signal.fftconvolve(space[:,c],ir/np.linalg.norm(ir))[:len(mix)]
mix*=np.minimum(1,np.maximum(0,30-time(30))/2.1)[:,None]
mix=np.tanh(1.65*mix)
Path('.work').mkdir(exist_ok=True)
write('.work/signal.wav',R,(mix/np.max(abs(mix))*29800).astype('<i2'))
