"""Raises the T-shirt neckline locally (moves the fabric up) so a photo stays non-explicit.
Usage: raise_neck.py in.png out.png centre_x centre_y half_width lift   (pixels of the photo)"""
import sys, numpy as np
from PIL import Image, ImageFilter
src,dst,cx,cy,half,lift=sys.argv[1],sys.argv[2],*map(int,sys.argv[3:7])
im=np.asarray(Image.open(src).convert('RGB')).astype(np.float32)
H,W,_=im.shape; out=im.copy()
hsv=np.asarray(Image.open(src).convert('HSV')).astype(np.float32)
shirt=(hsv[:,:,2]<105)&(hsv[:,:,1]<90)
mask=np.zeros((H,W),np.float32)
xs=list(range(cx-half,cx+half+1)); tops=[]
for x in xs:
    idx=np.nonzero(shirt[cy-60:cy+120,x])[0]
    tops.append(cy-60+idx[0] if len(idx) else np.nan)
tops=np.array(tops,float)
# smooth the fabric edge so the raised neckline is a clean curve (no jagged columns)
ok=~np.isnan(tops); tops=np.interp(np.arange(len(xs)),np.nonzero(ok)[0],tops[ok])
tops=np.convolve(np.pad(tops,7,mode='edge'),np.ones(15)/15,mode='valid')
for x,ye in zip(xs,tops):
    t=(x-(cx-half))/(2*half); w=np.sin(np.pi*t)**0.7
    L=int(lift*w); ye=int(round(ye))
    if L<2: continue
    for y in range(ye-L,ye+4):
        out[y,x]=im[min(y+L+2,H-1),x]
        mask[y,x]=1
m=Image.fromarray((mask*255).astype(np.uint8)).filter(ImageFilter.GaussianBlur(1.5))
m=np.asarray(m).astype(np.float32)[:,:,None]/255
res=im*(1-m)+out*m
Image.fromarray(res.clip(0,255).astype(np.uint8)).save(dst)
